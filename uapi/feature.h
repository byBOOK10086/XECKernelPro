/* SPDX-License-Identifier: GPL-2.0-only WITH Linux-syscall-note */
#ifndef __KSU_UAPI_FEATURE_H
#define __KSU_UAPI_FEATURE_H

enum ksu_feature_id {
    KSU_FEATURE_SU_COMPAT = 0,
    KSU_FEATURE_KERNEL_UMOUNT = 1,
    KSU_FEATURE_SULOG = 2,
    KSU_FEATURE_ADB_ROOT = 3,
    KSU_FEATURE_SELINUX_HIDE = 4,
    // 5 was webview_zygote_umount (v3.3.0), keep it unused so stale configs don't apply
    KSU_FEATURE_SHELL_SU_ADB_ONLY = 6,

    // XECKernelPro extension: arm the APatch-style superkey guard over
    // policy-mutating ioctls (requires a superkey to be set first).
    KSU_FEATURE_SUPERKEY_GUARD = 7,

    // 8 was the boot-partition guard (removed in 31464). Keep the id retired
    // (out of range) so a stale feature config can never arm another feature.

    KSU_FEATURE_MAX
};

#endif
