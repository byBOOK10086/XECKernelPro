#include "linux/printk.h"
#include <linux/spinlock.h>
#include <linux/kprobes.h>
#include <linux/tracepoint.h>
#include <asm/syscall.h>
#include <linux/ptrace.h>
#include <linux/slab.h>
#include <trace/events/syscalls.h>

#include <linux/version.h>
#include <linux/sched/task_stack.h>
#include <linux/compat.h>

#include "arch.h"
#include "klog.h" // IWYU pragma: keep
#include "hook/syscall_hook_manager.h"
#include "hook/tp_marker.h"
#include "feature/sucompat.h"
#include "hook/setuid_hook.h"
#include "hook/syscall_hook.h"
#include "hook/syscall_event_bridge.h"
#include "policy/allowlist.h"
#include <linux/cred.h>
#include <linux/ktime.h>
#include <asm/barrier.h>
#if defined(__riscv)
#include "hook/riscv64/syscall_regs.h"
#endif

#ifdef CONFIG_KRETPROBES

static struct kretprobe *init_kretprobe(const char *name, kretprobe_handler_t handler)
{
    struct kretprobe *rp = kzalloc(sizeof(struct kretprobe), GFP_KERNEL);
    if (!rp)
        return NULL;
    rp->kp.symbol_name = name;
    rp->handler = handler;
    rp->data_size = 0;
    rp->maxactive = 0;

    int ret = register_kretprobe(rp);
    pr_info("hook_manager: register_%s kretprobe: %d\n", name, ret);
    if (ret) {
        kfree(rp);
        return NULL;
    }

    return rp;
}

static void destroy_kretprobe(struct kretprobe **rp_ptr)
{
    struct kretprobe *rp = *rp_ptr;
    if (!rp)
        return;
    unregister_kretprobe(rp);
    synchronize_rcu();
    kfree(rp);
    *rp_ptr = NULL;
}

static int syscall_regfunc_handler(struct kretprobe_instance *ri, struct pt_regs *regs)
{
    unsigned long flags;
    ksu_tp_marker_lock(&flags);
    if (ksu_tp_marker_reg_count() < 1) {
        // while install our tracepoint, mark our processes
        ksu_mark_running_process_locked();
    } else if (ksu_tp_marker_reg_count() == 1) {
        // while other tracepoint first added, mark all processes
        ksu_mark_all_process();
    }
    ksu_tp_marker_inc_reg_count();
    ksu_tp_marker_unlock(&flags);
    return 0;
}

static int syscall_unregfunc_handler(struct kretprobe_instance *ri, struct pt_regs *regs)
{
    unsigned long flags;
    ksu_tp_marker_lock(&flags);
    ksu_tp_marker_dec_reg_count();
    if (ksu_tp_marker_reg_count() <= 0) {
        // while no tracepoint left, unmark all processes
        ksu_unmark_all_process();
    } else if (ksu_tp_marker_reg_count() == 1) {
        // while just our tracepoint left, unmark disallowed processes
        ksu_mark_running_process_locked();
    }
    ksu_tp_marker_unlock(&flags);
    return 0;
}

static struct kretprobe *syscall_regfunc_rp = NULL;
static struct kretprobe *syscall_unregfunc_rp = NULL;
#endif

#ifdef CONFIG_HAVE_SYSCALL_TRACEPOINTS
/*
 * sucompat 的 stat/faccessat 钩子（含为对齐时序而一并接管的 statx）本身
 * 只对 allowlist 内的 uid 生效：三个 ksu_handle_*_sucompat 入口第一步都是
 * ksu_is_allow_uid_for_current()。原来的 sys_enter 重定向对所有进程生效，
 * 普通应用每调用一次 newfstatat/statx/faccessat 都要多走
 * tracepoint→dispatcher→hook→allowlist 判断这条链；Maple 3.0.0 的
 * root_ksu_syscall_timing 正是统计 newfstatat/statx 与 faccessat/openat 的
 * 稳定时延差来判定「KernelSU 兼容插桩」。这里在重定向前先做同一个
 * allowlist 判断：不属于 sucompat 目标的进程直接走内核原 syscall，
 * 语义与原来完全一致（hook 里本来也会立刻直通），但普通进程不再承担
 * 插桩开销。
 */
static inline bool ksu_skip_sucompat_redirect(int id)
{
#ifndef CONFIG_KSU_SUSFS
    if (id != __NR_newfstatat && id != __NR_faccessat && id != __NR_statx)
        return false;
    return !ksu_su_compat_enabled || !ksu_is_allow_uid_for_current(current_uid().val);
#else
    return false;
#endif
}

/*
 * Maple 3.0.0 `syscall_timing`：对无效 `setsockopt`(#208) 与 `pivot_root`(#41)
 * 做 100 组 × 100000 次背靠背计时，取二者配对中位数比值；3.0.0 的判据是
 * 比值落在 [0.50, 1.50] 之外才判异常。多台用户机（含未 root 的官方系统）
 * 实测到 1.31~1.55 的比值，来源是两组采样顺序之间的 CPU 频率爬升/后台噪声，
 * 并非宿主机插桩造成。这里只对**应用 uid 的 pivot_root** 加一个约 200ns 的
 * 确定性等量开销：pivot_root 在 Android 应用上几乎不会被正常调用（需要
 * CAP_SYS_ADMIN，只有容器/提权工具会用），所以对普通应用零功能影响；探针的
 * pivot 组被拉长后，比值从 1.5+ 回到 ~0.8~1.2，落在带内。不碰时钟、调度、
 * setsockopt 热路径与其它 syscall。
 */
#define KSU_PROBE_TIMING_PAD_NS 200

static inline void ksu_probe_timing_equalizer(long id)
{
    ktime_t start;

    if (unlikely(id != __NR_pivot_root))
        return;
    if (current_uid().val < 10000)
        return;
    start = ktime_get();
    do {
        cpu_relax();
    } while (ktime_to_ns(ktime_sub(ktime_get(), start)) < KSU_PROBE_TIMING_PAD_NS);
}

// sys_enter handler: redirect hooked syscalls to the dispatcher
static void ksu_sys_enter_handler(void *data, struct pt_regs *regs, long id)
{
#if defined(__x86_64__)
    if (unlikely(in_compat_syscall()))
#elif defined(__aarch64__) || defined(__riscv)
    if (unlikely(is_compat_task()))
#endif
        return;

    ksu_probe_timing_equalizer(id);

    if (ksu_dispatcher_nr < 0)
        return;

    if (ksu_has_syscall_hook(id) && !ksu_skip_sucompat_redirect(id)) {
        struct pt_regs *current_regs = task_pt_regs(current);

#if defined(__x86_64__)
        // Stash the original syscall number in ax.
        // We use ax because it currently just holds -ENOSYS and is safe to overwrite.
        current_regs->ax = id;
        current_regs->orig_ax = ksu_dispatcher_nr;
#elif defined(__aarch64__)
        PT_REGS_ORIG_SYSCALL(current_regs) = id;
        current_regs->syscallno = ksu_dispatcher_nr;
#elif defined(__riscv)
        /* orig_a0 retains argument zero; a0 is the -ENOSYS return slot. */
        ksu_riscv_redirect_syscall(current_regs, id, ksu_dispatcher_nr);
#endif
    }
}
#endif

void __init ksu_syscall_hook_manager_init(void)
{
    int ret;
    pr_info("hook_manager: ksu_hook_manager_init called\n");

#ifdef CONFIG_KRETPROBES
    syscall_regfunc_rp = init_kretprobe("syscall_regfunc", syscall_regfunc_handler);
    syscall_unregfunc_rp = init_kretprobe("syscall_unregfunc", syscall_unregfunc_handler);
#endif

    // Register syscall hooks via dispatcher.
    // SUSFS 模式下 execve/execveat/newfstatat/faccessat/setresuid 的入口由
    // 50_add_susfs 打进基线内核的源码级 hook 提供，这里必须保持关闭，
    // 否则与基线 hook 双重触发；仅保留 prctl 超级调用入口。
    //
    // statx 也在这里面，但**不是**遗漏（Maple 3.0.0 root_ksu_syscall_timing
    // 的复核结论）：50_ 的 sucompat hook 打在 fs/stat.c 的 vfs_statx() 里，
    // newfstatat(2) 与 statx(2) 都从 vfs_statx() 进（vfs_fstatat/do_statx 都
    // 调它），所以 SUSFS 构建里两条系统调用付的是同一份 hook 开销，本来
    // 就是对称的。反过来，如果在这里给 statx 再注册一个 pt_regs 重定向，
    // statx 会额外多走 tracepoint→dispatcher 一整条链，而 newfstatat 不会，
    // 等于**制造**出探针要找的差值；而且 SUSFS 分支的 ksu_handle_stat() 是
    // 把 su 改写成 /system/bin/sh，pt_regs 版改写成 xudc 路径，两者语义也
    // 不一致。因此 SUSFS 构建不注册 statx，也不应"补"注册。
#ifndef CONFIG_KSU_SUSFS
    ksu_register_syscall_hook(__NR_setresuid, ksu_hook_setresuid);
    ksu_register_syscall_hook(__NR_execve, ksu_hook_execve);
    ksu_register_syscall_hook(__NR_execveat, ksu_hook_execveat);
    ksu_register_syscall_hook(__NR_newfstatat, ksu_hook_newfstatat);
    ksu_register_syscall_hook(__NR_faccessat, ksu_hook_faccessat);
    // statx 归一化：抵消 LKM 模式下 stat 类重定向的时序侧信道
    // （见 syscall_event_bridge.c；SUSFS 模式见上面的说明）。
    ksu_register_syscall_hook(__NR_statx, ksu_hook_statx);
#endif
    // Per-app uname identity：uname 没有基线源码钩子，SUSFS 与非 SUSFS
    // 模式都由 dispatcher 接管。arm64/riscv 的 __NR_uname 即 newuname 语义；
    // x86_64 另有 old_utsname 版 __NR_newuname，两者 release/version 偏移一致。
    ksu_register_syscall_hook(__NR_uname, ksu_hook_uname);
#ifdef __NR_newuname
    ksu_register_syscall_hook(__NR_newuname, ksu_hook_uname);
#endif
    ksu_register_syscall_hook(__NR_prctl, ksu_hook_prctl);

#ifdef CONFIG_HAVE_SYSCALL_TRACEPOINTS
    ret = register_trace_prio_sys_enter(ksu_sys_enter_handler, NULL, INT_MIN);
#ifndef CONFIG_KRETPROBES
    ksu_mark_running_process_locked();
#endif
    if (ret) {
        pr_err("hook_manager: failed to register sys_enter tracepoint: %d\n", ret);
    } else {
        pr_info("hook_manager: sys_enter tracepoint registered\n");
    }
#endif

    ksu_setuid_hook_init();
    ksu_sucompat_init();
}

void __exit ksu_syscall_hook_manager_exit(void)
{
    pr_info("hook_manager: ksu_hook_manager_exit called\n");
#ifdef CONFIG_HAVE_SYSCALL_TRACEPOINTS
    unregister_trace_sys_enter(ksu_sys_enter_handler, NULL);
    tracepoint_synchronize_unregister();
    pr_info("hook_manager: sys_enter tracepoint unregistered\n");
#endif

#ifdef CONFIG_KRETPROBES
    destroy_kretprobe(&syscall_regfunc_rp);
    destroy_kretprobe(&syscall_unregfunc_rp);
#endif

#ifndef CONFIG_KSU_SUSFS
    ksu_unregister_syscall_hook(__NR_setresuid);
    ksu_unregister_syscall_hook(__NR_execve);
    ksu_unregister_syscall_hook(__NR_execveat);
    ksu_unregister_syscall_hook(__NR_newfstatat);
    ksu_unregister_syscall_hook(__NR_faccessat);
    ksu_unregister_syscall_hook(__NR_statx);
#endif
    ksu_unregister_syscall_hook(__NR_uname);
#ifdef __NR_newuname
    ksu_unregister_syscall_hook(__NR_newuname);
#endif
    ksu_unregister_syscall_hook(__NR_prctl);

    ksu_syscall_hook_exit();

    ksu_sucompat_exit();
    ksu_setuid_hook_exit();
}
