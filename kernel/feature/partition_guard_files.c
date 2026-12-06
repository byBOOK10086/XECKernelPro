// File-content protection complements raw block protection. It is a denial
// policy, not a snapshot: existing data remains in place and reads keep working.
#include <linux/cred.h>
#include <linux/fs.h>
#include <linux/mm.h>
#include <linux/mount.h>
#include <linux/namei.h>
#include <linux/ratelimit.h>
#include <linux/rcupdate.h>
#include <linux/sched.h>
#include <linux/slab.h>
#include <linux/version.h>

#include "feature/partition_guard.h"
#include "hook/lsm_hook.h"
#include "sulog/event.h"
#include "uapi/supercall.h"
#include "klog.h"

#include <linux/atomic.h>

/* New shared writable mappings are refused by the LSM mmap/mprotect hooks
 * below for every caller that the selected mode does not exempt (compatible
 * mode keeps its root/manager/owner exemptions; strict has none). There is no
 * safe way to revoke a mapping that already exists: the kernel's
 * mapping_deny_writable() refuses when i_mmap_writable is positive, and forcing
 * it negative would corrupt the refcount. Strict mode therefore preflights for
 * existing mappings and refuses to arm; compatible mode leaves those mappings
 * alone. */
#define PG_MAX_SUPERS 128
static struct super_block *pg_supers[PG_MAX_SUPERS];
static u32 pg_super_count;
static struct path pg_dev_path;
static bool pg_dev_path_valid;
static struct super_block *pg_dev_super;
/* /data (userdata) is deliberately never file-frozen: the user contract keeps
 * the data directory writable so Android stays usable, while raw writes to the
 * userdata block device are still covered by the block gate. */
static struct super_block *pg_data_super;
static bool pg_data_super_held;
static bool pg_files_preparing;
static bool pg_files_ready;
static bool pg_files_hooks_installed;
static int pg_prepare_error;

static bool pg_selected_super(struct super_block *sb)
{
    u32 i;

    if (!sb || sb == READ_ONCE(pg_dev_super) || sb == READ_ONCE(pg_data_super))
        return false;
    for (i = 0; i < READ_ONCE(pg_super_count); i++) {
        if (READ_ONCE(pg_supers[i]) == sb)
            return true;
    }
    return false;
}

static bool pg_inode_selected(struct inode *inode, bool preparing)
{
    bool protected = false;

    if (!inode)
        return false;
    rcu_read_lock();
    if ((smp_load_acquire(&pg_files_ready) && ksu_partition_guard_enabled()) ||
        (preparing && smp_load_acquire(&pg_files_preparing)))
    protected = pg_selected_super(inode->i_sb);
    rcu_read_unlock();
    return protected;
}

static bool pg_file_protected(struct inode *inode)
{
    return pg_inode_selected(inode, false);
}

/* The file layer must never wedge the running system. Kernel threads and init
 * own the mounts and the metadata the device boots with; denying their writes
 * freezes the system instead of protecting a partition, and no partition
 * protection contract needs it. The block gate still covers raw writes. */
static bool pg_file_deny_allowed(void)
{
    if (current->flags & PF_KTHREAD)
        return false;
    if (task_tgid_nr(current) <= 1)
        return false;
    return true;
}

bool ksu_partition_guard_files_denied(struct inode *inode, int mask)
{
    // Character-device payloads are not files on the protected filesystem.
    // Binder, input, display and the manager's control fd must keep working.
    return (mask & (MAY_WRITE | MAY_APPEND)) && pg_file_protected(inode) &&
           (S_ISREG(inode->i_mode) || S_ISDIR(inode->i_mode) || S_ISLNK(inode->i_mode)) && pg_file_deny_allowed();
}

bool ksu_partition_guard_files_mapping_denied(struct inode *inode)
{
    return inode && S_ISREG(inode->i_mode) && pg_inode_selected(inode, true) && pg_file_deny_allowed();
}

bool ksu_partition_guard_files_ioctl_denied(struct inode *inode)
{
    // Filesystem-specific mutating ioctls have no universal allowlist. Refuse
    // all regular-file/directory ioctls while frozen, including read-only ones.
    return pg_file_protected(inode) && (S_ISREG(inode->i_mode) || S_ISDIR(inode->i_mode)) && pg_file_deny_allowed();
}

/* A frozen filesystem denies at operation frequency: every retrying service,
 * every filesystem daemon and every app that touches the mount comes back here.
 * The audit emit allocates from the atomic pool, so emitting per denial turned a
 * working guard into an allocation storm in atomic context and stalled the
 * device. Rate limit the emit and keep the return value per-call. */
static DEFINE_RATELIMIT_STATE(pg_file_deny_rl, HZ, 20);

static int pg_file_deny(struct inode *inode, const char *operation)
{
    char object[64];

    if (!__ratelimit(&pg_file_deny_rl))
        return -EPERM;
    scnprintf(object, sizeof(object), "fs/%u:%u/inode/%lu", MAJOR(inode->i_sb->s_dev), MINOR(inode->i_sb->s_dev),
              inode->i_ino);
    ksu_sulog_emit_kernel_event(-EPERM, object, operation, GFP_ATOMIC);
    return -EPERM;
}

static struct ksu_lsm_hook pg_setattr_hook, pg_setxattr_hook, pg_removexattr_hook;
static struct ksu_lsm_hook pg_mount_hook, pg_umount_hook, pg_remount_hook, pg_move_hook;

/* inode_setattr only gained the mnt_idmap argument in 6.9; the xattr hooks got
 * it earlier (6.3) because the idmapped-mount work started there. Keeping the
 * two thresholds separate matters: a replacement function whose prototype does
 * not match the LSM slot passes compilation and then corrupts every argument. */
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 9, 0)
#define PG_ATTR_PREFIX struct mnt_idmap *idmap,
#define PG_ATTR_ARGS idmap,
#else
#define PG_ATTR_PREFIX
#define PG_ATTR_ARGS
#endif
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 3, 0)
#define PG_XATTR_PREFIX struct mnt_idmap *idmap,
#define PG_XATTR_ARGS idmap,
#elif LINUX_VERSION_CODE >= KERNEL_VERSION(5, 12, 0)
#define PG_XATTR_PREFIX struct user_namespace *mnt_userns,
#define PG_XATTR_ARGS mnt_userns,
#else
#define PG_XATTR_PREFIX
#define PG_XATTR_ARGS
#endif

/* Every file-layer entry point funnels through this predicate: a protected
 * inode is only denied when the caller is an ordinary task. Keeping the check
 * in one place is what stops a kernel thread (writeback, kswapd, an fs daemon)
 * from being refused its own metadata work while the guard is armed. */
static bool pg_file_blocked(struct inode *inode)
{
    return pg_file_protected(inode) && pg_file_deny_allowed();
}

typedef int (*pg_setattr_t)(PG_ATTR_PREFIX struct dentry *, struct iattr *);
static int pg_setattr_entry(PG_ATTR_PREFIX struct dentry *dentry, struct iattr *attr)
{
    struct inode *inode = d_backing_inode(dentry);
    pg_setattr_t original = (pg_setattr_t)pg_setattr_hook.original;

    if (pg_file_blocked(inode))
        return pg_file_deny(inode, "inode:setattr");
    return original ? original(PG_ATTR_ARGS dentry, attr) : 0;
}

typedef int (*pg_setxattr_t)(PG_XATTR_PREFIX struct dentry *, const char *, const void *, size_t, int);
static int pg_setxattr_entry(PG_XATTR_PREFIX struct dentry *dentry, const char *name, const void *value, size_t size,
                             int flags)
{
    struct inode *inode = d_backing_inode(dentry);
    pg_setxattr_t original = (pg_setxattr_t)pg_setxattr_hook.original;

    if (pg_file_blocked(inode))
        return pg_file_deny(inode, "inode:setxattr");
    return original ? original(PG_XATTR_ARGS dentry, name, value, size, flags) : 0;
}

typedef int (*pg_removexattr_t)(PG_XATTR_PREFIX struct dentry *, const char *);
static int pg_removexattr_entry(PG_XATTR_PREFIX struct dentry *dentry, const char *name)
{
    struct inode *inode = d_backing_inode(dentry);
    pg_removexattr_t original = (pg_removexattr_t)pg_removexattr_hook.original;

    if (pg_file_blocked(inode))
        return pg_file_deny(inode, "inode:removexattr");
    return original ? original(PG_XATTR_ARGS dentry, name) : 0;
}

typedef int (*pg_mount_t)(const char *, const struct path *, const char *, unsigned long, void *);
static int pg_mount_entry(const char *device, const struct path *path, const char *type, unsigned long flags,
                          void *data)
{
    pg_mount_t original = (pg_mount_t)pg_mount_hook.original;
    struct inode *inode = d_backing_inode(path->dentry);

    if (pg_file_blocked(inode))
        return pg_file_deny(inode, "mount:cover");
    return original ? original(device, path, type, flags, data) : 0;
}

typedef int (*pg_umount_t)(struct vfsmount *, int);
static int pg_umount_entry(struct vfsmount *mnt, int flags)
{
    pg_umount_t original = (pg_umount_t)pg_umount_hook.original;
    struct inode *inode = d_backing_inode(mnt->mnt_root);

    if (pg_file_blocked(inode))
        return pg_file_deny(inode, "mount:umount");
    return original ? original(mnt, flags) : 0;
}

typedef int (*pg_remount_t)(struct super_block *, void *);
static int pg_remount_entry(struct super_block *sb, void *data)
{
    pg_remount_t original = (pg_remount_t)pg_remount_hook.original;
    struct inode *inode = d_backing_inode(sb->s_root);

    if (pg_file_blocked(inode))
        return pg_file_deny(inode, "mount:remount");
    return original ? original(sb, data) : 0;
}

typedef int (*pg_move_t)(const struct path *, const struct path *);
static int pg_move_entry(const struct path *from, const struct path *to)
{
    pg_move_t original = (pg_move_t)pg_move_hook.original;
    struct inode *source = d_backing_inode(from->dentry);
    struct inode *target = d_backing_inode(to->dentry);

    if (pg_file_blocked(source))
        return pg_file_deny(source, "mount:move-source");
    if (pg_file_blocked(target))
        return pg_file_deny(target, "mount:move-target");
    return original ? original(from, to) : 0;
}

static struct ksu_lsm_hook *const pg_file_hooks[] = {
    &pg_setattr_hook, &pg_setxattr_hook, &pg_removexattr_hook, &pg_mount_hook,
    &pg_umount_hook,  &pg_remount_hook,  &pg_move_hook,
};

static int pg_install_file_hooks(void)
{
    u32 i;
    int ret;

    if (pg_files_hooks_installed)
        return 0;
#define PG_INIT(member, variable, callback)                                                                            \
    variable = (struct ksu_lsm_hook)KSU_LSM_HOOK_INIT(member, "selinux_" #member, callback, 0)
/* SELinux registers its sb_mount/sb_umount slots as selinux_mount() and
 * selinux_umount(), not selinux_sb_mount()/selinux_sb_umount(). Hooking the
 * derived name fails at runtime and takes the whole file layer (and therefore
 * the default guard mask) down with it. */
#define PG_INIT_TARGET(member, variable, callback, target)                                                             \
    variable = (struct ksu_lsm_hook)KSU_LSM_HOOK_INIT(member, target, callback, 0)
    PG_INIT(inode_setattr, pg_setattr_hook, pg_setattr_entry);
    PG_INIT(inode_setxattr, pg_setxattr_hook, pg_setxattr_entry);
    PG_INIT(inode_removexattr, pg_removexattr_hook, pg_removexattr_entry);
    PG_INIT_TARGET(sb_mount, pg_mount_hook, pg_mount_entry, "selinux_mount");
    PG_INIT_TARGET(sb_umount, pg_umount_hook, pg_umount_entry, "selinux_umount");
    PG_INIT(sb_remount, pg_remount_hook, pg_remount_entry);
    PG_INIT(move_mount, pg_move_hook, pg_move_entry);
#undef PG_INIT
#undef PG_INIT_TARGET
    for (i = 0; i < ARRAY_SIZE(pg_file_hooks); i++) {
        ret = ksu_lsm_hook(pg_file_hooks[i]);
        if (ret) {
            while (i)
                ksu_lsm_unhook(pg_file_hooks[--i]);
            return ret;
        }
    }
    pg_files_hooks_installed = true;
    return 0;
}

static void pg_keep_super(struct super_block *sb)
{
    if (sb == pg_dev_super || sb == READ_ONCE(pg_data_super) || pg_selected_super(sb) || pg_prepare_error)
        return;
    if (pg_super_count == PG_MAX_SUPERS) {
        pg_prepare_error = -E2BIG;
        return;
    }
    if (!atomic_inc_not_zero(&sb->s_active)) {
        pg_prepare_error = -EBUSY;
        return;
    }
    pg_supers[pg_super_count++] = sb;
}

/* Called only while pg_lock serializes activation and teardown. It checks for
 * mappings that already exist before the guard arms. There is no safe way to
 * revoke those, so strict mode refuses to arm and compatible mode keeps them. */
static int pg_super_preflight(struct super_block *sb)
{
    struct inode *inode;
    int ret = 0;

    spin_lock(&sb->s_inode_list_lock);
    list_for_each_entry (inode, &sb->s_inodes, i_sb_list) {
        if (!S_ISREG(inode->i_mode))
            continue;
        if (mapping_writably_mapped(inode->i_mapping)) {
            ret = -EBUSY;
            break;
        }
    }
    spin_unlock(&sb->s_inode_list_lock);
    return ret;
}

int ksu_partition_guard_files_prepare(u64 mask, bool strict)
{
    // Resolve the live filesystems, including existing overlay mounts. Never
    // replace their contents with a factory baseline. /metadata, /persist and
    // /mnt are deliberately absent: they are not part of the block classes the
    // mask selects, and their files are written at runtime by non-root system
    // services (keystore2, wifi/sensor calibration daemons, runtime mounts), so
    // freezing them would break normal use in both modes.
    static const char *const anchors[] = {
        "/", "/data", "/system", "/vendor", "/product", "/system_ext", "/odm",
    };
    u32 i;
    int ret;

    if (!(mask & KSU_PARTITION_GUARD_FILES))
        return 0;
    ret = pg_install_file_hooks();
    if (ret)
        return ret;
    // /dev contains live IPC/property memory, not a persistent partition.
    // The user selected raw block protection there, with no devtmpfs freeze.
    // Hold its identity so bind aliases cannot accidentally reselect it.
    ret = kern_path("/dev", LOOKUP_FOLLOW, &pg_dev_path);
    if (ret)
        goto fail;
    pg_dev_path_valid = true;
    pg_dev_super = pg_dev_path.dentry->d_sb;
    pg_prepare_error = 0;
    /* Resolve and pin /data only to identify (and exclude) it. */
    {
        struct path data_path;

        if (kern_path("/data", LOOKUP_FOLLOW, &data_path) == 0) {
            struct super_block *data_sb = data_path.dentry->d_sb;

            path_put(&data_path);
            if (atomic_inc_not_zero(&data_sb->s_active)) {
                pg_data_super = data_sb;
                pg_data_super_held = true;
            } else {
                /* Without a live reference the identity of the userdata
                 * superblock is not stable, and selecting it by dev_t could
                 * file-freeze /data. Refuse to prepare instead of risking the
                 * one filesystem the contract keeps writable. */
                pg_prepare_error = -EBUSY;
            }
        } else {
            pg_prepare_error = -ENODEV;
        }
    }
    for (i = 0; i < ARRAY_SIZE(anchors); i++) {
        struct path path;

        ret = kern_path(anchors[i], LOOKUP_FOLLOW, &path);
        if (ret) {
            // /data is mandatory for content protection.
            if (i == 1)
                pg_prepare_error = ret;
            continue;
        }
        pg_keep_super(path.dentry->d_sb);
        path_put(&path);
    }
    if (pg_prepare_error) {
        ret = pg_prepare_error;
        goto fail;
    }
    /* Close the mmap race before the preflight: while preparing is set, the
     * mmap/mprotect hooks deny new shared writable mappings to a selected
     * superblock (strict: every caller; compatible: every non-exempt caller).
     * Only strict mode needs the full preflight; compatible mode's contract is
     * to tolerate mappings that already exist, so it skips an inode scan that
     * would otherwise walk every file on /system and /vendor at boot. */
    smp_store_release(&pg_files_preparing, true);
    if (strict) {
        for (i = 0; i < pg_super_count; i++) {
            ret = pg_super_preflight(pg_supers[i]);
            if (ret)
                goto fail;
        }
    }
    smp_store_release(&pg_files_ready, true);
    return 0;
fail:
    ksu_partition_guard_files_disable();
    return ret;
}

void ksu_partition_guard_files_disable(void)
{
    u32 count = pg_super_count;

    smp_store_release(&pg_files_preparing, false);
    smp_store_release(&pg_files_ready, false);
    synchronize_rcu();
    ksu_partition_guard_files_exit();
    WRITE_ONCE(pg_super_count, 0);
    while (count) {
        struct super_block *sb = pg_supers[--count];

        pg_supers[count] = NULL;
        deactivate_super(sb);
    }
    WRITE_ONCE(pg_dev_super, NULL);
    if (pg_dev_path_valid) {
        path_put(&pg_dev_path);
        pg_dev_path_valid = false;
    }
    if (pg_data_super_held) {
        deactivate_super(pg_data_super);
        pg_data_super_held = false;
    }
    WRITE_ONCE(pg_data_super, NULL);
}

void ksu_partition_guard_files_exit(void)
{
    u32 count = ARRAY_SIZE(pg_file_hooks);

    if (pg_files_hooks_installed) {
        while (count)
            ksu_lsm_unhook(pg_file_hooks[--count]);
        pg_files_hooks_installed = false;
    }
}
