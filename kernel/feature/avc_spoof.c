// SPDX-License-Identifier: GPL-2.0
/*
 * AVC audit SID spoofing.
 *
 * The hook only rewrites the SIDs passed to slow_avc_audit(), i.e. the values
 * used to render "scontext=" / "tcontext=".  It never changes the AVC decision,
 * the policy, or the target object's real label.
 *
 * The shape follows SukiSU Nova / KOWX712's KernelSU avc_spoof implementation
 * (GPL-2.0-only), extended for XECKernelPro's xecpro domain and xecpro_file
 * type.
 *
 * Both fields must stay *well formed*, and they are not the same kind of
 * context:
 *
 *   scontext  the subject of the decision -> always a process context,
 *             u:r:<domain>:s0[:categories]
 *   tcontext  the object of the decision  -> for the file/lnk_file/dir classes
 *             an object context, u:object_r:<type>:s0[:categories]
 *
 * An earlier revision rewrote both fields to the same process context, so a
 * hidden file type produced records like
 *
 *   avc: denied { read } ... tcontext=u:r:priv_app:s0:c512,c768 tclass=file
 *
 * No SELinux policy can ever emit that: an object label has role object_r, and
 * priv_app is a domain type.  Detection tools (Maple / 春秋 等) parse avc
 * records and report exactly this mismatch as an "abnormal SELinux context", so
 * one replacement SID is resolved per side and a side with no resolvable
 * replacement is left untouched instead of being filled with a context the
 * policy itself would never produce.
 */
#include <linux/atomic.h>
#include <linux/kernel.h>
#include <linux/kprobes.h>
#include <linux/moduleparam.h>
#include <linux/security.h>
#include <linux/string.h>
#include <linux/types.h>
#include <linux/version.h>

#include "arch.h"
#include "feature/avc_spoof.h"
#include "klog.h" // IWYU pragma: keep
#include "selinux/selinux.h"

#define AVC_MAX_SIDS 4

/* SIDs of our own contexts: the xecpro/su/ksu domains and xecpro_file. */
static u32 avc_spoof_sids[AVC_MAX_SIDS];
/* Subject-side replacement: a process context. */
static u32 avc_spoof_proc_sid;
/* Object-side replacement: an object (type) context. */
static u32 avc_spoof_obj_sid;
static atomic_t avc_spoof_disabled = ATOMIC_INIT(1);
static bool avc_spoof_initialized;
static bool avc_spoof_enabled = true;
module_param_named(avc_spoof, avc_spoof_enabled, bool, 0444);

#ifdef CONFIG_KPROBES
static struct kprobe avc_spoof_kp = {
    .symbol_name = "slow_avc_audit",
    .pre_handler = NULL,
};
#endif

static bool avc_sid_is_ours(u32 sid)
{
    int i;

    if (!sid)
        return false;
    for (i = 0; i < AVC_MAX_SIDS; i++) {
        if (avc_spoof_sids[i] && avc_spoof_sids[i] == sid)
            return true;
    }
    return false;
}

/* A zero replacement means "this side has no usable context": leave it alone. */
static void avc_spoof_sid(u32 *sid, u32 replacement)
{
    if (!replacement)
        return;
    if (avc_sid_is_ours(*sid))
        *sid = replacement;
}

static int avc_spoof_pre_handler(struct kprobe *kp, struct pt_regs *regs)
{
    u32 *ssid;
    u32 *tsid;

    (void)kp;
    if (atomic_read(&avc_spoof_disabled))
        return 0;

#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 4, 0)
    ssid = (u32 *)&PT_REGS_PARM1(regs);
    tsid = (u32 *)&PT_REGS_PARM2(regs);
#else
    /* Before 6.4 slow_avc_audit() had a leading selinux_state argument. */
    ssid = (u32 *)&PT_REGS_PARM2(regs);
    tsid = (u32 *)&PT_REGS_PARM3(regs);
#endif
    avc_spoof_sid(ssid, avc_spoof_proc_sid);
    avc_spoof_sid(tsid, avc_spoof_obj_sid);
    return 0;
}

static int avc_spoof_resolve_sid(const char *context, u32 *sid)
{
    int ret = security_secctx_to_secid(context, strlen(context), sid);

    if (ret) {
        *sid = 0;
        pr_warn("avc_spoof: cannot resolve %s: %d\n", context, ret);
        return ret;
    }
    return 0;
}

static void avc_spoof_add_sid(u32 sid)
{
    int i;

    if (!sid)
        return;
    for (i = 0; i < AVC_MAX_SIDS; i++) {
        if (!avc_spoof_sids[i]) {
            avc_spoof_sids[i] = sid;
            return;
        }
        if (avc_spoof_sids[i] == sid)
            return;
    }
}

/* 按顺序取第一个能解析出来的上下文；全都失败时把结果清零。 */
static int avc_spoof_resolve_first(const char *const *contexts, size_t count, u32 *sid)
{
    size_t i;

    for (i = 0; i < count; i++) {
        if (!avc_spoof_resolve_sid(contexts[i], sid))
            return 0;
    }
    *sid = 0;
    return -ENOENT;
}

static int avc_spoof_resolve_all(void)
{
    static const char *const source_contexts[] = {
        KERNEL_SU_CONTEXT,
        KSU_FILE_CONTEXT,
        "u:r:su:s0",
        "u:r:ksu:s0",
    };
    /* 源侧：必须是进程上下文。 */
    static const char *const process_contexts[] = {
        "u:r:priv_app:s0:c512,c768",
        "u:r:untrusted_app:s0:c512,c768",
        "u:r:platform_app:s0:c512,c768",
        "u:r:shell:s0",
    };
    /*
     * 目标侧：必须是对象上下文。app_data_file 带应用分类是最常见的形态
     * （untrusted_app 读写 app 数据的拒绝就是这么写的），不带分类的版本和
     * system_file 用于策略里没有分类约束的设备。
     */
    static const char *const object_contexts[] = {
        "u:object_r:app_data_file:s0:c512,c768",
        "u:object_r:app_data_file:s0",
        "u:object_r:system_file:s0",
        "u:object_r:rootfs:s0",
    };
    u32 sid;
    int i;

    memset(avc_spoof_sids, 0, sizeof(avc_spoof_sids));
    for (i = 0; i < ARRAY_SIZE(source_contexts); i++) {
        if (!avc_spoof_resolve_sid(source_contexts[i], &sid))
            avc_spoof_add_sid(sid);
    }
    if (!avc_spoof_sids[0]) {
        pr_warn("avc_spoof: no XEC/SUSFS source context resolved; disabled\n");
        return -ENOENT;
    }

    if (avc_spoof_resolve_first(process_contexts, ARRAY_SIZE(process_contexts), &avc_spoof_proc_sid)) {
        pr_warn("avc_spoof: no replacement process context resolved; disabled\n");
        return -ENOENT;
    }
    /*
     * 目标侧解析不出来就不动 tsid：少隐藏一个字段不会暴露我们的目录结构，
     * 但写一个策略永远生成不出来的对象上下文，等于给检测工具送证据。
     */
    if (avc_spoof_resolve_first(object_contexts, ARRAY_SIZE(object_contexts), &avc_spoof_obj_sid))
        pr_warn("avc_spoof: no replacement object context resolved; tcontext kept as-is\n");

    pr_info("avc_spoof: source SIDs resolved; process SID %u, object SID %u\n", avc_spoof_proc_sid, avc_spoof_obj_sid);
    return 0;
}

void ksu_avc_spoof_init(void)
{
#ifdef CONFIG_KPROBES
    int ret;

    if (avc_spoof_initialized)
        return;
    if (!avc_spoof_enabled) {
        pr_info("avc_spoof: disabled by module parameter\n");
        return;
    }
    if (avc_spoof_resolve_all())
        return;
    avc_spoof_kp.pre_handler = avc_spoof_pre_handler;
    ret = register_kprobe(&avc_spoof_kp);
    if (ret) {
        pr_warn("avc_spoof: register slow_avc_audit failed: %d\n", ret);
        /* A failed register can leave .addr populated; clear it so a later
         * retry is not rejected with -EINVAL by the kprobe core. */
        memset(&avc_spoof_kp, 0, sizeof(avc_spoof_kp));
        avc_spoof_kp.symbol_name = "slow_avc_audit";
        avc_spoof_kp.pre_handler = avc_spoof_pre_handler;
        return;
    }
    avc_spoof_initialized = true;
    atomic_set(&avc_spoof_disabled, 0);
    pr_info("avc_spoof: slow_avc_audit hook enabled\n");
#else
    pr_info("avc_spoof: CONFIG_KPROBES is unavailable\n");
#endif
}

void ksu_avc_spoof_exit(void)
{
#ifdef CONFIG_KPROBES
    if (!avc_spoof_initialized)
        return;
    atomic_set(&avc_spoof_disabled, 1);
    unregister_kprobe(&avc_spoof_kp);
    avc_spoof_initialized = false;
    memset(&avc_spoof_sids, 0, sizeof(avc_spoof_sids));
    avc_spoof_proc_sid = 0;
    avc_spoof_obj_sid = 0;
#endif
}
