#include "linux/file.h"

#include "policy/exec_policy.h"
#include "linux/fcntl.h"
#include "linux/namei.h"
#include <linux/compiler_types.h>
#include <linux/kernel.h>
#include <linux/preempt.h>
#include <linux/printk.h>
#include <linux/mm.h>
#include <linux/pgtable.h>
#include <linux/sched.h>
#include <linux/sched/signal.h>
#include <linux/sched/task.h>
#include <linux/signal.h>
#include <linux/task_work.h>
#include <linux/thread_info.h>
#include <linux/uaccess.h>
#include <asm/current.h>
#include <linux/cred.h>
#include <linux/fs.h>
#include <linux/types.h>
#include <linux/version.h>
#include <linux/sched/task_stack.h>
#include <linux/ptrace.h>
#ifdef CONFIG_KSU_SUSFS
#include <linux/susfs_def.h>
#include <linux/fs_struct.h>
#include <linux/slab.h>
#include "selinux/selinux.h"
#include "feature/adb_root.h"
#endif

#include "arch.h"
#include "policy/allowlist.h"
#include "policy/feature.h"
#include "klog.h" // IWYU pragma: keep
#include "runtime/ksud.h"
#include "feature/sucompat.h"
#include "policy/app_profile.h"
#include "hook/syscall_hook.h"
#include "supercall/supercall.h"
#include "sulog/event.h"
#include "ksu.h"
#include "util.h"

#define SU_PATH "/system/bin/su"
#define SH_PATH "/system/bin/sh"

#ifdef CONFIG_KSU_SUSFS
static const char sh_path[] = SH_PATH;
static const char ksud_path[] = KSUD_PATH;

// SUSFS 模式下 sucompat 开关是 static key：50_add_susfs 打进 fs/exec.c 与
// fs/stat.c 的 hook 用 static_branch_likely 读取它（extern 声明在 sucompat.h）。
DEFINE_STATIC_KEY_TRUE(ksu_su_compat_enabled);

static int su_compat_feature_get(u64 *value)
{
    if (static_key_enabled(&ksu_su_compat_enabled))
        *value = 1;
    else
        *value = 0;
    return 0;
}

static int su_compat_feature_set(u64 value)
{
    bool enable = value != 0;
    if (enable)
        static_branch_enable(&ksu_su_compat_enabled);
    else
        static_branch_disable(&ksu_su_compat_enabled);
    pr_info("su_compat: set to %d\n", enable);
    return 0;
}

#else /* !CONFIG_KSU_SUSFS */

bool ksu_su_compat_enabled __read_mostly = true;

static int su_compat_feature_get(u64 *value)
{
    *value = ksu_su_compat_enabled ? 1 : 0;
    return 0;
}

static int su_compat_feature_set(u64 value)
{
    bool enable = value != 0;
    ksu_su_compat_enabled = enable;
    pr_info("su_compat: set to %d\n", enable);
    return 0;
}

#endif /* CONFIG_KSU_SUSFS */

static const struct ksu_feature_handler su_compat_handler = {
    .feature_id = KSU_FEATURE_SU_COMPAT,
    .name = "su_compat",
    .get_handler = su_compat_feature_get,
    .set_handler = su_compat_feature_set,
};

#ifndef CONFIG_KSU_SUSFS
// 下面这组 user-buffer 助手与 pt_regs 版 handler 只在 LKM 模式编译。
// userspace_stack_buffer 现在由 util.h 统一提供（上游把 preinit 也改成用它了）。
static char __user *ksud_user_path(void)
{
    static const char ksud_path[] = KSUD_PATH;

    return userspace_stack_buffer(ksud_path, sizeof(ksud_path));
}

static char __user *empty_user_path(void)
{
    return userspace_stack_buffer("", sizeof(""));
}

#endif /* !CONFIG_KSU_SUSFS */

static const char su_path[] = SU_PATH;

/*
 * R-02 hardening: escape_with_root_profile() commits the root credentials (and
 * clears seccomp, switches the mount namespace and marks tracepoints) before
 * the su exec runs. If that exec then fails, the error path used to restore
 * only the syscall registers and return, leaving the caller in user mode with
 * root creds. Rolling all of that back is not reliably reversible, so a failed
 * exec after an actual credential change terminates the task instead.
 *
 * A caller that was already root (escape_with_root_profile() refuses to change
 * an euid-0 task), or whose escape was refused by
 * TIF_KSU_DISABLE_ESCAPE_WITH_ROOT, keeps its old creds. Track whether the
 * current cred pointer changed so those callers are still returned normally.
 */
struct ksu_su_escape_state {
    const struct cred *before;
};

static void ksu_su_escape_begin(struct ksu_su_escape_state *state)
{
    /* Pin the old cred: commit_creds() drops the task's own reference. */
    state->before = get_cred(current_cred());
}

static bool ksu_su_escape_end(struct ksu_su_escape_state *state)
{
    bool committed = current_cred() != state->before;

    put_cred(state->before);
    state->before = NULL;
    return committed;
}

static bool ksu_sucompat_should_kill_on_failed_exec(bool escaped)
{
    return escaped;
}

#ifndef CONFIG_KSU_SUSFS
static bool is_ksud_exists()
{
    struct path path;

    if (kern_path(KSUD_PATH, 0, &path) < 0) {
        return false;
    }
    path_put(&path);
    return true;
}

long ksu_handle_faccessat_sucompat(int orig_nr, struct pt_regs *regs)
{
    const char __user **filename_user, *orig_filename;
    long ret;
    const struct cred *old_cred;

    if (!ksu_is_allow_uid_for_current(current_uid().val)) {
        goto do_orig_facessat;
    }

    filename_user = (const char __user **)&PT_REGS_PARM2(regs);

    char path[sizeof(su_path) + 1];
    memset(path, 0, sizeof(path));
    strncpy_from_user_nofault(path, *filename_user, sizeof(path));

    if (unlikely(!memcmp(path, su_path, sizeof(su_path)))) {
        old_cred = override_creds(ksu_cred);
        if (is_ksud_exists()) {
            pr_info("faccessat su->ksud!\n");
            orig_filename = *filename_user;
            *filename_user = ksud_user_path();
            ret = ksu_syscall_table[orig_nr](regs);
            revert_creds(old_cred);
            *filename_user = orig_filename;
            return ret;
        } else {
            revert_creds(old_cred);
        }
    }

do_orig_facessat:
    return ksu_syscall_table[orig_nr](regs);
}

long ksu_handle_stat_sucompat(int orig_nr, struct pt_regs *regs)
{
    const char __user **filename_user, *orig_filename;
    long ret;
    const struct cred *old_cred;

    if (!ksu_is_allow_uid_for_current(current_uid().val)) {
        goto do_orig_stat;
    }

    filename_user = (const char __user **)&PT_REGS_PARM2(regs);

    char path[sizeof(su_path) + 1];
    memset(path, 0, sizeof(path));
    strncpy_from_user_nofault(path, *filename_user, sizeof(path));

    if (unlikely(!memcmp(path, su_path, sizeof(su_path)))) {
        old_cred = override_creds(ksu_cred);
        if (is_ksud_exists()) {
            pr_info("newfstatat su->ksud!\n");
            orig_filename = *filename_user;
            *filename_user = ksud_user_path();
            ret = ksu_syscall_table[orig_nr](regs);
            revert_creds(old_cred);
            *filename_user = orig_filename;
            return ret;
        } else {
            revert_creds(old_cred);
        }
    }

do_orig_stat:
    return ksu_syscall_table[orig_nr](regs);
}

static long ksu_handle_execve_sucompat_common(const char __user **filename_user,
                                              const char __user *const __user *argv_user, unsigned long envp,
                                              bool execveat, int orig_nr, struct pt_regs *regs)
{
    const char __user *fn;
    struct ksu_sulog_pending_event *pending_sucompat = NULL;
    char path[sizeof(su_path) + 1];
    long ret, orig_regs[5];
    unsigned long addr;
    int su_fd = -1;
    int tmp_fd;
    struct file *ksud_file;
    const struct cred *old_cred;
    struct ksu_su_escape_state escape;
    bool escaped;

    if (execveat && ((int)PT_REGS_SYSCALL_PARM1(regs) != AT_FDCWD || (int)PT_REGS_PARM5(regs) != 0))
        goto do_orig_execve;

    if (unlikely(!filename_user))
        goto do_orig_execve;

    if (!ksu_is_allow_uid_for_current(current_uid().val))
        goto do_orig_execve;

    addr = untagged_addr((unsigned long)*filename_user);
    fn = (const char __user *)addr;
    memset(path, 0, sizeof(path));

    ret = strncpy_from_user(path, fn, sizeof(path));

    if (ret < 0) {
        pr_warn("Access filename when execve failed: %ld", ret);
        goto do_orig_execve;
    }

    if (likely(memcmp(path, su_path, sizeof(su_path))))
        goto do_orig_execve;

    pr_info("sys_execve su found\n");

    /*
     * 受限授权（XECKernelPro 扩展）：白名单 uid 的 su 授权以 -c 命令首
     * token 匹配白名单；不匹配/交互式 su/读不到 argv 一律不授予——落回
     * 原始 execve，效果等同未安装 su（ENOENT）。fail closed。
     */
    if (unlikely(ksu_exec_policy_is_restricted(current_uid().val)) &&
        !ksu_exec_policy_allows_argv(current_uid().val, argv_user))
        goto do_orig_execve;

    tmp_fd = get_unused_fd_flags(O_CLOEXEC);
    if (tmp_fd < 0) {
        pr_err("alloc tmp fd err: %d\n", tmp_fd);
        goto do_orig_execve;
    }

    old_cred = override_creds(ksu_cred);
    ksud_file = filp_open(KSUD_PATH, O_PATH, 0);
    revert_creds(old_cred);
    if (IS_ERR(ksud_file)) {
        pr_err("open ksud err: %ld\n", PTR_ERR(ksud_file));
        put_unused_fd(tmp_fd);
        goto do_orig_execve;
    }

    fd_install(tmp_fd, ksud_file);

    pending_sucompat = ksu_sulog_capture_sucompat(*filename_user, argv_user, GFP_KERNEL);
    // execve(file, argv, environ)
    // execveat(fd, file, argv, environ, flags)
    orig_regs[0] = PT_REGS_SYSCALL_PARM1(regs);
    orig_regs[1] = regs->__PT_PARM2_REG;
    orig_regs[2] = regs->__PT_PARM3_REG;
    orig_regs[3] = regs->__PT_SYSCALL_PARM4_REG;
    orig_regs[4] = regs->__PT_PARM5_REG;
    regs->__PT_PARM5_REG = AT_EMPTY_PATH;
    regs->__PT_SYSCALL_PARM4_REG = envp;
    regs->__PT_PARM3_REG = (unsigned long)argv_user;
    regs->__PT_PARM2_REG = empty_user_path();
    PT_REGS_SYSCALL_PARM1(regs) = tmp_fd;

    ksu_su_escape_begin(&escape);
    ret = escape_with_root_profile();
    escaped = ksu_su_escape_end(&escape);
    ksu_sulog_emit_pending(pending_sucompat, ret, GFP_KERNEL);
    if (ret) {
        /*
         * The SUSFS branch below returns here instead of continuing. Executing
         * anyway would launch the caller through the rewritten registers with no
         * profile applied - neither root nor the normal identity it asked to
         * keep - so undo the rewrite and report the failure.
         */
        pr_err("escape_with_root_profile failed: %ld\n", ret);
        ksu_close_fd(tmp_fd);
        PT_REGS_SYSCALL_PARM1(regs) = orig_regs[0];
        regs->__PT_PARM2_REG = orig_regs[1];
        regs->__PT_PARM3_REG = orig_regs[2];
        regs->__PT_SYSCALL_PARM4_REG = orig_regs[3];
        regs->__PT_PARM5_REG = orig_regs[4];
        return ret;
    }

    ret = ksu_syscall_table[__NR_execveat](regs);
    if (ret < 0) {
        ksu_close_fd(tmp_fd);
        PT_REGS_SYSCALL_PARM1(regs) = orig_regs[0];
        regs->__PT_PARM2_REG = orig_regs[1];
        regs->__PT_PARM3_REG = orig_regs[2];
        regs->__PT_SYSCALL_PARM4_REG = orig_regs[3];
        regs->__PT_PARM5_REG = orig_regs[4];
        if (ksu_sucompat_should_kill_on_failed_exec(escaped)) {
            /*
             * R-02: the root profile was committed before execveat(). Do not
             * return to user mode with those credentials when the exec fails
             * (e.g. bad envp/argv or a binary that cannot be loaded).
             */
            pr_err("sucompat: exec failed after root escape: %ld, killing task\n", ret);
            do_exit(SIGKILL);
        }
    } else {
        // Only grant the scoped driver capability after the selected root
        // profile has been applied successfully.
        su_fd = ksu_install_su_fd();
        if (su_fd < 0) {
            pr_warn("install su session fd failed: %d\n", su_fd);
        }
    }
    return ret;

do_orig_execve:
    return ksu_syscall_table[orig_nr](regs);
}

long ksu_handle_execve_sucompat(const char __user **filename_user, int orig_nr, struct pt_regs *regs)
{
    return ksu_handle_execve_sucompat_common(filename_user, (const char __user *const __user *)PT_REGS_PARM2(regs),
                                             PT_REGS_PARM3(regs), false, orig_nr, regs);
}

long ksu_handle_execveat_sucompat(const char __user **filename_user, int orig_nr, struct pt_regs *regs)
{
    return ksu_handle_execve_sucompat_common(filename_user, (const char __user *const __user *)PT_REGS_PARM3(regs),
                                             PT_REGS_SYSCALL_PARM4(regs), true, orig_nr, regs);
}
#endif /* !CONFIG_KSU_SUSFS */

#ifdef CONFIG_KSU_SUSFS
// ---------------- SUSFS 模式（50_add_susfs 基线 hook 入口） ----------------
// 与上面的 LKM pt_regs 版并存：SUSFS GKI 内核里 hook 挂在 fs/exec.c、
// fs/open.c、fs/stat.c 源码层，操作对象是 struct filename（内核态路径），
// allow-uid 门控由 50_ 的调用点完成。签名必须与 50_ 的 extern 声明一致。

/*
 * R-02, SUSFS path: the 50_add_susfs fs/exec.c hook calls
 * ksu_handle_execveat_sucompat() before bprm_execve() and
 * ksu_handle_post_execveat_sucompat() only after bprm_execve() returns.
 * Failures between the two (bad envp/argv, E2BIG, allocation failures, ...)
 * jump to out_free and skip the post hook entirely, after the pre-hook has
 * already committed the root creds. A thread flag records the pending escape:
 * the post hook kills on a failed exec and clears the flag on success, while
 * a queued TWA_RESUME task_work kills the task on syscall exit whenever the
 * flag is still set, covering the early-failure path too.
 *
 * Thread-flag bit 36 is used: SUSFS uses 33-35 and KernelSU's
 * TIF_KSU_DISABLE_ESCAPE_WITH_ROOT is 63 (all other bits are arch/generic).
 */
#define TIF_KSU_SU_ESCAPE_PENDING 36

struct ksu_su_escape_work {
    struct callback_head cb;
};

static void ksu_su_escape_work_fn(struct callback_head *cb)
{
    struct ksu_su_escape_work *work = container_of(cb, struct ksu_su_escape_work, cb);

    kfree(work);
    /* do_exit() itself runs task_work while PF_EXITING is set; a recursive
     * do_exit() would hit the kernel's "recursive fault" path. The task is
     * already dying, so its root creds cannot reach user mode. */
    if (current->flags & PF_EXITING)
        return;
    if (test_and_clear_thread_flag(TIF_KSU_SU_ESCAPE_PENDING)) {
        pr_err("sucompat: su exec did not complete after root escape, killing task\n");
        do_exit(SIGKILL);
    }
}

static int ksu_su_escape_track(void)
{
    struct ksu_su_escape_work *work = kzalloc(sizeof(*work), GFP_KERNEL);

    if (!work)
        return -ENOMEM;
    work->cb.func = ksu_su_escape_work_fn;
    set_thread_flag(TIF_KSU_SU_ESCAPE_PENDING);
    if (task_work_add(current, &work->cb, TWA_RESUME)) {
        clear_thread_flag(TIF_KSU_SU_ESCAPE_PENDING);
        kfree(work);
        return -EAGAIN;
    }
    return 0;
}

static void ksu_su_escape_untrack(void)
{
    /*
     * 不调 task_work_cancel()：它的签名在 stable 线里被改过两次且不可统一 ——
     * 旧内核是 task_work_cancel(task, task_work_func_t)，6.6.87+/5.10.224+ 的
     * task_work 重构（commit 68cbd415 "s/task_work_cancel()/task_work_cancel_func()/"，
     * 后续重新引入 task_work_cancel(task, callback_head *)）后只收 callback_head *。
     * 同一 6.6 线的不同 sublevel 都不同（AK3 2026-12-18 真机构建 6.6.87 实测：
     * passing 'void (struct callback_head *)' to parameter of type 'struct callback_head *'
     * → -Wincompatible-pointer-types 报错）。
     *
     * 调用方已经 test_and_clear_thread_flag(TIF_KSU_SU_ESCAPE_PENDING)，所以队列里那条
     * work 在返回用户态时由 ksu_su_escape_work_fn 自己看到标志已清（不误杀任务）并 kfree。
     * 这里保持空操作即可，跨内核版本都能编译。
     */
    (void)current;
}

enum ksu_su_post_exec_action {
    KSU_SU_POST_EXEC_NONE = 0,
    KSU_SU_POST_EXEC_INSTALL_FD,
    KSU_SU_POST_EXEC_KILL,
};

static enum ksu_su_post_exec_action ksu_sucompat_post_exec_action(bool escape_pending, int retval)
{
    if (ksu_sucompat_should_kill_on_failed_exec(escape_pending) && retval < 0)
        return KSU_SU_POST_EXEC_KILL;
    if (retval >= 0)
        return KSU_SU_POST_EXEC_INSTALL_FD;
    return KSU_SU_POST_EXEC_NONE;
}

// init/zygote 阶段的 execve 处理。返回 0 表示已处理（外层结束），
// 非 0 表示继续后续 sucompat 判定。
static int ksu_handle_execveat_init(struct filename *filename, struct user_arg_ptr *argv_user,
                                    struct user_arg_ptr *envp_user)
{
    int ret;

    if (current->pid == 1)
        return -EINVAL;

    if (!is_init(current_cred()))
        return -EINVAL;

    if (unlikely(!strcmp(filename->name, KSUD_PATH))) {
        struct ksu_sulog_pending_event *pending_sucompat = NULL;

        pr_info("hook_manager: escape to root for init executing ksud: %d\n", current->pid);
        if (filename->uptr && argv_user->ptr.native)
            pending_sucompat = ksu_sulog_capture_sucompat(filename->uptr, argv_user->ptr.native, GFP_KERNEL);
        escape_to_root_for_init();
        ksu_sulog_emit_pending(pending_sucompat, 0, GFP_KERNEL);
        return 0;
    }

    if (likely(!strstr(filename->name, "/app_process") && !strstr(filename->name, "/adbd") &&
               !strstr(filename->name, "/stub_zygote"))) {
        pr_info("susfs: mark no sucompat checks for pid: '%d', exec: '%s'\n", current->pid, filename->name);
        susfs_set_current_proc_no_su();
        // - marking proc umounted here is useless because only zygote spawned processes will umount
        //   the sus mounts, tho other susfs features still rely on proc_umounted check, but
        //   it is fine to not spoof for init spawned processes.
        return 0;
    }

#ifdef CONFIG_COMPAT
    if (unlikely(envp_user->is_compat))
        ret = ksu_adb_root_handle_execveat_susfs(filename->name, (void ***)&envp_user->ptr.compat);
    else
#endif
        ret = ksu_adb_root_handle_execveat_susfs(filename->name, (void ***)&envp_user->ptr.native);

    if (ret)
        pr_err("adb root failed: %d\n", ret);

    return ret;
}

// 允许的进程 exec "/system/bin/su"：提权成功后原地改写 struct filename 为
// ksud 路径。返回 0 表示进入 su 会话（50_ 的调用点据此在 exec 后补装 su fd）。
int ksu_handle_execveat_sucompat(int *fd, struct filename **filename_ptr, void *argv_user, void *envp_user,
                                 int *__never_use_flags)
{
    struct filename *filename;
    struct ksu_sulog_pending_event *pending_sucompat = NULL;
    int ret;

    (void)fd;
    (void)__never_use_flags;

    if (unlikely(!filename_ptr || !argv_user || !envp_user))
        return -EINVAL;

    filename = *filename_ptr;
    if (IS_ERR_OR_NULL(filename) || !filename->name)
        return -EINVAL;

    if (!ksu_handle_execveat_init(filename, (struct user_arg_ptr *)argv_user, (struct user_arg_ptr *)envp_user))
        return -EINVAL;

    if (!(__ksu_is_allow_uid_for_current(current_uid().val)))
        return -EINVAL;

    if (strcmp(filename->name, su_path))
        return -EINVAL;

    if (current_chrooted()) {
        pr_err(
            "ksu_handle_execveat_sucompat: su found but NOT allowed! Because current process is running in chrooted environment\n");
        return -EINVAL;    }

    /*
     * 2026-11-13 (audit F02): the SUSFS branch used to call
     * escape_with_root_profile() directly, with no exec-policy check at all --
     * so on a CONFIG_KSU_SUSFS build a restricted uid got the full root
     * profile by running plain interactive su, while the same request was
     * refused on the normal path. The exec-policy gate above only guards the
     * other compilation branch, and syscall_hook_manager.c disables the
     * duplicate exec dispatcher in SUSFS mode, so there is nothing else to
     * catch it. Until the restricted-exec protocol lands, fail closed here:
     * a restricted uid may not use this entry at all.
     */
    if (unlikely(ksu_exec_policy_is_restricted(current_uid().val))) {
        pr_err("ksu_handle_execveat_sucompat: restricted uid denied on the SUSFS entry (exec policy is not enforced on this path)\n");
        return -EPERM;
    }

    {
        struct ksu_su_escape_state escape;
        bool escaped;

#ifdef CONFIG_COMPAT
        if (filename->uptr && !((struct user_arg_ptr *)argv_user)->is_compat)
#else
        if (filename->uptr)
#endif
            pending_sucompat =
                ksu_sulog_capture_sucompat(filename->uptr, ((struct user_arg_ptr *)argv_user)->ptr.native, GFP_KERNEL);

        ksu_su_escape_begin(&escape);
        ret = escape_with_root_profile();
        escaped = ksu_su_escape_end(&escape);
        ksu_sulog_emit_pending(pending_sucompat, ret, GFP_KERNEL);
        if (ret) {
            pr_err("escape_with_root_profile() failed: %d\n", ret);
            return ret;
        }
        /*
         * R-02: the root profile is committed now, before the exec has even
         * started. Record it so a failed exec cannot return to user mode with
         * those credentials; if the record cannot be installed, fail closed
         * and terminate the task here instead of continuing unguarded.
         */
        if (ksu_sucompat_should_kill_on_failed_exec(escaped) && ksu_su_escape_track()) {
            pr_err("sucompat: cannot track su escape after root commit, killing task\n");
            do_exit(SIGKILL);
        }
    }

    // 上游 susfs4ksu 同款原地改写：filename->name 指向 struct filename 内联的
    // iname 缓冲（EMBEDDED_NAME_MAX，约 4KB），写入 15 字节的 ksud 路径安全，
    // 不引入 putname/引用计数的跨代差异。
    pr_info("ksu_handle_execveat_sucompat: su->ksud!\n");
    memcpy((void *)filename->name, ksud_path, sizeof(ksud_path));
    return 0;
}

int ksu_handle_post_execveat_sucompat(int *fd, struct filename **filename_ptr, void *argv_user, void *envp_user,
                                      int *__never_use_flags, int *retval)
{
    bool escape_pending;
    enum ksu_su_post_exec_action action;

    (void)fd;
    (void)filename_ptr;
    (void)argv_user;
    (void)envp_user;
    (void)__never_use_flags;

    escape_pending = test_and_clear_thread_flag(TIF_KSU_SU_ESCAPE_PENDING);
    ksu_su_escape_untrack();
    action = ksu_sucompat_post_exec_action(escape_pending, *retval);
    if (action == KSU_SU_POST_EXEC_KILL) {
        /* If a fatal signal already marked the task exiting, do_exit() would
         * recurse; the task is dying and cannot return to user mode anyway. */
        if (!(current->flags & PF_EXITING)) {
            pr_err("sucompat: exec failed after root escape: %d, killing task\n", *retval);
            do_exit(SIGKILL);
        }
    }
    if (action == KSU_SU_POST_EXEC_INSTALL_FD)
        (void)ksu_install_su_fd();
    return 0;
}

// 50_ 的 fs/exec.c 在 sdcard 未解密阶段（susfs_is_sdcard_android_data_not_decrypted
// static key 开启时）走本入口；先做 ksud/init 阶段标记，再走 sucompat。
int ksu_handle_execveat(int *fd, struct filename **filename_ptr, void *argv, void *envp, int *flags)
{
    struct filename *filename;

    (void)flags;

    if (filename_ptr) {
        filename = *filename_ptr;
        if (!IS_ERR(filename) && filename->name)
            ksu_handle_execveat_ksud(filename->name, (struct user_arg_ptr *)argv);
    }

    return ksu_handle_execveat_sucompat(fd, filename_ptr, argv, envp, flags);
}

int ksu_handle_faccessat(int *dfd, struct filename **filename, int *mode, int *__unused_flags)
{
    (void)dfd;
    (void)mode;

    if (unlikely(IS_ERR(*filename) || (*filename)->name == NULL))
        return 0;

    if (likely(memcmp((*filename)->name, su_path, sizeof(su_path))))
        return 0;

    if (current_chrooted()) {
        pr_err(
            "ksu_handle_faccessat: su found but NOT allowed! Because current process is running in chrooted environment\n");
        return 0;
    }

    pr_info("ksu_handle_faccessat: su->sh!\n");
    memcpy((void *)(*filename)->name, sh_path, sizeof(sh_path));
    return 0;
}

int ksu_handle_stat(int *dfd, struct filename **filename, int *flags)
{
    (void)dfd;
    (void)flags;

    if (unlikely(IS_ERR(*filename) || (*filename)->name == NULL))
        return 0;

    if (likely(memcmp((*filename)->name, su_path, sizeof(su_path))))
        return 0;

    if (current_chrooted()) {
        pr_err(
            "ksu_handle_stat: su found but NOT allowed! Because current process is running in chrooted environment\n");
        return 0;
    }

    pr_info("ksu_handle_stat: su->sh!\n");
    memcpy((void *)(*filename)->name, sh_path, sizeof(sh_path));
    return 0;
}
#endif /* CONFIG_KSU_SUSFS */

// sucompat: permitted process can execute 'su' to gain root access.
void __init ksu_sucompat_init()
{
    if (ksu_register_feature_handler(&su_compat_handler)) {
        pr_err("Failed to register su_compat feature handler\n");
    }
}

void __exit ksu_sucompat_exit()
{
    ksu_unregister_feature_handler(KSU_FEATURE_SU_COMPAT);
}
