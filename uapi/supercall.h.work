#ifndef __KSU_UAPI_SUPERCALL_H
#define __KSU_UAPI_SUPERCALL_H

#include <linux/ioctl.h>
#include <linux/types.h>

#include "uapi/app_profile.h"

// 2: allowlist v4 root profile flags
// 3: scoped su-session driver fd
// 4: add KSU_GET_INFO_FLAG_BUNDLED
// 5: add EVENT_SERVICES with a start/skip result
// 6: add KSU_IOCTL_LOOKUP_SYMBOLS and KSU_GET_INFO_FLAG_PREINIT; modules.rc and preinit may live under /metadata/vold/ksu
// 7: add configurable boot-partition guard configuration and by-name statistics
static const __u32 KERNEL_SU_UAPI_VERSION = 7;

/*
 * Version reported to *non-manager* callers through the root-detection
 * interfaces (ioctl KSU_IOCTL_GET_INFO / legacy prctl CMD_GET_VERSION).
 *
 * Downstream consumers such as Zygisk Next / ReZygisk classify the root
 * implementation as "TooOld" unless the reported version reaches their
 * MIN_KSU_VERSION (10940 in ReZygisk), while older builds of the same code
 * base additionally enforced an upper bound (MAX_KSU_VERSION = 20000) and
 * classified anything above it as "Abnormal" - in which case *every* feature,
 * the denylist included, is silently disabled.
 *
 * This fork reports KERNEL_SU_VERSION >= 31000, far above the legacy upper
 * bound, so the externally visible version is clamped into the window that
 * both generations accept. Current builds no longer enforce an upper bound, so
 * 11999 is deliberately conservative: it satisfies the lower bound and stays
 * clear of the historical upper-bound check at the same time.
 *
 * Note that a matching version is *not* sufficient on its own: consumers also
 * probe the official daemon paths (/data/adb/ksud, /data/adb/ksu/bin/ksud) and
 * bail out with "Inexistent"/"Abnormal" when the binary is missing. Those paths
 * are mirrored by ksud; see `link_daemon_to` in userspace/ksud/src/utils.rs.
 *
 * Only non-manager callers are clamped: the manager app still receives the real
 * KERNEL_SU_VERSION so its about screen keeps showing the true build.
 */
static const __u32 KSU_COMPAT_REPORTED_VERSION = 11999;

/* Magic numbers for reboot hook to install fd */
static const __u32 KSU_INSTALL_MAGIC1 = 0xDEADBEEF;
static const __u32 KSU_INSTALL_MAGIC2 = 0xCAFEBABE;
static const __u32 KSU_FULL_VERSION_STRING = 255;

struct ksu_become_daemon_cmd {
    __u8 token[65]; /* Input: daemon token (null-terminated) */
};

static const __u32 EVENT_POST_FS_DATA = 1;
static const __u32 EVENT_BOOT_COMPLETED = 2;
static const __u32 EVENT_MODULE_MOUNTED = 3;
static const __u32 EVENT_SERVICES = 4;

static const __u32 KSU_GET_INFO_FLAG_LKM = (1U << 0);
static const __u32 KSU_GET_INFO_FLAG_MANAGER = (1U << 1);
static const __u32 KSU_GET_INFO_FLAG_LATE_LOAD = (1U << 2);
static const __u32 KSU_GET_INFO_FLAG_PR_BUILD = (1U << 3);
static const __u32 KSU_GET_INFO_FLAG_BUNDLED = (1U << 4);
/* The preinit runner will run module preinit actions on boot */
static const __u32 KSU_GET_INFO_FLAG_PREINIT = (1U << 5);

struct ksu_get_info_cmd {
    __u32 version; /* Output: KERNEL_SU_VERSION */
    __u32 flags; /* Output: KSU_GET_INFO_FLAG_* bits */
    __u32 features; /* Output: max feature ID supported */
    __u32 uapi_version; /* Output: KERNEL_SU_UAPI_VERSION */
};

struct ksu_get_info_legacy_cmd {
    __u32 version; /* Output: KERNEL_SU_VERSION */
    __u32 flags; /* Output: KSU_GET_INFO_FLAG_* bits */
    __u32 features; /* Output: max feature ID supported */
};

struct ksu_report_event_cmd {
    __u32 event; /* Input: EVENT_POST_FS_DATA, EVENT_BOOT_COMPLETED, etc. */
};

struct ksu_set_sepolicy_cmd {
    __u64 data_len; /* Input: bytes of serialized command payload */
    __aligned_u64 data; /* Input: pointer to serialized payload */
};

struct ksu_sepolicy_cmd_hdr {
    __u32 cmd; /* Input: command type, CMD_* */
    __u32 subcmd; /* Input: command subtype */
};
/*
 * After each ksu_sepolicy_cmd_hdr, command arguments are encoded sequentially as:
 * [u32 len][len bytes][\0], where len excludes the trailing '\0'.
 * len == 0 represents ALL.
 * Argument count is derived from cmd:
 * KSU_SEPOLICY_CMD_NORMAL_PERM=4, KSU_SEPOLICY_CMD_XPERM=5,
 * KSU_SEPOLICY_CMD_TYPE_STATE=1, KSU_SEPOLICY_CMD_TYPE=2,
 * KSU_SEPOLICY_CMD_TYPE_ATTR=2, KSU_SEPOLICY_CMD_ATTR=1,
 * KSU_SEPOLICY_CMD_TYPE_TRANSITION=5, KSU_SEPOLICY_CMD_TYPE_CHANGE=4,
 * KSU_SEPOLICY_CMD_GENFSCON=3.
 */

struct ksu_check_safemode_cmd {
    __u8 in_safe_mode; /* Output: true if in safe mode, false otherwise */
};

/* deprecated */
struct ksu_get_allow_list_cmd {
    __u32 uids[128]; /* Output: array of allowed/denied UIDs */
    __u32 count; /* Output: number of UIDs in array */
    __u8 allow; /* Input: true for allow list, false for deny list */
};

struct ksu_new_get_allow_list_cmd {
    __u16 count; /* Input / Output: number of UIDs in array */
    __u16 total_count; /* Output: total number of UIDs in requested list */
    __u32 uids[0]; /* Output: array of allowed/denied UIDs */
};

struct ksu_uid_granted_root_cmd {
    __u32 uid; /* Input: target UID to check */
    __u8 granted; /* Output: true if granted, false otherwise */
};

struct ksu_uid_should_umount_cmd {
    __u32 uid; /* Input: target UID to check */
    __u8 should_umount; /* Output: true if should umount, false otherwise */
};

struct ksu_get_manager_appid_cmd {
    __u32 appid; /* Output: manager app id */
};

struct ksu_get_app_profile_cmd {
    struct app_profile profile; /* Input/Output: app profile structure */
};

struct ksu_set_app_profile_cmd {
    struct app_profile profile; /* Input: app profile structure */
};

struct ksu_get_feature_cmd {
    __u32 feature_id; /* Input: feature ID (enum ksu_feature_id) */
    __u64 value; /* Output: feature value/state */
    __u8 supported; /* Output: KSU_FEATURE_FLAG_* bits, 0 if feature is not supported */
};

#define KSU_FEATURE_FLAG_SUPPORTED (1 << 0)
/* Value is forced by boot config (force_feature param), SET_FEATURE is refused */
#define KSU_FEATURE_FLAG_FORCED (1 << 1)

struct ksu_set_feature_cmd {
    __u32 feature_id; /* Input: feature ID (enum ksu_feature_id) */
    __u64 value; /* Input: feature value/state to set */
};

struct ksu_get_wrapper_fd_cmd {
    __u32 fd; /* Input: userspace fd */
    __u32 flags; /* Input: flags of userspace fd */
};

struct ksu_manage_mark_cmd {
    __u32 operation; /* Input: KSU_MARK_* */
    __s32 pid; /* Input: target pid (0 for all processes) */
    __u32 result; /* Output: for get operation - mark status or reg_count */
};

static const __u32 KSU_MARK_GET = 1;
static const __u32 KSU_MARK_MARK = 2;
static const __u32 KSU_MARK_UNMARK = 3;
static const __u32 KSU_MARK_REFRESH = 4;

struct ksu_nuke_ext4_sysfs_cmd {
    __aligned_u64 arg; /* Input: mnt pointer */
};

struct ksu_add_try_umount_cmd {
    __aligned_u64 arg; /* char ptr, this is the mountpoint */
    __u32 flags; /* this is the flag we use for it */
    __u8 mode; /* denotes what to do with it 0:wipe_list 1:add_to_list 2:delete_entry */
};

struct ksu_get_sulog_fd_cmd {
    __u32 flags; /* Input: reserved for future use, must be 0 */
};

/*
 * Batch kernel image symbol lookup. Returns the number of symbols found; the
 * address of a symbol that does not exist in the running kernel is set to 0.
 * Matches like ksuinit's /proc/kallsyms walk: a kernel symbol name is cut at
 * its first '$', else at ".llvm.", and the first match in kallsyms order wins.
 * Module symbols are never returned.
 */
struct ksu_lookup_symbols_cmd {
    __aligned_u64 names; /* Input: user pointer to `count` user pointers to null-terminated names */
    __aligned_u64 addrs; /* Output: user pointer to `count` __u64 symbol addresses */
    __u32 count; /* Input: number of symbols, at most KSU_LOOKUP_SYMBOLS_MAX */
    __u32 flags; /* Input: reserved for future use, must be 0 */
};

static const __u32 KSU_LOOKUP_SYMBOLS_MAX = 1024;

static const __u8 KSU_UMOUNT_WIPE = 0; /* ignore everything and wipe list */
static const __u8 KSU_UMOUNT_ADD = 1; /* add entry (path + flags) */
static const __u8 KSU_UMOUNT_DEL = 2; /* delete entry, strcmp */

/* IOCTL command definitions */
static const __u32 KSU_IOCTL_GRANT_ROOT = _IOC(_IOC_NONE, 'K', 1, 0);
static const __u32 KSU_IOCTL_GET_INFO = _IOR('K', 2, struct ksu_get_info_cmd);
/* deprecated */
static const __u32 KSU_IOCTL_GET_INFO_LEGACY = _IOC(_IOC_READ, 'K', 2, 0);
static const __u32 KSU_IOCTL_REPORT_EVENT = _IOC(_IOC_WRITE, 'K', 3, 0);
static const __u32 KSU_IOCTL_SET_SEPOLICY = _IOC(_IOC_READ | _IOC_WRITE, 'K', 4, 0);
static const __u32 KSU_IOCTL_CHECK_SAFEMODE = _IOC(_IOC_READ, 'K', 5, 0);
/* deprecated */
static const __u32 KSU_IOCTL_GET_ALLOW_LIST = _IOC(_IOC_READ | _IOC_WRITE, 'K', 6, 0);
/* deprecated */
static const __u32 KSU_IOCTL_GET_DENY_LIST = _IOC(_IOC_READ | _IOC_WRITE, 'K', 7, 0);
static const __u32 KSU_IOCTL_NEW_GET_ALLOW_LIST = _IOWR('K', 6, struct ksu_new_get_allow_list_cmd);
static const __u32 KSU_IOCTL_NEW_GET_DENY_LIST = _IOWR('K', 7, struct ksu_new_get_allow_list_cmd);
static const __u32 KSU_IOCTL_UID_GRANTED_ROOT = _IOC(_IOC_READ | _IOC_WRITE, 'K', 8, 0);
static const __u32 KSU_IOCTL_UID_SHOULD_UMOUNT = _IOC(_IOC_READ | _IOC_WRITE, 'K', 9, 0);
static const __u32 KSU_IOCTL_GET_MANAGER_APPID = _IOC(_IOC_READ, 'K', 10, 0);
static const __u32 KSU_IOCTL_GET_APP_PROFILE = _IOC(_IOC_READ | _IOC_WRITE, 'K', 11, 0);
static const __u32 KSU_IOCTL_SET_APP_PROFILE = _IOC(_IOC_WRITE, 'K', 12, 0);
static const __u32 KSU_IOCTL_GET_FEATURE = _IOC(_IOC_READ | _IOC_WRITE, 'K', 13, 0);
static const __u32 KSU_IOCTL_SET_FEATURE = _IOC(_IOC_WRITE, 'K', 14, 0);
static const __u32 KSU_IOCTL_GET_WRAPPER_FD = _IOC(_IOC_WRITE, 'K', 15, 0);
static const __u32 KSU_IOCTL_MANAGE_MARK = _IOC(_IOC_READ | _IOC_WRITE, 'K', 16, 0);
static const __u32 KSU_IOCTL_NUKE_EXT4_SYSFS = _IOC(_IOC_WRITE, 'K', 17, 0);
static const __u32 KSU_IOCTL_ADD_TRY_UMOUNT = _IOC(_IOC_WRITE, 'K', 18, 0);
static const __u32 KSU_IOCTL_SET_INIT_PGRP = _IO('K', 19);
static const __u32 KSU_IOCTL_GET_SULOG_FD = _IOW('K', 20, struct ksu_get_sulog_fd_cmd);
static const __u32 KSU_IOCTL_DISABLE_ESCAPE_TO_ROOT = _IO('K', 21);
static const __u32 KSU_IOCTL_LOOKUP_SYMBOLS = _IOW('K', 22, struct ksu_lookup_symbols_cmd);

struct ksu_set_spoof_version_cmd {
    __u8 release[65]; /* Input: e.g., "5.10.115-android12-9-g00000000" */
    __u8 version[65]; /* Input: e.g., "#1 SMP PREEMPT Thu Jan 1 00:00:00 UTC 2026" */
};

// List current umount entries
struct ksu_list_try_umount_cmd {
    __aligned_u64 arg; // User buffer
    __u32 buf_size; // Buffer size provided by userspace
};

// Other command structures
struct ksu_get_full_version_cmd {
    char version_full[255]; // Output: full version string
};

struct ksu_hook_type_cmd {
    char hook_type[32]; // Output: hook type string
};

/*
 * 98 号命令的结构体。Zygisk Next / ReZygisk 在探测「当前 root 实现是什么」时按
 * 这个布局读取：字段名 mode、长度 16、内容是 hook 模式字符串。
 * 它跟上面 101 号命令的 ksu_hook_type_cmd 是不兼容的两套协议（命令号、字段名、
 * 长度都不同），只提供 101 号会让对方的探测落空。
 */
struct ksu_get_hook_mode_cmd {
    char mode[16]; // Output: "Tracepoint" / "Kprobes" / "Inline (SUSFS)"
};

// Other IOCTL command definitions
// 98 号：Zygisk Next / ReZygisk 的 root 实现探测命令（对应 ksu_get_hook_mode_cmd）
static const __u32 KSU_IOCTL_GET_HOOK_MODE = _IOC(_IOC_READ, 'K', 98, 0);
static const __u32 KSU_IOCTL_GET_FULL_VERSION = _IOC(_IOC_READ, 'K', 100, 0);
static const __u32 KSU_IOCTL_HOOK_TYPE = _IOC(_IOC_READ, 'K', 101, 0);
static const __u32 KSU_IOCTL_LIST_TRY_UMOUNT = _IOC(_IOC_READ | _IOC_WRITE, 'K', 103, 0);
static const __u32 KSU_IOCTL_SET_SPOOF_VERSION = _IOC(_IOC_WRITE, 'K', 104, 0);

/*
 * XECKernelPro extension (ioctl 110/111, outside the upstream numbering
 * blocks): capability-level restricted su authorization. A restricted uid
 * may only obtain root via `su -c <command>` when the command's first
 * token (basename match) is on the whitelist; GRANT_ROOT and interactive
 * su are denied for restricted uids. Upstream commands keep their numbers
 * and semantics untouched.
 */
#define KSU_EXEC_POLICY_MAX 8
#define KSU_EXEC_POLICY_PATH 96

struct ksu_exec_policy_cmd {
    __u32 uid;
    __u32 count; /* 0 = unrestrict */
    __u8 restricted;
    __u8 reserved[3];
    __u8 paths[KSU_EXEC_POLICY_MAX][KSU_EXEC_POLICY_PATH];
};

static const __u32 KSU_IOCTL_SET_EXEC_POLICY = _IOW('K', 110, struct ksu_exec_policy_cmd);
static const __u32 KSU_IOCTL_GET_EXEC_POLICY = _IOWR('K', 111, struct ksu_exec_policy_cmd);

/*
 * XECKernelPro extension (ioctl 112/113/114): APatch-style superkey guard.
 * The kernel stores only the SHA-256 of the key; while the guard is armed
 * (feature KSU_FEATURE_SUPERKEY_GUARD), policy-mutating ioctls additionally
 * require the calling driver fd to be authenticated first via
 * KSU_IOCTL_SUPERKEY_AUTH. GRANT_ROOT is not guarded (per-uid allow list
 * already governs app su; a key slot would break standard su clients).
 */
#define KSU_SUPERKEY_HASH_LEN 32
#define KSU_SUPERKEY_MAX_LEN 64

struct ksu_superkey_cmd {
    __u8 new_key[KSU_SUPERKEY_MAX_LEN]; /* NUL-terminated plaintext */
    __u8 old_key[KSU_SUPERKEY_MAX_LEN]; /* proof-of-possession when changing */
    __u8 has_old; /* first set = 0 */
    __u8 clear; /* 1 = clear the key (old_key still required) */
    __u8 reserved[2];
};

struct ksu_superkey_auth_cmd {
    __u8 key[KSU_SUPERKEY_MAX_LEN]; /* NUL-terminated plaintext */
};

struct ksu_superkey_status_cmd {
    __u8 set; /* a key is present */
    __u8 guard_armed; /* key present AND guard feature on */
    __u8 reserved[6];
};

static const __u32 KSU_IOCTL_SET_SUPERKEY = _IOW('K', 112, struct ksu_superkey_cmd);
static const __u32 KSU_IOCTL_SUPERKEY_AUTH = _IOW('K', 113, struct ksu_superkey_auth_cmd);
static const __u32 KSU_IOCTL_SUPERKEY_STATUS = _IOWR('K', 114, struct ksu_superkey_status_cmd);

/*
 * XECKernelPro extension (ioctl 115/116): per-app uname identity. After the
 * real uname(2) fills the userspace buffer, release/version are rewritten
 * per uid (kernel uts state is untouched, so init/sshd style consumers of
 * the kernel-side uts stay honest). An empty string keeps the real field;
 * enabled = 0 removes the entry. 32-bit compat processes are not covered
 * (the syscall dispatcher skips them).
 */
#define KSU_UTS_SPOOF_LEN 65

struct ksu_uts_spoof_cmd {
    __u32 uid;
    __u8 enabled; /* 0 = remove the entry */
    __u8 reserved[3];
    __u8 release[KSU_UTS_SPOOF_LEN]; /* NUL-terminated; "" keeps real */
    __u8 version[KSU_UTS_SPOOF_LEN]; /* NUL-terminated; "" keeps real */
};

static const __u32 KSU_IOCTL_SET_UTS_SPOOF = _IOW('K', 115, struct ksu_uts_spoof_cmd);
static const __u32 KSU_IOCTL_GET_UTS_SPOOF = _IOWR('K', 116, struct ksu_uts_spoof_cmd);

/*
 * XECKernelPro extension (ioctl 117/118): manager-owned full partition guard
 * configuration and by-name discovery statistics. All supported classes are
 * selected by default. Each selected bit protects the unslotted name and its
 * exact _a/_b variants. Discovery is performed by the kernel below /dev/block;
 * duplicate aliases are counted only once.
 *
 * Activation resolves selected aliases and installs raw-write protection.
 * Immutable boot-chain devices are also set read-only. ALL_RAW includes every
 * discovered by-name/mapper block alias. FILES additionally denies mutation of
 * the current mounted filesystems, including data and dev directory contents.
 * Character-device data I/O remains available. The default is disabled; once
 * enabled only the manager or the physical boot rescue can disable it.
 */
#define KSU_PARTITION_GUARD_VERSION 1
#define KSU_PARTITION_GUARD_BOOT (1ULL << 0)
#define KSU_PARTITION_GUARD_INIT_BOOT (1ULL << 1)
#define KSU_PARTITION_GUARD_VENDOR_BOOT (1ULL << 2)
#define KSU_PARTITION_GUARD_VENDOR_KERNEL_BOOT (1ULL << 3)
#define KSU_PARTITION_GUARD_DTBO (1ULL << 4)
#define KSU_PARTITION_GUARD_RECOVERY (1ULL << 5)
#define KSU_PARTITION_GUARD_VBMETA (1ULL << 6)
#define KSU_PARTITION_GUARD_VBMETA_SYSTEM (1ULL << 7)
#define KSU_PARTITION_GUARD_VBMETA_VENDOR (1ULL << 8)
#define KSU_PARTITION_GUARD_SYSTEM (1ULL << 9)
#define KSU_PARTITION_GUARD_VENDOR (1ULL << 10)
#define KSU_PARTITION_GUARD_DATA (1ULL << 11)
#define KSU_PARTITION_GUARD_DEV (1ULL << 12)
#define KSU_PARTITION_GUARD_ALL_RAW (1ULL << 13)
#define KSU_PARTITION_GUARD_FILES (1ULL << 14)
/* Baseband/boot-chain preset: modem, modemst1/2, fsg, fsc, mdm1m9kefs*,
 * apdp, devcfg, devinfo, persist, misc. Raw writes are denied; the devices are
 * never forced read-only because the modem legitimately writes fsg/fsc. */
#define KSU_PARTITION_GUARD_BASEBAND (1ULL << 15)
#define KSU_PARTITION_GUARD_KNOWN_MASK                                                                        \
    (KSU_PARTITION_GUARD_BOOT | KSU_PARTITION_GUARD_INIT_BOOT | KSU_PARTITION_GUARD_VENDOR_BOOT |            \
     KSU_PARTITION_GUARD_VENDOR_KERNEL_BOOT | KSU_PARTITION_GUARD_DTBO | KSU_PARTITION_GUARD_RECOVERY |       \
     KSU_PARTITION_GUARD_VBMETA | KSU_PARTITION_GUARD_VBMETA_SYSTEM | KSU_PARTITION_GUARD_VBMETA_VENDOR |     \
     KSU_PARTITION_GUARD_SYSTEM | KSU_PARTITION_GUARD_VENDOR | KSU_PARTITION_GUARD_DATA |                     \
     KSU_PARTITION_GUARD_DEV | KSU_PARTITION_GUARD_ALL_RAW | KSU_PARTITION_GUARD_FILES |            \
     KSU_PARTITION_GUARD_BASEBAND)
#define KSU_PARTITION_GUARD_DEFAULT_MASK KSU_PARTITION_GUARD_KNOWN_MASK

/* reserved[0] carries mode flags on SET; reserved[1] must stay zero.
 * STRICT: refuse to arm when existing writable mappings cannot be revoked and
 * deny every caller (including root) while armed. Without it the guard runs in
 * compatible mode: existing mappings are tolerated, only new ones are refused,
 * and root/manager/inode-owner writes stay allowed. */
#define KSU_PARTITION_GUARD_FLAG_STRICT (1ULL << 0)
#define KSU_PARTITION_GUARD_KNOWN_FLAGS KSU_PARTITION_GUARD_FLAG_STRICT

struct ksu_partition_guard_cmd {
    __u32 version; /* Input: KSU_PARTITION_GUARD_VERSION */
    __u32 enabled; /* Input/output: 0 or 1 */
    __u64 protected_mask; /* Input/output: KSU_PARTITION_GUARD_* bits */
    __u32 protected_count; /* Output: selected partition classes */
    __u32 partition_count; /* Output: unique by-name entries discovered */
    __u32 matched_count; /* Output: unique selected aliases discovered */
    __u32 scan_errors; /* Output: inaccessible/oversized scan items */
    __u32 resolved_count; /* Output: selected aliases resolved during activation */
    __u32 missing_count; /* Output: selected aliases that failed resolution */
    __u32 ro_failures; /* Output: block-device read-only updates that failed */
    __u32 bypassed; /* Output: physical safe-mode bypass for this boot */
    __u64 matched_mask; /* Output: selected classes with at least one alias */
    __u64 reserved[2]; /* Must be zero on input */
};

static const __u32 KSU_IOCTL_GET_PARTITION_GUARD = _IOWR('K', 117, struct ksu_partition_guard_cmd);
static const __u32 KSU_IOCTL_SET_PARTITION_GUARD = _IOW('K', 118, struct ksu_partition_guard_cmd);

#endif // __KSU_H_SUPERCALL_UAPI
