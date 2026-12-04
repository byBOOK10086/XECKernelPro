// File-content protection complements raw block protection. It is a denial
// policy, not a snapshot: existing data remains in place and reads keep working.
#include <linux/cred.h>
#include <linux/fs.h>
#include <linux/mm.h>
#include <linux/mount.h>
#include <linux/namei.h>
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

/* mapping_map_writable() uses atomic_inc_unless_negative(i_mmap_writable), so a
 * negative counter refuses every new shared writable mapping. cmpxchg from
 * exactly 0 both proves there is no live writer and latches the deny atomically;
 * the kernel's mapping_deny_writable() helper is not available on every KMI we
 * support, so keep our own pair with the same semantics. */
static int pg_mapping_deny_writable(struct address_space *mapping)
{
    return atomic_cmpxchg(&mapping->i_mmap_writable, 0, -1) == 0 ? 0 : -EBUSY;
}

static void pg_mapping_allow_writable(struct address_space *mapping)
{
    atomic_cmpxchg(&mapping->i_mmap_writable, -1, 0);
}

#define PG_MAX_SUPERS 128
#define PG_MAX_MAPPINGS 65536
struct pg_mapping_guard {
    struct list_head list;
    struct inode *inode;
    struct address_space *mapping;
};
static LIST_HEAD(pg_mapping_guards);
static u32 pg_mapping_count;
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

bool ksu_partition_guard_files_denied(struct inode *inode, int mask)
{
    // Character-device payloads are not files on the protected filesystem.
    // Binder, input, display and the manager's control fd must keep working.
    return (mask & (MAY_WRITE | MAY_APPEND)) && pg_file_protected(inode) &&
           (S_ISREG(inode->i_mode) || S_ISDIR(inode->i_mode) || S_ISLNK(inode->i_mode));
}

bool ksu_partition_guard_files_mapping_denied(struct inode *inode)
{
    return inode && S_ISREG(inode->i_mode) && pg_inode_selected(inode, true);
}

bool ksu_partition_guard_files_ioctl_denied(struct inode *inode)
{
    // Filesystem-specific mutating ioctls have no universal allowlist. Refuse
    // all regular-file/directory ioctls while frozen, including read-only ones.
    return pg_file_protected(inode) && (S_ISREG(inode->i_mode) || S_ISDIR(inode->i_mode));
}

static int pg_file_deny(struct inode *inode, const char *operation)
{
    char object[64];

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

typedef int (*pg_setattr_t)(PG_ATTR_PREFIX struct dentry *, struct iattr *);
static int pg_setattr_entry(PG_ATTR_PREFIX struct dentry *dentry, struct iattr *attr)
{
    struct inode *inode = d_backing_inode(dentry);
    pg_setattr_t original = (pg_setattr_t)pg_setattr_hook.original;

    if (pg_file_protected(inode))
        return pg_file_deny(inode, "inode:setattr");
    return original ? original(PG_ATTR_ARGS dentry, attr) : 0;
}

typedef int (*pg_setxattr_t)(PG_XATTR_PREFIX struct dentry *, const char *, const void *, size_t, int);
static int pg_setxattr_entry(PG_XATTR_PREFIX struct dentry *dentry, const char *name, const void *value, size_t size,
                             int flags)
{
    struct inode *inode = d_backing_inode(dentry);
    pg_setxattr_t original = (pg_setxattr_t)pg_setxattr_hook.original;

    if (pg_file_protected(inode))
        return pg_file_deny(inode, "inode:setxattr");
    return original ? original(PG_XATTR_ARGS dentry, name, value, size, flags) : 0;
}

typedef int (*pg_removexattr_t)(PG_XATTR_PREFIX struct dentry *, const char *);
static int pg_removexattr_entry(PG_XATTR_PREFIX struct dentry *dentry, const char *name)
{
    struct inode *inode = d_backing_inode(dentry);
    pg_removexattr_t original = (pg_removexattr_t)pg_removexattr_hook.original;

    if (pg_file_protected(inode))
        return pg_file_deny(inode, "inode:removexattr");
    return original ? original(PG_XATTR_ARGS dentry, name) : 0;
}

typedef int (*pg_mount_t)(const char *, const struct path *, const char *, unsigned long, void *);
static int pg_mount_entry(const char *device, const struct path *path, const char *type, unsigned long flags,
                          void *data)
{
    pg_mount_t original = (pg_mount_t)pg_mount_hook.original;
    struct inode *inode = d_backing_inode(path->dentry);

    if (pg_file_protected(inode))
        return pg_file_deny(inode, "mount:cover");
    return original ? original(device, path, type, flags, data) : 0;
}

typedef int (*pg_umount_t)(struct vfsmount *, int);
static int pg_umount_entry(struct vfsmount *mnt, int flags)
{
    pg_umount_t original = (pg_umount_t)pg_umount_hook.original;
    struct inode *inode = d_backing_inode(mnt->mnt_root);

    if (pg_file_protected(inode))
        return pg_file_deny(inode, "mount:umount");
    return original ? original(mnt, flags) : 0;
}

typedef int (*pg_remount_t)(struct super_block *, void *);
static int pg_remount_entry(struct super_block *sb, void *data)
{
    pg_remount_t original = (pg_remount_t)pg_remount_hook.original;
    struct inode *inode = d_backing_inode(sb->s_root);

    if (pg_file_protected(inode))
        return pg_file_deny(inode, "mount:remount");
    return original ? original(sb, data) : 0;
}

typedef int (*pg_move_t)(const struct path *, const struct path *);
static int pg_move_entry(const struct path *from, const struct path *to)
{
    pg_move_t original = (pg_move_t)pg_move_hook.original;
    struct inode *source = d_backing_inode(from->dentry);
    struct inode *target = d_backing_inode(to->dentry);

    if (pg_file_protected(source))
        return pg_file_deny(source, "mount:move-source");
    if (pg_file_protected(target))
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

/* Called only while pg_lock serializes activation and teardown. Holding
 * the inode pins its address_space until the matching allow on rollback. */
static int ksu_partition_guard_mapping_hold(struct inode *inode)
{
    struct pg_mapping_guard *guard;
    int ret;

    if (pg_mapping_count == PG_MAX_MAPPINGS)
        return -E2BIG;
    guard = kmalloc(sizeof(*guard), GFP_KERNEL);
    if (!guard)
        return -ENOMEM;
    guard->inode = igrab(inode);
    if (!guard->inode) {
        kfree(guard);
        return -EBUSY;
    }
    guard->mapping = inode->i_mapping;
    ret = pg_mapping_deny_writable(guard->mapping);
    if (ret) {
        iput(guard->inode);
        kfree(guard);
        return ret;
    }
    list_add_tail(&guard->list, &pg_mapping_guards);
    pg_mapping_count++;
    return 0;
}

static int pg_super_preflight(struct super_block *sb, u32 *count)
{
    struct inode *inode;
    int ret = 0;

    spin_lock(&sb->s_inode_list_lock);
    list_for_each_entry (inode, &sb->s_inodes, i_sb_list) {
        if (!S_ISREG(inode->i_mode))
            continue;
        if (++*count > PG_MAX_MAPPINGS) {
            ret = -E2BIG;
            break;
        }
        if (mapping_writably_mapped(inode->i_mapping)) {
            ret = -EBUSY;
            break;
        }
    }
    spin_unlock(&sb->s_inode_list_lock);
    return ret;
}

static int pg_super_deny_mappings(struct super_block *sb)
{
    struct inode *inode;
    int ret;

    spin_lock(&sb->s_inode_list_lock);
    list_for_each_entry (inode, &sb->s_inodes, i_sb_list) {
        struct inode *held;

        if (!S_ISREG(inode->i_mode))
            continue;
        held = igrab(inode);
        if (!held)
            continue;
        /* Allocation and iput may sleep. Successful guards retain a reference
         * across the unlock, so the iterator's current list node stays live. */
        spin_unlock(&sb->s_inode_list_lock);
        ret = ksu_partition_guard_mapping_hold(held);
        iput(held);
        if (ret)
            return ret;
        cond_resched();
        spin_lock(&sb->s_inode_list_lock);
    }
    spin_unlock(&sb->s_inode_list_lock);
    return 0;
}

static void pg_release_mappings(void)
{
    struct pg_mapping_guard *guard, *next;

    list_for_each_entry_safe (guard, next, &pg_mapping_guards, list) {
        list_del(&guard->list);
        pg_mapping_allow_writable(guard->mapping);
        iput(guard->inode);
        kfree(guard);
    }
    pg_mapping_count = 0;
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
    u32 i, mappings = pg_mapping_count;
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
    // Predictable failures should not briefly deny ordinary writes during
    // preparation. Writable mappings of protected /data still fail closed.
    for (i = 0; i < pg_super_count; i++) {
        ret = pg_super_preflight(pg_supers[i], &mappings);
        if (ret) {
            if (strict)
                goto fail;
            /* Compatible mode: existing writable file mappings cannot be
             * revoked, so tolerate them and keep denying new ones. */
            pr_warn("partition_guard: compatible mode tolerates existing file mappings (%d)\n", ret);
            ret = 0;
        }
    }
    // Deny new LSM mapping requests before enumerating live inodes. Atomic mapping
    // deny references also cover mmap requests which already passed the LSM.
    smp_store_release(&pg_files_preparing, true);
    for (i = 0; i < pg_super_count; i++) {
        ret = pg_super_deny_mappings(pg_supers[i]);
        if (ret) {
            if (strict)
                goto fail;
            pr_warn("partition_guard: compatible mode skips mapping deny (%d)\n", ret);
            ret = 0;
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
    pg_release_mappings();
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
