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
 * type: both the source and target SID are rewritten, because a root denial
 * can expose the xecpro domain in either field.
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

static u32 avc_spoof_sids[AVC_MAX_SIDS];
static u32 avc_spoof_priv_app_sid;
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

static void avc_spoof_sid(u32 *sid)
{
    if (avc_sid_is_ours(*sid))
        *sid = avc_spoof_priv_app_sid;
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
    avc_spoof_sid(ssid);
    avc_spoof_sid(tsid);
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

static int avc_spoof_resolve_all(void)
{
    static const char *const source_contexts[] = {
        KERNEL_SU_CONTEXT,
        KSU_FILE_CONTEXT,
        "u:r:su:s0",
        "u:r:ksu:s0",
    };
    static const char *const replacement_contexts[] = {
        "u:r:priv_app:s0:c512,c768",
        "u:r:untrusted_app:s0:c512,c768",
        "u:r:platform_app:s0:c512,c768",
        "u:r:shell:s0",
    };
    u32 sid;
    int i;
    int ret = -ENOENT;

    memset(avc_spoof_sids, 0, sizeof(avc_spoof_sids));
    for (i = 0; i < ARRAY_SIZE(source_contexts); i++) {
        if (!avc_spoof_resolve_sid(source_contexts[i], &sid))
            avc_spoof_add_sid(sid);
    }
    if (!avc_spoof_sids[0]) {
        pr_warn("avc_spoof: no XEC/SUSFS source context resolved; disabled\n");
        return -ENOENT;
    }

    for (i = 0; i < ARRAY_SIZE(replacement_contexts); i++) {
        if (!avc_spoof_resolve_sid(replacement_contexts[i], &sid)) {
            avc_spoof_priv_app_sid = sid;
            ret = 0;
            break;
        }
    }
    if (ret) {
        pr_warn("avc_spoof: no replacement app context resolved; disabled\n");
        return ret;
    }
    pr_info("avc_spoof: source SIDs resolved; replacement SID %u\n", avc_spoof_priv_app_sid);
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
    avc_spoof_priv_app_sid = 0;
#endif
}
