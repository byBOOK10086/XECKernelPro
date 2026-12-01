#include <linux/bitops.h>
#include <linux/blkdev.h>
#include <linux/dcache.h>
#include <linux/err.h>
#include <linux/fs.h>
#include <linux/kernel.h>
#include <linux/kdev_t.h>
#include <linux/mman.h>
#include <linux/mutex.h>
#include <linux/mm.h>
#include <linux/namei.h>
#include <linux/ratelimit.h>
#include <linux/sched.h>
#include <linux/slab.h>
#include <linux/string.h>
#include <linux/uaccess.h>
#include <linux/version.h>
#include <linux/cred.h>
#include <linux/rcupdate.h>

#include "feature/partition_guard.h"
#include "hook/lsm_hook.h"
#include "klog.h" // IWYU pragma: keep
#include "policy/feature.h"
#include "runtime/ksud_boot.h"
#include "sulog/event.h"
#include "uapi/supercall.h"
#include "util.h"
#include "ksu.h"
#include "manager/manager_identity.h"

#define PG_MAX_DEPTH 8
#define PG_MAX_DIRS 128
#define PG_NAME_LEN 256
#define PG_SCAN_PATH_LEN 512
#define PG_MAX_PATHS 512
#define PG_PATH_LEN 512

#define PG_MUTABLE_MASK                                                                                                \
    (KSU_PARTITION_GUARD_SYSTEM | KSU_PARTITION_GUARD_VENDOR | KSU_PARTITION_GUARD_DATA | KSU_PARTITION_GUARD_DEV)

struct pg_partition_def {
    const char *name;
    u64 bit;
};

static const struct pg_partition_def pg_partitions[] = {
    { "boot", KSU_PARTITION_GUARD_BOOT },
    { "init_boot", KSU_PARTITION_GUARD_INIT_BOOT },
    { "vendor_boot", KSU_PARTITION_GUARD_VENDOR_BOOT },
    { "vendor_kernel_boot", KSU_PARTITION_GUARD_VENDOR_KERNEL_BOOT },
    { "dtbo", KSU_PARTITION_GUARD_DTBO },
    { "recovery", KSU_PARTITION_GUARD_RECOVERY },
    { "vbmeta", KSU_PARTITION_GUARD_VBMETA },
    { "vbmeta_system", KSU_PARTITION_GUARD_VBMETA_SYSTEM },
    { "vbmeta_vendor", KSU_PARTITION_GUARD_VBMETA_VENDOR },
    { "system", KSU_PARTITION_GUARD_SYSTEM },
    { "vendor", KSU_PARTITION_GUARD_VENDOR },
    { "data", KSU_PARTITION_GUARD_DATA },
    { "userdata", KSU_PARTITION_GUARD_DATA },
    { "dev", KSU_PARTITION_GUARD_DEV },
};

/* Active device numbers are resolved from by-name paths on every activation. */
static DEFINE_MUTEX(pg_lock);
static char pg_paths[PG_MAX_PATHS][PG_PATH_LEN];
static u64 pg_path_masks[PG_MAX_PATHS];
static dev_t pg_devices[PG_MAX_PATHS];
static dev_t pg_parent_devices[PG_MAX_PATHS];
static bool pg_original_ro[PG_MAX_PATHS];
static bool pg_ro_changed[PG_MAX_PATHS];
static u64 pg_resolved_masks[PG_MAX_PATHS];
static struct file *pg_block_files[PG_MAX_PATHS];
static u32 pg_path_count;
static u32 pg_resolved_count;
static u32 pg_missing_count;
static u32 pg_ro_failures;
static u64 pg_protected_mask = KSU_PARTITION_GUARD_DEFAULT_MASK;
static bool pg_enabled;
static bool pg_activating;
static bool pg_bypassed;
static bool pg_hooks_installed;

/* Use the same per-device software flag as BLKROSET, never set_disk_ro:
 * changing a whole disk's flag would also affect unselected live partitions. */
static bool pg_device_ro(struct block_device *bdev)
{
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 12, 0)
    return bdev_test_flag(bdev, BD_READ_ONLY);
#elif LINUX_VERSION_CODE >= KERNEL_VERSION(5, 11, 0)
    return READ_ONCE(bdev->bd_read_only);
#else
    return READ_ONCE(bdev->bd_part->policy);
#endif
}

static void pg_set_device_ro(struct block_device *bdev, int readonly)
{
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 12, 0)
    if (readonly)
        bdev_set_flag(bdev, BD_READ_ONLY);
    else
        bdev_clear_flag(bdev, BD_READ_ONLY);
#elif LINUX_VERSION_CODE >= KERNEL_VERSION(5, 11, 0)
    WRITE_ONCE(bdev->bd_read_only, !!readonly);
#else
    WRITE_ONCE(bdev->bd_part->policy, !!readonly);
#endif
}

#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 1, 0)
#define PG_FILLDIR_RETURN bool
#define PG_FILLDIR_CONTINUE true
#else
#define PG_FILLDIR_RETURN int
#define PG_FILLDIR_CONTINUE 0
#endif

struct pg_scan_state {
    char pending[PG_MAX_DIRS][PG_SCAN_PATH_LEN];
    u8 pending_depth[PG_MAX_DIRS];
    u32 pending_count;
    char selected_paths[PG_MAX_PATHS][PG_PATH_LEN];
    u64 selected_masks[PG_MAX_PATHS];
    u32 partition_count;
    u32 matched_count;
    u32 scan_errors;
    int first_error;
    u64 protected_mask;
    u64 matched_mask;
};

struct pg_dir_context {
    struct dir_context ctx;
    struct pg_scan_state *state;
    const char *path;
    u32 depth;
    bool names_dir;
};

static u64 pg_partition_bit(const char *name, int namelen)
{
    size_t i;
    size_t name_len;

    if (namelen <= 0) {
        return 0;
    }
    name_len = namelen;
    for (i = 0; i < ARRAY_SIZE(pg_partitions); i++) {
        size_t len = strlen(pg_partitions[i].name);

        if ((name_len == len ||
             (name_len == len + 2 && name[len] == '_' && (name[len + 1] == 'a' || name[len + 1] == 'b'))) &&
            !memcmp(name, pg_partitions[i].name, len)) {
            return pg_partitions[i].bit;
        }
    }
    return 0;
}

static void pg_scan_error(struct pg_scan_state *state, int error)
{
    state->scan_errors++;
    if (!state->first_error)
        state->first_error = error;
}

static bool pg_path_seen(struct pg_scan_state *state, const char *path)
{
    u32 i;

    for (i = 0; i < state->matched_count; i++) {
        if (!strcmp(state->selected_paths[i], path))
            return true;
    }
    return false;
}

static void pg_record_name(struct pg_scan_state *state, const char *parent, const char *name, int namelen)
{
    char path[PG_PATH_LEN];
    u64 bit;
    int len;

    if (namelen <= 0) {
        pg_scan_error(state, -EINVAL);
        return;
    }
    /* This is a count of discovered directory entries, not unique devices.
     * Unselected names must not consume the selected-path capacity. */
    state->partition_count++;
    bit = pg_partition_bit(name, namelen) & state->protected_mask;
    if (state->protected_mask & KSU_PARTITION_GUARD_ALL_RAW)
        bit |= KSU_PARTITION_GUARD_ALL_RAW;
    if (!bit)
        return;
    if (namelen >= PG_NAME_LEN) {
        pg_scan_error(state, -ENAMETOOLONG);
        return;
    }
    len = snprintf(path, sizeof(path), "%s/%.*s", parent, namelen, name);
    if (len < 0 || len >= (int)sizeof(path)) {
        pg_scan_error(state, -ENAMETOOLONG);
        return;
    }
    /* Equal basenames can refer to different devices in different parents.
     * Only identical paths are redundant here; resolver merges held dev_t. */
    if (pg_path_seen(state, path))
        return;
    if (state->matched_count >= PG_MAX_PATHS) {
        pg_scan_error(state, -EOVERFLOW);
        return;
    }
    strscpy(state->selected_paths[state->matched_count], path, sizeof(state->selected_paths[0]));
    state->selected_masks[state->matched_count] = bit;
    state->matched_count++;
    state->matched_mask |= bit;
}

static void pg_enqueue_dir(struct pg_scan_state *state, const char *parent, u32 depth, const char *name, int namelen)
{
    char path[PG_SCAN_PATH_LEN];
    int len;
    u32 slot;

    if (depth > PG_MAX_DEPTH) {
        pg_scan_error(state, -EOVERFLOW);
        return;
    }
    if (state->pending_count >= PG_MAX_DIRS) {
        pg_scan_error(state, -EOVERFLOW);
        return;
    }

    len = snprintf(path, sizeof(path), "%s/%.*s", parent, namelen, name);
    if (len < 0 || len >= (int)sizeof(path)) {
        pg_scan_error(state, -ENAMETOOLONG);
        return;
    }

    slot = state->pending_count++;
    strscpy(state->pending[slot], path, sizeof(state->pending[slot]));
    state->pending_depth[slot] = depth;
}

static PG_FILLDIR_RETURN pg_actor(struct dir_context *ctx, const char *name, int namelen, loff_t off, u64 ino,
                                  unsigned int d_type)
{
    struct pg_dir_context *dir = container_of(ctx, struct pg_dir_context, ctx);

    if ((namelen == 1 && name[0] == '.') || (namelen == 2 && name[0] == '.' && name[1] == '.')) {
        return PG_FILLDIR_CONTINUE;
    }

    if (dir->names_dir) {
        if (d_type == DT_BLK || d_type == DT_LNK || d_type == DT_UNKNOWN) {
            pg_record_name(dir->state, dir->path, name, namelen);
        }
    } else if (d_type == DT_DIR || d_type == DT_UNKNOWN) {
        pg_enqueue_dir(dir->state, dir->path, dir->depth + 1, name, namelen);
    }

    return PG_FILLDIR_CONTINUE;
}

static bool pg_is_partition_alias_path(const char *path)
{
    size_t len = strlen(path);

    return (len >= 7 && !strcmp(path + len - 7, "by-name")) || (len >= 6 && !strcmp(path + len - 6, "mapper"));
}

static void pg_scan_dir(struct pg_scan_state *state, const char *path, u32 depth)
{
    struct pg_dir_context ctx = {
        .ctx.actor = pg_actor,
        .state = state,
        .path = path,
        .depth = depth,
        .names_dir = pg_is_partition_alias_path(path),
    };
    struct file *file;
    int ret;

    file = ksu_filp_open_nonotify(path, O_RDONLY | O_NOFOLLOW | O_NOATIME | O_DIRECTORY);
    if (IS_ERR(file)) {
        pg_scan_error(state, PTR_ERR(file));
        return;
    }

    ret = iterate_dir(file, &ctx.ctx);
    if (ret) {
        pg_scan_error(state, ret);
    }
    filp_close(file, NULL);
}

static int pg_collect_stats(u64 protected_mask, struct ksu_partition_guard_cmd *cmd,
                            char selected_paths[PG_MAX_PATHS][PG_PATH_LEN], u64 *selected_masks)
{
    struct pg_scan_state *state;
    u32 index;
    int ret;

    state = kvzalloc(sizeof(*state), GFP_KERNEL);
    if (!state) {
        return -ENOMEM;
    }
    state->protected_mask = protected_mask;
    strscpy(state->pending[0], "/dev/block", sizeof(state->pending[0]));
    state->pending_count = 1;

    /* Breadth-first traversal avoids nested iterate_dir calls. Keep
     * distinct candidate paths until resolution can merge device identities. */
    for (index = 0; index < state->pending_count; index++) {
        pg_scan_dir(state, state->pending[index], state->pending_depth[index]);
    }

    cmd->partition_count = state->partition_count;
    cmd->matched_count = state->matched_count;
    cmd->scan_errors = state->scan_errors;
    cmd->matched_mask = state->matched_mask;
    if (selected_paths) {
        memcpy(selected_paths, state->selected_paths, sizeof(state->selected_paths));
    }
    if (selected_masks) {
        memcpy(selected_masks, state->selected_masks, sizeof(state->selected_masks));
    }
    ret = selected_paths ? state->first_error : 0;
    kvfree(state);
    return ret;
}

static struct address_space *pg_bdev_mapping(struct block_device *bdev)
{
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 12, 0)
    return bdev->bd_mapping;
#else
    return bdev->bd_inode->i_mapping;
#endif
}

static int pg_hold_block_mappings(struct block_device *bdev)
{
    struct block_device *whole;
    int ret = ksu_partition_guard_mapping_hold(pg_bdev_mapping(bdev)->host);

    if (ret)
        return ret;
#if LINUX_VERSION_CODE >= KERNEL_VERSION(5, 11, 0)
    whole = bdev->bd_disk->part0;
#else
    whole = bdev->bd_contains;
#endif
    /* A pre-existing writable mapping of the whole disk can modify every
     * selected partition. It must participate in the same atomic gate. */
    if (whole && whole != bdev)
        ret = ksu_partition_guard_mapping_hold(pg_bdev_mapping(whole)->host);
    return ret;
}

/* Open block files keep the internal block inode and disk alive. Device-node
 * inodes belong to devtmpfs: I_BDEV(node_inode) is never valid. */
static int pg_resolve_locked(void)
{
    u32 i;

    pg_missing_count = 0;
    pg_ro_failures = 0;
    for (i = 0; i < pg_path_count; i++) {
        struct file *file;
        struct inode *inode;
        struct block_device *bdev;
        dev_t dev;
        u32 slot;
        int ret;

        file = filp_open(pg_paths[i], O_RDONLY | O_LARGEFILE, 0);
        if (IS_ERR(file)) {
            pg_missing_count++;
            return PTR_ERR(file);
        }
        inode = file_inode(file);
        if (!S_ISBLK(inode->i_mode)) {
            filp_close(file, NULL);
            return -ENOTBLK;
        }
        dev = inode->i_rdev;
        for (slot = 0; slot < pg_resolved_count; slot++) {
            if (pg_devices[slot] == dev)
                break;
        }
        if (slot < pg_resolved_count) {
            pg_resolved_masks[slot] |= pg_path_masks[i];
            filp_close(file, NULL);
            continue;
        }
        bdev = I_BDEV(file->f_mapping->host);
        ret = pg_hold_block_mappings(bdev);
        if (ret) {
            filp_close(file, NULL);
            return ret;
        }
        pg_block_files[slot] = file;
        pg_devices[slot] = dev;
        pg_parent_devices[slot] = bdev->bd_disk ? disk_devt(bdev->bd_disk) : dev;
        pg_original_ro[slot] = pg_device_ro(bdev);
        pg_resolved_masks[slot] = pg_path_masks[i];
        smp_store_release(&pg_resolved_count, slot + 1);
    }
    return pg_resolved_count ? 0 : -ENOENT;
}

static int pg_update_ro_locked(bool readonly)
{
    u32 i;

    pg_ro_failures = 0;
    for (i = 0; i < pg_resolved_count; i++) {
        struct block_device *bdev = I_BDEV(pg_block_files[i]->f_mapping->host);
        bool target = readonly || pg_original_ro[i];

        if (readonly) {
            if (!(pg_resolved_masks[i] & ~(PG_MUTABLE_MASK | KSU_PARTITION_GUARD_ALL_RAW)))
                continue;
            /* Record before the operation so a partial failure is restored. */
            pg_ro_changed[i] = true;
        } else if (!pg_ro_changed[i]) {
            continue;
        }
        pg_set_device_ro(bdev, target);
        if (pg_device_ro(bdev) != target)
            pg_ro_failures++;
        if (!readonly && pg_device_ro(bdev) == target)
            pg_ro_changed[i] = false;
    }
    return pg_ro_failures ? -EIO : 0;
}

static void pg_release_devices_locked(void)
{
    while (pg_resolved_count) {
        u32 slot = --pg_resolved_count;

        filp_close(pg_block_files[slot], NULL);
        pg_block_files[slot] = NULL;
        pg_ro_changed[slot] = false;
        pg_devices[slot] = 0;
        pg_parent_devices[slot] = 0;
    }
}

static bool pg_protected(dev_t dev)
{
    u32 i;
    u32 count = smp_load_acquire(&pg_resolved_count);

    for (i = 0; i < count; i++) {
        if (READ_ONCE(pg_devices[i]) == dev || READ_ONCE(pg_parent_devices[i]) == dev)
            return true;
    }
    return false;
}

/* Compare device numbers only. Permission hooks receive a devtmpfs inode,
 * not the internal block inode required by I_BDEV(). */
static bool pg_block_write_denied(dev_t dev)
{
    bool denied;

    rcu_read_lock();
    denied = (smp_load_acquire(&pg_enabled) || READ_ONCE(pg_activating)) && pg_protected(dev);
    rcu_read_unlock();
    return denied;
}

static int pg_deny(dev_t dev, const char *operation)
{
    char object[48];

    scnprintf(object, sizeof(object), "block/%u:%u", MAJOR(dev), MINOR(dev));
    ksu_sulog_emit_kernel_event(-EPERM, object, operation, GFP_ATOMIC);
    pr_warn_ratelimited("partition_guard: denied %s on %s by %s:%d\n", operation, object, current->comm,
                        task_pid_nr(current));
    return -EPERM;
}

typedef int (*pg_inode_permission_t)(struct inode *inode, int mask);
typedef int (*pg_file_permission_t)(struct file *file, int mask);
typedef int (*pg_mmap_file_t)(struct file *file, unsigned long reqprot, unsigned long prot, unsigned long flags);
typedef int (*pg_file_mprotect_t)(struct vm_area_struct *vma, unsigned long reqprot, unsigned long prot);
typedef int (*pg_file_ioctl_t)(struct file *file, unsigned int cmd, unsigned long arg);

static struct ksu_lsm_hook pg_inode_hook;
static struct ksu_lsm_hook pg_file_hook;
static struct ksu_lsm_hook pg_mmap_hook;
static struct ksu_lsm_hook pg_mprotect_hook;
static struct ksu_lsm_hook pg_ioctl_hook;
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 8, 0)
static struct ksu_lsm_hook pg_compat_ioctl_hook;
#endif

static int pg_inode_permission_entry(struct inode *inode, int mask)
{
    pg_inode_permission_t original = (pg_inode_permission_t)pg_inode_hook.original;

    if (ksu_partition_guard_files_denied(inode, mask)) {
        return pg_deny(inode->i_sb->s_dev, "filesystem:write");
    }
    if (S_ISBLK(inode->i_mode) && (mask & MAY_WRITE) && pg_block_write_denied(inode->i_rdev)) {
        return pg_deny(inode->i_rdev, "inode_permission:write");
    }
    return original ? original(inode, mask) : 0;
}

static int pg_file_permission_entry(struct file *file, int mask)
{
    pg_file_permission_t original = (pg_file_permission_t)pg_file_hook.original;
    struct inode *inode = file_inode(file);

    /* Unlike inode_permission, file_permission also covers descriptors opened
     * before the guard was enabled. */
    if (ksu_partition_guard_files_denied(inode, mask)) {
        return pg_deny(inode->i_sb->s_dev, "filesystem:write");
    }
    if (S_ISBLK(inode->i_mode) && (mask & MAY_WRITE) && pg_block_write_denied(inode->i_rdev)) {
        return pg_deny(inode->i_rdev, "file_permission:write");
    }
    return original ? original(file, mask) : 0;
}

static bool pg_shared_write_mapping_denied(struct file *file, unsigned long prot, bool shared)
{
    struct inode *inode;

    if (!file || !shared || !(prot & PROT_WRITE)) {
        return false;
    }
    inode = file_inode(file);
    if (inode && ksu_partition_guard_files_mapping_denied(inode)) {
        return true;
    }
    if (!inode || !S_ISBLK(inode->i_mode)) {
        return false;
    }
    if (READ_ONCE(pg_activating)) {
        return true;
    }
    smp_rmb();
    return pg_block_write_denied(inode->i_rdev);
}

static int pg_mmap_file_entry(struct file *file, unsigned long reqprot, unsigned long prot, unsigned long flags)
{
    pg_mmap_file_t original = (pg_mmap_file_t)pg_mmap_hook.original;
    int ret = original ? original(file, reqprot, prot, flags) : 0;

    if (ret) {
        return ret;
    }
    if (pg_shared_write_mapping_denied(file, prot, flags & MAP_SHARED)) {
        return pg_deny(file_inode(file)->i_rdev, "mmap_file:shared_write");
    }
    return 0;
}

static int pg_file_mprotect_entry(struct vm_area_struct *vma, unsigned long reqprot, unsigned long prot)
{
    pg_file_mprotect_t original = (pg_file_mprotect_t)pg_mprotect_hook.original;
    int ret = original ? original(vma, reqprot, prot) : 0;

    if (ret) {
        return ret;
    }
    if (pg_shared_write_mapping_denied(vma->vm_file, prot, vma->vm_flags & VM_SHARED)) {
        return pg_deny(file_inode(vma->vm_file)->i_rdev, "file_mprotect:shared_write");
    }
    return 0;
}

static int pg_check_ioctl(struct file *file, unsigned int cmd)
{
    struct inode *inode = file_inode(file);
    bool dangerous = true;

    /* Unknown block ioctls include vendor/SCSI pass-through writes. Only
     * standard read-only geometry/status requests are allowed while frozen. */
    switch (cmd) {
#ifdef BLKROGET
    case BLKROGET:
#endif
#ifdef BLKGETSIZE
    case BLKGETSIZE:
#endif
#ifdef BLKGETSIZE64
    case BLKGETSIZE64:
#endif
#ifdef BLKSSZGET
    case BLKSSZGET:
#endif
#ifdef BLKPBSZGET
    case BLKPBSZGET:
#endif
#ifdef BLKIOMIN
    case BLKIOMIN:
#endif
#ifdef BLKIOOPT
    case BLKIOOPT:
#endif
#ifdef BLKALIGNOFF
    case BLKALIGNOFF:
#endif
#ifdef BLKSECTGET
    case BLKSECTGET:
#endif
#ifdef BLKRAGET
    case BLKRAGET:
#endif
        dangerous = false;
        break;
    default:
        break;
    }
    if (ksu_partition_guard_files_ioctl_denied(inode)) {
        return pg_deny(inode->i_sb->s_dev, "filesystem:ioctl");
    }
    if (dangerous && S_ISBLK(inode->i_mode) && pg_block_write_denied(inode->i_rdev)) {
        return pg_deny(inode->i_rdev, "file_ioctl:write");
    }
    return 0;
}

static int pg_file_ioctl_entry(struct file *file, unsigned int cmd, unsigned long arg)
{
    pg_file_ioctl_t original = (pg_file_ioctl_t)pg_ioctl_hook.original;
    int ret = pg_check_ioctl(file, cmd);

    return ret ? ret : (original ? original(file, cmd, arg) : 0);
}

#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 8, 0)
static int pg_file_ioctl_compat_entry(struct file *file, unsigned int cmd, unsigned long arg)
{
    pg_file_ioctl_t original = (pg_file_ioctl_t)pg_compat_ioctl_hook.original;
    int ret = pg_check_ioctl(file, cmd);

    return ret ? ret : (original ? original(file, cmd, arg) : 0);
}
#endif

static int pg_install_hooks_locked(void)
{
    int ret;

    if (pg_hooks_installed) {
        return 0;
    }

    pg_inode_hook = (struct ksu_lsm_hook)KSU_LSM_HOOK_INIT(inode_permission, "selinux_inode_permission",
                                                           pg_inode_permission_entry, 0);
    pg_file_hook =
        (struct ksu_lsm_hook)KSU_LSM_HOOK_INIT(file_permission, "selinux_file_permission", pg_file_permission_entry, 0);
    pg_mmap_hook = (struct ksu_lsm_hook)KSU_LSM_HOOK_INIT(mmap_file, "selinux_mmap_file", pg_mmap_file_entry, 0);
    pg_mprotect_hook =
        (struct ksu_lsm_hook)KSU_LSM_HOOK_INIT(file_mprotect, "selinux_file_mprotect", pg_file_mprotect_entry, 0);
    pg_ioctl_hook = (struct ksu_lsm_hook)KSU_LSM_HOOK_INIT(file_ioctl, "selinux_file_ioctl", pg_file_ioctl_entry, 0);
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 8, 0)
    pg_compat_ioctl_hook = (struct ksu_lsm_hook)KSU_LSM_HOOK_INIT(file_ioctl_compat, "selinux_file_ioctl_compat",
                                                                  pg_file_ioctl_compat_entry, 0);
#endif

    ret = ksu_lsm_hook(&pg_inode_hook);
    if (ret) {
        goto fail;
    }
    ret = ksu_lsm_hook(&pg_file_hook);
    if (ret) {
        goto fail_inode;
    }
    ret = ksu_lsm_hook(&pg_mmap_hook);
    if (ret) {
        goto fail_file;
    }
    ret = ksu_lsm_hook(&pg_mprotect_hook);
    if (ret) {
        goto fail_mmap;
    }
    ret = ksu_lsm_hook(&pg_ioctl_hook);
    if (ret) {
        goto fail_mprotect;
    }

#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 8, 0)
    ret = ksu_lsm_hook(&pg_compat_ioctl_hook);
    if (ret) {
        ksu_lsm_unhook(&pg_ioctl_hook);
        goto fail_mprotect;
    }
#endif
    pg_hooks_installed = true;
    return 0;

fail_mprotect:
    ksu_lsm_unhook(&pg_mprotect_hook);
fail_mmap:
    ksu_lsm_unhook(&pg_mmap_hook);
fail_file:
    ksu_lsm_unhook(&pg_file_hook);
fail_inode:
    ksu_lsm_unhook(&pg_inode_hook);
fail:
    pr_err("partition_guard: unable to install LSM protection: %d\n", ret);
    return ret;
}

static void pg_uninstall_hooks_locked(void)
{
    if (!pg_hooks_installed)
        return;
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 8, 0)
    ksu_lsm_unhook(&pg_compat_ioctl_hook);
#endif
    ksu_lsm_unhook(&pg_ioctl_hook);
    ksu_lsm_unhook(&pg_mprotect_hook);
    ksu_lsm_unhook(&pg_mmap_hook);
    ksu_lsm_unhook(&pg_file_hook);
    ksu_lsm_unhook(&pg_inode_hook);
    pg_hooks_installed = false;
}

static int pg_disable_locked(bool clear_ro)
{
    int ret = 0;

    smp_store_release(&pg_enabled, false);
    WRITE_ONCE(pg_activating, false);
    synchronize_rcu();
    ksu_partition_guard_files_disable();
    if (clear_ro)
        ret = pg_update_ro_locked(false);
    /* Retain references on a failed restore so another disable can retry the
     * original objects. Do not silently report successful restoration. */
    if (!ret)
        pg_release_devices_locked();
    pg_uninstall_hooks_locked();
    pg_path_count = 0;
    pg_missing_count = 0;
    return ret;
}

static int pg_enable_locked(u64 protected_mask)
{
    struct ksu_partition_guard_cmd scan = {};
    char (*paths)[PG_PATH_LEN];
    u64 *masks = NULL;
    int ret;

    if (pg_enabled) {
        return protected_mask == pg_protected_mask ? 0 : -EBUSY;
    }
    if (!protected_mask) {
        return -EINVAL;
    }
    if (pg_resolved_count) {
        ret = pg_disable_locked(true);
        if (ret)
            return ret;
    }
    if (!ksu_partition_guard_key_available()) {
        return -EOPNOTSUPP;
    }
    ret = pg_install_hooks_locked();
    if (ret) {
        return ret;
    }
    /* Atomic mapping-deny references serialize with mmap_region. A writable
     * mapping in flight either wins first (EBUSY), or loses to our reference. */
    WRITE_ONCE(pg_activating, true);
    smp_wmb();

    paths = kvcalloc(PG_MAX_PATHS, PG_PATH_LEN, GFP_KERNEL);
    masks = kvcalloc(PG_MAX_PATHS, sizeof(*masks), GFP_KERNEL);
    if (!paths || !masks) {
        ret = -ENOMEM;
        goto out;
    }
    ret = pg_collect_stats(protected_mask, &scan, paths, masks);
    if (ret) {
        goto out;
    }
    if (scan.scan_errors) {
        ret = -EOVERFLOW;
        goto out;
    }
    if (!scan.matched_count) {
        ret = -ENOENT;
        goto out;
    }

    memcpy(pg_paths, paths, sizeof(pg_paths));
    memcpy(pg_path_masks, masks, sizeof(pg_path_masks));
    pg_path_count = scan.matched_count;
    ret = pg_resolve_locked();
    /* Missing partition classes were excluded during discovery. Every alias
     * actually selected must now resolve, or activation fails closed. */
    if (ret) {
        goto out;
    }

    ret = ksu_partition_guard_files_prepare(pg_devices, pg_resolved_count, protected_mask);
    if (ret) {
        goto out;
    }

    ret = pg_update_ro_locked(true);
    if (ret || pg_ro_failures) {
        /* Best-effort rollback before reporting failure. Never expose a
         * partially protected set as an enabled guard. */
        pg_update_ro_locked(false);
        ret = ret ? ret : -EIO;
        goto out;
    }

    pg_protected_mask = protected_mask;
    smp_wmb();
    WRITE_ONCE(pg_enabled, true);
    smp_wmb();
    pr_info("partition_guard: protecting %u aliases (mask=0x%llx)\n", pg_resolved_count,
            (unsigned long long)protected_mask);
    goto out;

out:
    WRITE_ONCE(pg_activating, false);
    smp_wmb();
    if (ret)
        pg_disable_locked(true);
    kvfree(masks);
    kvfree(paths);
    return ret;
}

static int pg_set_enabled(bool enabled, u64 protected_mask)
{
    int ret = 0;

    /* Reuse the physical safe-mode trigger. Once detected, this boot cannot be
     * re-armed through a userspace ioctl. */
    if (enabled && ksu_is_safe_mode()) {
        mutex_lock(&pg_lock);
        pg_bypassed = true;
        pg_protected_mask = protected_mask;
        ret = pg_disable_locked(true);
        mutex_unlock(&pg_lock);
        pr_warn("partition_guard: physical safe-mode bypass latched for this boot\n");
        return ret;
    }

    mutex_lock(&pg_lock);
    if (enabled && pg_bypassed) {
        ret = -EPERM;
    } else if (enabled) {
        ret = pg_enable_locked(protected_mask);
    } else {
        ret = pg_disable_locked(true);
        pg_protected_mask = protected_mask;
    }
    mutex_unlock(&pg_lock);
    return ret;
}

static int pg_feature_get(u64 *value)
{
    *value = READ_ONCE(pg_enabled);
    return 0;
}

static int pg_feature_set(u64 value)
{
    int ret = 0;

    if (value > 1) {
        return -EINVAL;
    }
    if (!is_manager() && (!value || READ_ONCE(ksu_boot_completed))) {
        return -EPERM;
    }
    if (value && ksu_is_safe_mode()) {
        return pg_set_enabled(true, READ_ONCE(pg_protected_mask));
    }

    mutex_lock(&pg_lock);
    if (value && pg_bypassed) {
        ret = -EPERM;
    } else if (value) {
        ret = pg_enable_locked(pg_protected_mask);
    } else {
        /* The boolean feature ABI never changes the selected partition set. */
        ret = pg_disable_locked(true);
    }
    mutex_unlock(&pg_lock);
    return ret;
}

static const struct ksu_feature_handler pg_feature = {
    .feature_id = KSU_FEATURE_PARTITION_GUARD,
    .name = "partition_guard",
    .get_handler = pg_feature_get,
    .set_handler = pg_feature_set,
};

static bool pg_reserved_ok(const struct ksu_partition_guard_cmd *cmd)
{
    return cmd->reserved[0] == 0 && cmd->reserved[1] == 0;
}

int ksu_partition_guard_get(void __user *arg)
{
    struct ksu_partition_guard_cmd cmd;
    const struct cred *saved_cred;
    int ret;

    if (copy_from_user(&cmd, arg, sizeof(cmd))) {
        return -EFAULT;
    }
    if (cmd.version != KSU_PARTITION_GUARD_VERSION || !pg_reserved_ok(&cmd)) {
        return -EINVAL;
    }

    mutex_lock(&pg_lock);
    cmd.enabled = pg_enabled;
    cmd.protected_mask = pg_protected_mask;
    cmd.protected_count = hweight64(cmd.protected_mask);
    cmd.resolved_count = pg_resolved_count;
    cmd.missing_count = pg_missing_count;
    cmd.ro_failures = pg_ro_failures;
    cmd.bypassed = pg_bypassed;
    saved_cred = override_creds(ksu_cred);
    ret = pg_collect_stats(cmd.protected_mask, &cmd, NULL, NULL);
    revert_creds(saved_cred);
    mutex_unlock(&pg_lock);

    if (ret) {
        return ret;
    }
    return copy_to_user(arg, &cmd, sizeof(cmd)) ? -EFAULT : 0;
}

int ksu_partition_guard_set(void __user *arg)
{
    struct ksu_partition_guard_cmd cmd;
    const struct cred *saved_cred;
    int ret;

    if (copy_from_user(&cmd, arg, sizeof(cmd))) {
        return -EFAULT;
    }
    if (cmd.version != KSU_PARTITION_GUARD_VERSION || cmd.enabled > 1 || !cmd.protected_mask ||
        (cmd.protected_mask & ~KSU_PARTITION_GUARD_KNOWN_MASK) || !pg_reserved_ok(&cmd)) {
        return -EINVAL;
    }
    if (!is_manager() && (!cmd.enabled || READ_ONCE(ksu_boot_completed))) {
        return -EPERM;
    }
    saved_cred = override_creds(ksu_cred);
    ret = pg_set_enabled(cmd.enabled != 0, cmd.protected_mask);
    revert_creds(saved_cred);
    ksu_sulog_emit_kernel_event(ret, "partition_guard", cmd.enabled ? "enable" : "disable", GFP_KERNEL);
    return ret;
}

bool ksu_partition_guard_enabled(void)
{
    return smp_load_acquire(&pg_enabled);
}

bool ksu_partition_guard_active(void)
{
    return smp_load_acquire(&pg_enabled) || READ_ONCE(pg_activating);
}

void ksu_partition_guard_physical_bypass(void)
{
    int ret;

    mutex_lock(&pg_lock);
    pg_bypassed = true;
    ret = pg_disable_locked(true);
    mutex_unlock(&pg_lock);
    ksu_sulog_emit_kernel_event(ret, "partition_guard", "boot-volume-down-bypass", GFP_KERNEL);
    pr_warn("partition_guard: volume-down held for two seconds; bypassed for this boot\n");
}

void __init ksu_partition_guard_init(void)
{
    int ret = ksu_partition_guard_key_init();

    if (ret) {
        pr_err("partition_guard: physical bypass unavailable: %d\n", ret);
    }
    if (ksu_register_feature_handler(&pg_feature)) {
        pr_err("partition_guard: failed to register feature handler\n");
    }
}

void __exit ksu_partition_guard_exit(void)
{
    ksu_partition_guard_key_exit();
    mutex_lock(&pg_lock);
    if (pg_disable_locked(true))
        pr_err("partition_guard: failed to restore original block RO flags at exit\n");
    pg_release_devices_locked();
    mutex_unlock(&pg_lock);
    ksu_partition_guard_files_exit();
    ksu_unregister_feature_handler(KSU_FEATURE_PARTITION_GUARD);
}
