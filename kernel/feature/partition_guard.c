#include <linux/bitops.h>
#include <linux/blkdev.h>
#include <linux/atomic.h>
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
#include <linux/cred.h>
#include <linux/version.h>

#include "feature/partition_guard.h"
#include "hook/lsm_hook.h"
#include "infra/symbol_resolver.h"
#include "klog.h" // IWYU pragma: keep
#include "ksu.h"
#include "manager/manager_identity.h"
#include "policy/feature.h"
#include "runtime/ksud_boot.h"
#include "sulog/event.h"
#include "uapi/supercall.h"
#include "util.h"

#define PG_MAX_DEPTH 4
#define PG_MAX_DIRS 128
/* 222 distinct by-name aliases were observed on a real device; the old 192
 * limit silently truncated the set and still armed the guard (fail-open). */
#define PG_MAX_NAMES 768
/* Linux allows NAME_MAX=255; mapper names of 32/35 bytes were rejected by the
 * old 32-byte limit. Only the basename is stored, never the full path. */
#define PG_NAME_LEN 64
#define PG_SCAN_PATH_LEN 256
#define PG_MAX_PATHS 512
#define PG_PATH_LEN 128
#define PG_MAX_FS 8

#define PG_MUTABLE_MASK                                                                                                \
    (KSU_PARTITION_GUARD_SYSTEM | KSU_PARTITION_GUARD_VENDOR | KSU_PARTITION_GUARD_DATA | KSU_PARTITION_GUARD_DEV |   \
     KSU_PARTITION_GUARD_BASEBAND)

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
    /* Baseband/boot-chain preset (BBG-style). Never forced read-only: the modem
     * writes fsg/fsc/modemst itself through the block layer. */
    { "modem", KSU_PARTITION_GUARD_BASEBAND },
    { "modemst1", KSU_PARTITION_GUARD_BASEBAND },
    { "modemst2", KSU_PARTITION_GUARD_BASEBAND },
    { "fsg", KSU_PARTITION_GUARD_BASEBAND },
    { "fsc", KSU_PARTITION_GUARD_BASEBAND },
    { "mdm1m9kefs1", KSU_PARTITION_GUARD_BASEBAND },
    { "mdm1m9kefs2", KSU_PARTITION_GUARD_BASEBAND },
    { "mdm1m9kefs3", KSU_PARTITION_GUARD_BASEBAND },
    { "mdm1m9kefsc", KSU_PARTITION_GUARD_BASEBAND },
    { "apdp", KSU_PARTITION_GUARD_BASEBAND },
    { "devcfg", KSU_PARTITION_GUARD_BASEBAND },
    { "devinfo", KSU_PARTITION_GUARD_BASEBAND },
    { "persist", KSU_PARTITION_GUARD_BASEBAND },
    { "misc", KSU_PARTITION_GUARD_BASEBAND },
};

/* Active device numbers are resolved from by-name paths on every activation. */
static DEFINE_MUTEX(pg_lock);
static char pg_paths[PG_MAX_PATHS][PG_PATH_LEN];
static u64 pg_path_masks[PG_MAX_PATHS];
static dev_t pg_devices[PG_MAX_PATHS];
static bool pg_original_ro[PG_MAX_PATHS];
/* Parent disks that host at least one protected partition: writing the whole
 * disk at an offset bypasses the per-partition node, so those disks stay
 * raw-write-denied without freezing unrelated disks (USB, loop, sdb...). */
static dev_t pg_disk_devts[PG_MAX_PATHS];
static u32 pg_disk_count;
/* Superblock dev numbers of the mounted protected filesystems (FILES bit). */
static dev_t pg_fs_devts[PG_MAX_FS];
static u32 pg_fs_dev_count;
/* Mask that is actually enforced; pg_protected_mask is the user's intent. */
static u64 pg_armed_mask;
/* Scan result cached at arm time: GET must never walk /dev/block again. */
static struct ksu_partition_guard_cmd pg_cached_scan;
static bool pg_cached_scan_valid;
static u32 pg_path_count;
static u32 pg_resolved_count;
static u32 pg_missing_count;
static u32 pg_ro_failures;
static u64 pg_protected_mask = KSU_PARTITION_GUARD_DEFAULT_MASK;
static bool pg_enabled;
static bool pg_activating;
static bool pg_bypassed;
/* Strict mode lives with the armed state; GET reports it back in reserved[0]. */
static bool pg_strict;
static bool pg_hooks_installed;

bool ksu_partition_guard_enabled(void)
{
    return READ_ONCE(pg_enabled);
}

/* Open block files keep the internal block inode and disk alive for the whole
 * armed window. Device-node inodes belong to devtmpfs: I_BDEV(node_inode) is
 * never valid, so every bdev below is derived from file->f_mapping->host. */
static struct file *pg_block_files[PG_MAX_PATHS];
static bool pg_ro_changed[PG_MAX_PATHS];
/* True only for devices where deny_write_access() succeeded, so the release
 * path never calls allow_write_access() without a matching deny. */
static bool pg_denied_writes[PG_MAX_PATHS];
/* Mapping gate state: the address_space of each held device and of its parent
 * whole disk where we latched i_mmap_writable to -1. */
static bool pg_denied_mappings[PG_MAX_PATHS];
static bool pg_denied_whole[PG_MAX_PATHS];

#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 1, 0)
#define PG_FILLDIR_RETURN bool
#define PG_FILLDIR_CONTINUE true
#else
#define PG_FILLDIR_RETURN int
#define PG_FILLDIR_CONTINUE 0
#endif

struct pg_scan_result {
    u32 partition_count;
    u32 matched_count;
    u32 scan_errors;
    u64 matched_mask;
    bool overflow;
    int first_errno;
};

/* All bulk storage is heap-allocated per buffer instead of one ~31 KB struct:
 * a single order-3/4 allocation is the first thing to fail on a fragmented
 * post-boot slab, and a failed discovery means the guard cannot arm at all. */
struct pg_scan_state {
    char (*pending)[PG_SCAN_PATH_LEN];
    u8 *pending_depth;
    u32 pending_count;
    char (*names)[PG_NAME_LEN];
    const char **name_parent;
    u32 name_count;
    char (*selected_paths)[PG_PATH_LEN];
    u64 *selected_masks;
    u32 partition_count;
    u32 matched_count;
    u32 scan_errors;
    bool overflow;
    int first_errno;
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

/* Deduplicate only within the same directory. Two different directories (or the
 * root /dev/block listing) may legitimately expose the same basename for two
 * distinct block devices; the resolver merges by dev_t afterwards. */
static bool pg_name_seen(struct pg_scan_state *state, const char *parent, const char *name, int namelen)
{
    u32 i;
    size_t name_len = namelen;

    for (i = 0; i < state->name_count; i++) {
        if (state->name_parent[i] == parent && strlen(state->names[i]) == name_len &&
            !memcmp(state->names[i], name, name_len)) {
            return true;
        }
    }
    return false;
}

static void pg_record_name(struct pg_scan_state *state, const char *parent, const char *name, int namelen)
{
    char path[PG_PATH_LEN];
    size_t name_len;
    u64 bit;
    int len;

    if (namelen <= 0 || namelen >= PG_NAME_LEN) {
        /* A legal namelen can be up to 255; anything past our storage is a
         * real capacity miss, not a reason to keep arming a partial set. */
        state->overflow = true;
        state->scan_errors++;
        return;
    }
    if (pg_name_seen(state, parent, name, namelen)) {
        return;
    }
    if (state->name_count >= PG_MAX_NAMES) {
        state->overflow = true;
        state->scan_errors++;
        return;
    }

    name_len = namelen;
    memcpy(state->names[state->name_count], name, name_len);
    state->names[state->name_count][name_len] = '\0';
    state->name_parent[state->name_count] = parent;
    state->name_count++;
    state->partition_count++;

    bit = pg_partition_bit(name, namelen) & state->protected_mask;
    if (!bit) {
        return;
    }
    if (state->matched_count >= PG_MAX_PATHS) {
        state->overflow = true;
        state->scan_errors++;
        return;
    }

    len = snprintf(path, sizeof(path), "%s/%.*s", parent, namelen, name);
    if (len < 0 || len >= (int)sizeof(path)) {
        state->overflow = true;
        state->scan_errors++;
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
        return;
    }
    if (state->pending_count >= PG_MAX_DIRS) {
        state->overflow = true;
        state->scan_errors++;
        return;
    }

    len = snprintf(path, sizeof(path), "%s/%.*s", parent, namelen, name);
    if (len < 0 || len >= (int)sizeof(path)) {
        state->scan_errors++;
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
        if (d_type != DT_DIR) {
            pg_record_name(dir->state, dir->path, name, namelen);
        }
    } else if (d_type == DT_BLK && dir->depth == 0) {
        /* Partitions exposed directly as /dev/block/sdX with no alias dir. */
        pg_record_name(dir->state, dir->path, name, namelen);
    } else if ((d_type == DT_DIR || d_type == DT_UNKNOWN) && dir->depth < PG_MAX_DEPTH) {
        pg_enqueue_dir(dir->state, dir->path, dir->depth + 1, name, namelen);
    }

    return PG_FILLDIR_CONTINUE;
}

static bool pg_is_partition_alias_path(const char *path)
{
    static const char *const alias_suffixes[] = { "by-name", "by-partlabel", "by-uuid", "mapper" };
    size_t len = strlen(path);
    u32 i;

    for (i = 0; i < ARRAY_SIZE(alias_suffixes); i++) {
        size_t suffix_len = strlen(alias_suffixes[i]);

        if (len >= suffix_len && !strcmp(path + len - suffix_len, alias_suffixes[i])) {
            return true;
        }
    }
    return false;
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
    if (IS_ERR(file) && (PTR_ERR(file) == -EPERM || PTR_ERR(file) == -EACCES)) {
        /* O_NOATIME needs ownership or CAP_FOWNER; a restricted domain can
         * still read the directory, so retry without it instead of failing the
         * whole scan on one node. */
        file = ksu_filp_open_nonotify(path, O_RDONLY | O_NOFOLLOW | O_DIRECTORY);
    }
    if (IS_ERR(file) && PTR_ERR(file) == -ELOOP) {
        /* `/dev/block/by-name` and the platform by-name dirs are frequently
         * symlinks. O_NOFOLLOW is meant to stop following a crafted entry, not
         * to hide the whole alias directory, so retry with following enabled. */
        file = ksu_filp_open_nonotify(path, O_RDONLY | O_NOATIME | O_DIRECTORY);
        if (IS_ERR(file) && (PTR_ERR(file) == -EPERM || PTR_ERR(file) == -EACCES)) {
            file = ksu_filp_open_nonotify(path, O_RDONLY | O_DIRECTORY);
        }
    }
    if (IS_ERR(file)) {
        state->scan_errors++;
        if (!state->first_errno) {
            state->first_errno = (int)PTR_ERR(file);
        }
        return;
    }

    ret = iterate_dir(file, &ctx.ctx);
    if (ret) {
        state->scan_errors++;
        if (!state->first_errno) {
            state->first_errno = ret;
        }
    }
    filp_close(file, NULL);
}

static void pg_scan_state_free(struct pg_scan_state *state)
{
    if (!state) {
        return;
    }
    kvfree(state->pending);
    kvfree(state->pending_depth);
    kvfree(state->names);
    kvfree(state->name_parent);
    kvfree(state->selected_paths);
    kvfree(state->selected_masks);
    kfree(state);
}

static int pg_scan_state_alloc(struct pg_scan_state **out)
{
    struct pg_scan_state *state;

    state = kzalloc(sizeof(*state), GFP_KERNEL);
    if (!state) {
        return -ENOMEM;
    }
    /* kvmalloc: these are multi-page arrays that must not depend on a single
     * high-order buddy block being free at post-fs-data time. */
    state->pending = kvmalloc_array(PG_MAX_DIRS, PG_SCAN_PATH_LEN, GFP_KERNEL);
    state->pending_depth = kvmalloc_array(PG_MAX_DIRS, sizeof(u8), GFP_KERNEL);
    state->names = kvmalloc_array(PG_MAX_NAMES, PG_NAME_LEN, GFP_KERNEL);
    state->name_parent = kvmalloc_array(PG_MAX_NAMES, sizeof(*state->name_parent), GFP_KERNEL);
    state->selected_paths = kvmalloc_array(PG_MAX_PATHS, PG_PATH_LEN, GFP_KERNEL);
    state->selected_masks = kvmalloc_array(PG_MAX_PATHS, sizeof(u64), GFP_KERNEL);
    if (!state->pending || !state->pending_depth || !state->names || !state->name_parent ||
        !state->selected_paths || !state->selected_masks) {
        pg_scan_state_free(state);
        return -ENOMEM;
    }
    *out = state;
    return 0;
}

static int pg_collect_stats(u64 protected_mask, struct pg_scan_result *out,
                            char selected_paths[PG_MAX_PATHS][PG_PATH_LEN], u64 *selected_masks)
{
    struct pg_scan_state *state;
    u32 index;
    int ret;

    ret = pg_scan_state_alloc(&state);
    if (ret) {
        return ret;
    }
    state->protected_mask = protected_mask;
    strscpy(state->pending[0], "/dev/block", PG_SCAN_PATH_LEN);
    /* kvmalloc_array does not zero; the root entry bypasses pg_enqueue_dir(). */
    state->pending_depth[0] = 0;
    state->pending_count = 1;

    /* Breadth-first traversal avoids nested iterate_dir calls. Generic,
     * platform by-name and mapper directories can expose the same alias;
     * keep the first path and count that name only once. */
    for (index = 0; index < state->pending_count; index++) {
        pg_scan_dir(state, state->pending[index], state->pending_depth[index]);
    }

    out->partition_count = state->partition_count;
    out->matched_count = state->matched_count;
    out->scan_errors = state->scan_errors;
    out->matched_mask = state->matched_mask;
    out->overflow = state->overflow;
    out->first_errno = state->first_errno;
    if (selected_paths) {
        memcpy(selected_paths, state->selected_paths, (size_t)PG_MAX_PATHS * PG_PATH_LEN);
    }
    if (selected_masks) {
        memcpy(selected_masks, state->selected_masks, (size_t)PG_MAX_PATHS * sizeof(u64));
    }
    if (state->overflow || state->scan_errors) {
        pr_warn("partition_guard: scan partitions=%u matched=%u errors=%u overflow=%u first_errno=%d\n",
                state->partition_count, state->matched_count, state->scan_errors,
                state->overflow ? 1u : 0u, state->first_errno);
    }
    pg_scan_state_free(state);
    return 0;
}

static struct address_space *pg_bdev_mapping(struct block_device *bdev)
{
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 12, 0)
    return bdev->bd_mapping;
#else
    return bdev->bd_inode->i_mapping;
#endif
}

/* Use the same per-device software flag as BLKROSET, never set_disk_ro:
 * changing a whole disk's flag would also affect unselected live partitions. */
static bool pg_device_ro(struct block_device *bdev)
{
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 12, 0)
    return bdev_test_flag(bdev, BD_READ_ONLY);
#elif LINUX_VERSION_CODE >= KERNEL_VERSION(5, 11, 0)
    return READ_ONCE(bdev->bd_read_only);
#else
    return bdev->bd_part ? READ_ONCE(bdev->bd_part->policy) : false;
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
    /* 5.10 keeps the policy on hd_struct; a whole-disk bdev has no bd_part and
     * is never part of the RO pass anyway. */
    if (bdev->bd_part)
        WRITE_ONCE(bdev->bd_part->policy, !!readonly);
#endif
}

/* mapping_map_writable() uses atomic_inc_unless_negative(i_mmap_writable), so a
 * negative value denies every new shared writable mapping for this address_space.
 * cmpxchg from exactly 0 both proves there is no existing writer and latches the
 * deny atomically; the kernel's mapping_deny_writable() does the same thing but
 * is not available as an exported helper on every KMI we support. */
static bool pg_mapping_deny(struct address_space *mapping)
{
    return atomic_cmpxchg(&mapping->i_mmap_writable, 0, -1) == 0;
}

static void pg_mapping_allow(struct address_space *mapping)
{
    atomic_cmpxchg(&mapping->i_mmap_writable, -1, 0);
}

static struct block_device *pg_parent_disk_bdev(struct block_device *bdev)
{
#if LINUX_VERSION_CODE >= KERNEL_VERSION(5, 11, 0)
    return bdev->bd_disk ? bdev->bd_disk->part0 : NULL;
#else
    return bdev->bd_contains;
#endif
}

/* A write to the parent whole disk at an offset rewrites any partition, so the
 * parent mapping must participate in the same gate. */
static bool pg_hold_mapping_refs(u32 slot, struct block_device *bdev)
{
    struct address_space *mapping = pg_bdev_mapping(bdev);
    struct block_device *whole = pg_parent_disk_bdev(bdev);

    if (!pg_mapping_deny(mapping)) {
        return false;
    }
    pg_denied_mappings[slot] = true;
    if (whole && whole != bdev) {
        struct address_space *whole_mapping = pg_bdev_mapping(whole);

        if (!pg_mapping_deny(whole_mapping)) {
            pg_mapping_allow(mapping);
            pg_denied_mappings[slot] = false;
            return false;
        }
        pg_denied_whole[slot] = true;
    }
    return true;
}

static void pg_drop_mapping_refs(u32 slot, struct block_device *bdev)
{
    struct block_device *whole = pg_parent_disk_bdev(bdev);

    if (pg_denied_whole[slot] && whole && whole != bdev) {
        pg_mapping_allow(pg_bdev_mapping(whole));
        pg_denied_whole[slot] = false;
    }
    if (pg_denied_mappings[slot]) {
        pg_mapping_allow(pg_bdev_mapping(bdev));
        pg_denied_mappings[slot] = false;
    }
}

/* Defined below with the other dev_t hash helpers; the resolver records both
 * partitions and parent disks while it holds the open block files. */
static void pg_hash_add(dev_t dev);

/* Arm-time pass: open and hold every selected block device, remember its
 * original RO flag and parent disk. Strict mode refuses pre-existing writable
 * mappings; compatible mode tolerates them here and lets the later latch deny
 * only new ones. Holding the open file is what makes the later restore touch
 * the *same* object even if the by-name alias is re-pointed or removed. */
static int pg_resolve_locked(bool strict)
{
    u32 i;
    u32 j;

    pg_resolved_count = 0;
    pg_missing_count = 0;
    pg_ro_failures = 0;
    pg_disk_count = 0;

    for (i = 0; i < pg_path_count; i++) {
        struct file *file;
        struct inode *inode;
        struct block_device *bdev;
        dev_t dev;
        bool dup = false;
        u32 slot;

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
        for (j = 0; j < pg_resolved_count; j++) {
            if (pg_devices[j] == dev) {
                dup = true;
                break;
            }
        }
        if (dup) {
            pg_path_masks[j] |= pg_path_masks[i];
            filp_close(file, NULL);
            continue;
        }
        if (pg_resolved_count >= PG_MAX_PATHS) {
            filp_close(file, NULL);
            return -EOVERFLOW;
        }
        slot = pg_resolved_count;
        bdev = I_BDEV(file->f_mapping->host);
        if (!bdev) {
            filp_close(file, NULL);
            return -ENODEV;
        }
        if (strict && mapping_writably_mapped(pg_bdev_mapping(bdev))) {
            pr_warn("partition_guard: strict mode refuses a pre-existing writable mapping on %u:%u\n",
                    MAJOR(dev), MINOR(dev));
            filp_close(file, NULL);
            return -EBUSY;
        }
        pg_path_masks[slot] = pg_path_masks[i];
        pg_block_files[slot] = file;
        pg_devices[slot] = dev;
        pg_hash_add(dev);
        pg_original_ro[slot] = pg_device_ro(bdev);
        pg_ro_changed[slot] = false;
        if (bdev->bd_disk) {
            dev_t disk = disk_devt(bdev->bd_disk);
            u32 d;
            bool seen = false;

            for (d = 0; d < pg_disk_count; d++) {
                if (pg_disk_devts[d] == disk) {
                    seen = true;
                    break;
                }
            }
            if (!seen && pg_disk_count < PG_MAX_PATHS) {
                pg_disk_devts[pg_disk_count++] = disk;
                pg_hash_add(disk);
            }
        }
        pg_resolved_count = slot + 1;
    }
    return pg_resolved_count ? 0 : -ENOENT;
}

/* RO pass over the held objects. Only devices this guard actually changed are
 * restored, and a failed restore keeps the references so disabling can retry
 * instead of losing the original objects. */
static int pg_update_ro_locked(bool readonly)
{
    u32 i;

    pg_ro_failures = 0;
    for (i = 0; i < pg_resolved_count; i++) {
        struct block_device *bdev = I_BDEV(pg_block_files[i]->f_mapping->host);
        bool target = readonly || pg_original_ro[i];

        if (readonly) {
            if (!(pg_path_masks[i] & ~PG_MUTABLE_MASK)) {
                continue;
            }
            pg_ro_changed[i] = true;
        } else if (!pg_ro_changed[i]) {
            continue;
        }
        pg_set_device_ro(bdev, target ? 1 : 0);
        if (pg_device_ro(bdev) != target) {
            pg_ro_failures++;
        } else if (!readonly) {
            pg_ro_changed[i] = false;
        }
    }
    if (pg_ro_failures) {
        pr_warn("partition_guard: %u block-device RO updates failed\n", pg_ro_failures);
    }
    return pg_ro_failures ? -EIO : 0;
}

static void pg_release_devices_locked(void)
{
    while (pg_resolved_count) {
        u32 slot = --pg_resolved_count;

        if (pg_block_files[slot]) {
            struct block_device *bdev = I_BDEV(pg_block_files[slot]->f_mapping->host);

            if (bdev) {
                pg_drop_mapping_refs(slot, bdev);
            }
            if (pg_denied_writes[slot]) {
                allow_write_access(pg_block_files[slot]);
                pg_denied_writes[slot] = false;
            }
            filp_close(pg_block_files[slot], NULL);
            pg_block_files[slot] = NULL;
        }
        pg_ro_changed[slot] = false;
        pg_devices[slot] = 0;
    }
}
/* Open-addressed dev_t set: the permission hooks are hot and the linear scan
 * over every alias was the most expensive part of the block gate. Written under
 * pg_lock while disabled, read lock-free once armed. 0 is the empty marker (no
 * real block device uses 0:0). */
#define PG_HASH_BITS 10
#define PG_HASH_SIZE (1u << PG_HASH_BITS)
static dev_t pg_dev_hash[PG_HASH_SIZE];

static u32 pg_hash_slot(dev_t dev)
{
    return (u32)(((u64)dev * 2654435761u) >> (32 - PG_HASH_BITS)) & (PG_HASH_SIZE - 1);
}

static void pg_hash_add(dev_t dev)
{
    u32 start;
    u32 n;

    if (!dev) {
        return;
    }
    start = pg_hash_slot(dev);
    for (n = 0; n < PG_HASH_SIZE; n++) {
        u32 slot = (start + n) & (PG_HASH_SIZE - 1);

        if (pg_dev_hash[slot] == 0 || pg_dev_hash[slot] == dev) {
            pg_dev_hash[slot] = dev;
            return;
        }
    }
}

static bool pg_hash_has(dev_t dev)
{
    u32 start;
    u32 n;

    if (!dev) {
        return false;
    }
    start = pg_hash_slot(dev);
    for (n = 0; n < PG_HASH_SIZE; n++) {
        dev_t value = READ_ONCE(pg_dev_hash[(start + n) & (PG_HASH_SIZE - 1)]);

        if (!value) {
            return false;
        }
        if (value == dev) {
            return true;
        }
    }
    return false;
}

static void pg_hash_clear(void)
{
    memset(pg_dev_hash, 0, sizeof(pg_dev_hash));
}

/* Resolve the driver name of a dev_t through /sys/dev/block/MAJ:MIN.
 *
 * There is no version-portable way to map a dev_t to a struct block_device
 * from a loadable module: blkdev_get_no_open() is not exported on any KMI,
 * bdget() is static in 5.10, blkdev_get_by_dev() changed signature in 6.6 and
 * bdev_file_open_by_dev() only appears in 6.12. The sysfs symlink is a stable
 * ABI: it resolves to the gendisk/partition kobject and its final dentry name
 * is the driver name ("zram0", "loop3", "sda1"). Only a path walk is needed,
 * no device open, so nothing here can recurse into the block layer. */
static bool pg_pseudo_dev_lookup(dev_t dev)
{
    struct path path;
    char *name;
    bool pseudo = false;

    name = kasprintf(GFP_KERNEL, "/sys/dev/block/%u:%u", MAJOR(dev), MINOR(dev));
    if (!name) {
        return false;
    }
    if (kern_path(name, LOOKUP_FOLLOW, &path) == 0) {
        const char *base = path.dentry->d_name.name;

        if (base && (!strncmp(base, "zram", 4) || !strncmp(base, "loop", 4) || !strncmp(base, "ram", 3))) {
            pseudo = true;
        }
        path_put(&path);
    }
    kfree(name);
    return pseudo;
}

/* Memory-backed pseudo devices (zram swap, loop images) are not partitions and
 * blocking them breaks swap and loop mounts, so ALL_RAW must not cover them.
 * Resolve the name on every miss instead of keeping a positive dev_t cache:
 * dynamic block majors/minors can be reused after a device disappears, and a
 * stale positive entry would let a later real partition inherit that exemption. */
static bool pg_pseudo_dev(dev_t dev)
{
    return pg_pseudo_dev_lookup(dev);
}

static bool pg_disk_has_protected(dev_t disk);

static bool pg_protected(dev_t dev)
{
    if (!READ_ONCE(pg_enabled)) {
        return false;
    }
    smp_rmb();
    return pg_hash_has(dev) || pg_disk_has_protected(dev);
}

static bool pg_disk_has_protected(dev_t disk)
{
    u32 i;
    u32 count = READ_ONCE(pg_disk_count);

    for (i = 0; i < count; i++) {
        if (READ_ONCE(pg_disk_devts[i]) == disk) {
            return true;
        }
    }
    return false;
}

/* A partition can also be modified by writing its parent whole-disk device at
 * an offset. Deny exactly the disks that host a protected partition; the
 * ALL_RAW bit additionally freezes every raw block node (as documented: devtmpfs
 * stays writable but /dev block aliases are raw-write-only).
 *
 * Only the device number is compared: LSM hooks receive a devtmpfs node inode,
 * which must never be turned into a struct block_device via I_BDEV(). */
static bool pg_block_write_denied(dev_t dev)
{
    if (!READ_ONCE(pg_enabled)) {
        return false;
    }
    if (READ_ONCE(pg_armed_mask) & KSU_PARTITION_GUARD_ALL_RAW) {
        /* zram/loop are memory-backed and unrelated to the partitions we guard. */
        return !pg_pseudo_dev(dev);
    }
    return pg_protected(dev);
}

static DEFINE_RATELIMIT_STATE(pg_deny_rl, HZ, 10);

static bool pg_files_denied(struct inode *inode, int mask)
{
    if (!ksu_partition_guard_files_denied(inode, mask)) {
        return false;
    }
    /* Compatible mode keeps ordinary Android usable: root, the manager and each
     * inode owner may still write. Strict mode denies every caller. */
    if (!READ_ONCE(pg_strict) && inode &&
        (current_uid().val == 0 || is_manager() || uid_eq(inode->i_uid, current_fsuid()))) {
        return false;
    }
    return true;
}

static bool pg_files_mapping_denied(struct inode *inode)
{
    if (!ksu_partition_guard_files_mapping_denied(inode)) {
        return false;
    }
    if (!READ_ONCE(pg_strict) && inode &&
        (current_uid().val == 0 || is_manager() || uid_eq(inode->i_uid, current_fsuid()))) {
        return false;
    }
    return true;
}

static int pg_deny(dev_t dev, const char *operation)
{
    char object[48];

    scnprintf(object, sizeof(object), "block/%u:%u", MAJOR(dev), MINOR(dev));
    /* A denied write can repeat at io frequency (a looping app, a retrying
     * service). The audit trail must not turn into an allocation storm in the
     * LSM path, so the user-visible emit is rate limited while the return value
     * stays a per-call EPERM. */
    if (__ratelimit(&pg_deny_rl)) {
        ksu_sulog_emit_kernel_event(-EPERM, object, operation, GFP_ATOMIC);
        pr_warn_ratelimited("partition_guard: denied %s on %s by %s:%d\n", operation, object, current->comm,
                            task_pid_nr(current));
    }
    return -EPERM;
}

static int pg_deny_file(const char *operation)
{
    if (__ratelimit(&pg_deny_rl)) {
        ksu_sulog_emit_kernel_event(-EPERM, "file", operation, GFP_ATOMIC);
        pr_warn_ratelimited("partition_guard: denied %s by %s:%d\n", operation, current->comm,
                            task_pid_nr(current));
    }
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
/* 6.8 split compat ioctls into their own LSM entry. Best effort: if the symbol
 * is absent on a given KMI the native hook still covers the 64-bit path. */
static struct ksu_lsm_hook pg_compat_ioctl_hook;
static bool pg_compat_ioctl_installed;
#endif

static int pg_inode_permission_entry(struct inode *inode, int mask)
{
    pg_inode_permission_t original = (pg_inode_permission_t)pg_inode_hook.original;

    if (!inode) {
        return original ? original(inode, mask) : 0;
    }
    if (S_ISBLK(inode->i_mode) && (mask & MAY_WRITE) && pg_block_write_denied(inode->i_rdev)) {
        return pg_deny(inode->i_rdev, "inode_permission:write");
    }
    if (pg_files_denied(inode, mask)) {
        return pg_deny_file("inode_permission:filesystem");
    }
    return original ? original(inode, mask) : 0;
}

static int pg_file_permission_entry(struct file *file, int mask)
{
    pg_file_permission_t original = (pg_file_permission_t)pg_file_hook.original;
    struct inode *inode;

    if (!file) {
        return original ? original(file, mask) : 0;
    }
    inode = file_inode(file);
    if (!inode) {
        return original ? original(file, mask) : 0;
    }

    /* Unlike inode_permission, file_permission also covers descriptors opened
     * before the guard was enabled. */
    if (S_ISBLK(inode->i_mode) && (mask & MAY_WRITE) && pg_block_write_denied(inode->i_rdev)) {
        return pg_deny(inode->i_rdev, "file_permission:write");
    }
    if (pg_files_denied(inode, mask)) {
        return pg_deny_file("file_permission:filesystem");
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
    if (!inode) {
        return false;
    }
    if (S_ISBLK(inode->i_mode)) {
        if (READ_ONCE(pg_activating)) {
            return true;
        }
        smp_rmb();
        return pg_block_write_denied(inode->i_rdev);
    }
    return pg_files_mapping_denied(inode);
}

static int pg_mmap_file_entry(struct file *file, unsigned long reqprot, unsigned long prot, unsigned long flags)
{
    pg_mmap_file_t original = (pg_mmap_file_t)pg_mmap_hook.original;
    int ret = original ? original(file, reqprot, prot, flags) : 0;

    if (ret) {
        return ret;
    }
    if (pg_shared_write_mapping_denied(file, prot, flags & MAP_SHARED)) {
        struct inode *inode = file_inode(file);

        if (inode && S_ISBLK(inode->i_mode)) {
            return pg_deny(inode->i_rdev, "mmap_file:shared_write");
        }
        return pg_deny_file("mmap_file:shared_write");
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
        struct inode *inode = vma->vm_file ? file_inode(vma->vm_file) : NULL;

        if (inode && S_ISBLK(inode->i_mode)) {
            return pg_deny(inode->i_rdev, "file_mprotect:shared_write");
        }
        return pg_deny_file("file_mprotect:shared_write");
    }
    return 0;
}

static int pg_file_ioctl_entry(struct file *file, unsigned int cmd, unsigned long arg)
{
    pg_file_ioctl_t original = (pg_file_ioctl_t)pg_ioctl_hook.original;
    struct inode *inode;
    bool dangerous = false;

    if (!file) {
        return original ? original(file, cmd, arg) : 0;
    }
    inode = file_inode(file);
    if (!inode) {
        return original ? original(file, cmd, arg) : 0;
    }
    if (READ_ONCE(pg_strict) && ksu_partition_guard_files_ioctl_denied(inode)) {
        return pg_deny_file("file_ioctl:filesystem");
    }

    switch (cmd) {
#ifdef BLKROSET
    case BLKROSET:
#endif
#ifdef BLKRRPART
    case BLKRRPART:
#endif
#ifdef BLKPG
    case BLKPG:
#endif
#ifdef BLKFLSBUF
    case BLKFLSBUF:
#endif
#ifdef BLKDISCARD
    case BLKDISCARD:
#endif
#ifdef BLKSECDISCARD
    case BLKSECDISCARD:
#endif
#ifdef BLKZEROOUT
    case BLKZEROOUT:
#endif
        dangerous = true;
        break;
    default:
        break;
    }
    if (dangerous && S_ISBLK(inode->i_mode) && pg_block_write_denied(inode->i_rdev)) {
        return pg_deny(inode->i_rdev, "file_ioctl:write");
    }
    return original ? original(file, cmd, arg) : 0;
}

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
    pg_compat_ioctl_hook = (struct ksu_lsm_hook)KSU_LSM_HOOK_INIT(file_ioctl_compat, "selinux_file_ioctl_compat",
                                                                 pg_file_ioctl_entry, 0);
    if (ksu_lsm_hook(&pg_compat_ioctl_hook) == 0) {
        pg_compat_ioctl_installed = true;
    } else {
        pr_warn("partition_guard: compat ioctl hook unavailable on this kernel\n");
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
    if (!pg_hooks_installed) {
        return;
    }
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 8, 0)
    if (pg_compat_ioctl_installed) {
        ksu_lsm_unhook(&pg_compat_ioctl_hook);
        pg_compat_ioctl_installed = false;
    }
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

    WRITE_ONCE(pg_enabled, false);
    WRITE_ONCE(pg_activating, false);
    smp_wmb();
    ksu_partition_guard_key_window(false);
    ksu_partition_guard_files_disable();
    if (clear_ro && pg_resolved_count) {
        ret = pg_update_ro_locked(false);
    }
    /* Keep the held block files when a restore failed: another disable can
     * retry the same objects instead of losing track of them. */
    if (!ret) {
        pg_release_devices_locked();
    } else {
        pr_err("partition_guard: RO restore failed (%d); keeping device references for retry\n", ret);
    }
    pg_path_count = 0;
    pg_missing_count = 0;
    pg_disk_count = 0;
    pg_fs_dev_count = 0;
    pg_cached_scan_valid = false;
    pg_hash_clear();
    WRITE_ONCE(pg_armed_mask, 0);
    smp_wmb();
    return ret;
}

/* Collect the superblock dev numbers of the mounted protected filesystems so
 * the FILES bit can match with a single pointer-free comparison. devtmpfs (/dev)
 * is deliberately absent: the docs keep /dev writable and freeze only its block
 * nodes through ALL_RAW. */
/* Optional roots may legitimately be absent on a given device; /data may not,
 * and a selection that ends up covering nothing is a discovery failure, not an
 * enabled guard. */
static int pg_collect_fs_devs(u64 mask)
{
    static const char *const roots[] = { "/data", "/system", "/vendor", "/system_ext", "/product", "/odm" };
    bool data_seen = false;
    u32 i;
    u32 j;

    pg_fs_dev_count = 0;
    if (!(mask & KSU_PARTITION_GUARD_FILES)) {
        return 0;
    }
    for (i = 0; i < ARRAY_SIZE(roots) && pg_fs_dev_count < PG_MAX_FS; i++) {
        struct path path;
        dev_t dev;
        bool dup = false;
        int err = kern_path(roots[i], LOOKUP_FOLLOW, &path);

        if (err) {
            /* A root that was never built into this device is legitimately
             * absent (ENOENT/ENOTDIR); an I/O or permission error on a root we
             * are asked to protect is not the same thing. */
            if (err != -ENOENT && err != -ENOTDIR) {
                pr_err("partition_guard: cannot resolve %s (%d); refusing file protection\n", roots[i],
                       err);
                return err;
            }
            if (!strcmp(roots[i], "/data")) {
                pr_err("partition_guard: %s is unavailable; refusing file protection\n", roots[i]);
                return -ENODEV;
            }
            continue;
        }
        dev = path.dentry->d_sb->s_dev;
        path_put(&path);
        if (!strcmp(roots[i], "/data")) {
            data_seen = true;
        }
        for (j = 0; j < pg_fs_dev_count; j++) {
            if (pg_fs_devts[j] == dev) {
                dup = true;
                break;
            }
        }
        if (!dup) {
            pg_fs_devts[pg_fs_dev_count++] = dev;
        }
    }
    if (!data_seen || !pg_fs_dev_count) {
        pr_err("partition_guard: no protected filesystem discovered (data_seen=%u count=%u)\n",
               data_seen ? 1u : 0u, pg_fs_dev_count);
        return -ENOENT;
    }
    pr_info("partition_guard: file-freeze covers %u filesystems\n", pg_fs_dev_count);
    return 0;
}

static int pg_enable_locked(u64 protected_mask, bool strict)
{
    struct pg_scan_result scan = {};
    char (*paths)[PG_PATH_LEN];
    u64 *masks;
    bool keep_refs = false;
    u32 i;
    int ret;

    if (pg_enabled) {
        if (protected_mask != pg_protected_mask) {
            return -EBUSY;
        }
        /* A live strict-mode switch only changes the exemption policy; the
         * armed devices, mappings and block gate stay exactly as they are.
         * Compatible-to-strict cannot revoke mappings that were tolerated at
         * arm time, so those stay until they are unmapped by their owners. */
        if (strict != READ_ONCE(pg_strict)) {
            WRITE_ONCE(pg_strict, strict);
            pr_info("partition_guard: strict mode switched while armed\n");
        }
        return 0;
    }
    if (!protected_mask) {
        return -EINVAL;
    }
    /* A previous disable may have failed to restore the original RO flags; its
     * held references are still live. Retry that restore before arming again,
     * otherwise the open files would be dropped without closing them. */
    if (pg_resolved_count) {
        ret = pg_disable_locked(true);
        if (ret) {
            return ret;
        }
    }
    /* The contract requires a two-second volume-down rescue. Without a
     * registered input device there is no way out of a bad freeze, so refusing
     * to arm is safer than arming without one. */
    if (!ksu_partition_guard_key_available()) {
        pr_err("partition_guard: no volume-down rescue input device; refusing to arm\n");
        return -EOPNOTSUPP;
    }
    /* A selection without any block class (raw-only, files-only, or both) has
     * nothing to discover or make read-only, so arm it directly. */
    if (!(protected_mask & ~(KSU_PARTITION_GUARD_ALL_RAW | KSU_PARTITION_GUARD_FILES))) {
        ret = pg_install_hooks_locked();
        if (ret) {
            return ret;
        }
        ret = pg_collect_fs_devs(protected_mask);
        if (ret) {
            pg_uninstall_hooks_locked();
            return ret;
        }
        /* The FILES bit is not only a block discovery hint: a raw-only or
         * files-only selection must still install the file-content layer,
         * otherwise FILES silently protects nothing. Publish the requested
         * strict mode first: the file layer's mmap hooks consult pg_strict
         * while preparing, and a stale compatible value would exempt the
         * manager's own mappings from the race-closing deny. */
        WRITE_ONCE(pg_strict, strict);
        ret = ksu_partition_guard_files_prepare(protected_mask, strict);
        if (ret) {
            ksu_partition_guard_files_disable();
            pg_uninstall_hooks_locked();
            return ret;
        }
        pg_protected_mask = protected_mask;
        pg_strict = strict;
        WRITE_ONCE(pg_armed_mask, protected_mask);
        smp_wmb();
        WRITE_ONCE(pg_enabled, true);
        smp_wmb();
        ksu_partition_guard_key_window(true);
        pr_info("partition_guard: classless protection armed (mask=0x%llx, files=%u)\n",
                (unsigned long long)protected_mask, pg_fs_dev_count);
        return 0;
    }
    ret = pg_install_hooks_locked();
    if (ret) {
        return ret;
    }
    /* Existing writable shared mappings cannot be revoked reliably. Refuse
     * them during resolution, and close the scan-to-enable race by rejecting
     * new shared writable block mappings until pg_enabled takes over. */
    WRITE_ONCE(pg_activating, true);
    smp_wmb();

    paths = kvmalloc_array(PG_MAX_PATHS, PG_PATH_LEN, GFP_KERNEL);
    masks = kvmalloc_array(PG_MAX_PATHS, sizeof(*masks), GFP_KERNEL);
    if (!paths || !masks) {
        ret = -ENOMEM;
        goto out;
    }
    ret = pg_collect_stats(protected_mask, &scan, paths, masks);
    if (ret) {
        goto out;
    }
    /* Fail closed: a truncated or partly unreadable discovery must never arm a
     * guard that silently protects less than requested. */
    if (scan.overflow) {
        pr_err("partition_guard: discovery overflow (names/paths exceeded %u/%u); refusing to arm\n",
               PG_MAX_NAMES, PG_MAX_PATHS);
        ret = -EOVERFLOW;
        goto out;
    }
    if (scan.scan_errors) {
        pr_err("partition_guard: discovery incomplete (errors=%u first_errno=%d); refusing to arm\n",
               scan.scan_errors, scan.first_errno);
        ret = scan.first_errno ? scan.first_errno : -EIO;
        goto out;
    }
    if (!scan.matched_count) {
        ret = scan.first_errno ? scan.first_errno : -ENOENT;
        pr_err("partition_guard: no protected alias discovered (first_errno=%d)\n", scan.first_errno);
        goto out;
    }

    memcpy(pg_paths, paths, sizeof(pg_paths));
    memcpy(pg_path_masks, masks, sizeof(pg_path_masks));
    pg_path_count = scan.matched_count;
    ret = pg_resolve_locked(strict);
    /* Every alias that was selected must resolve; a missing init_boot was
     * already excluded during discovery, so a failure here means the set is
     * incomplete and activation must fail closed. */
    if (ret) {
        goto clear_activation;
    }

    ret = pg_update_ro_locked(true);
    if (ret || pg_ro_failures) {
        /* Rollback before reporting failure. If the rollback itself fails some
         * devices are still read-only; keep the held references and the state a
         * later disable() needs to retry the original objects. */
        int rb = pg_update_ro_locked(false);

        ret = ret ? ret : -EIO;
        if (rb) {
            pr_err("partition_guard: enable rollback incomplete (%d); keeping device references\n", rb);
            keep_refs = true;
        }
        goto clear_activation;
    }

    /* Cache the scan result now: the GET ioctl is polled by the settings UI and
     * must never walk /dev/block again while armed. */
    pg_cached_scan.partition_count = scan.partition_count;
    pg_cached_scan.matched_count = scan.matched_count;
    pg_cached_scan.scan_errors = scan.scan_errors;
    pg_cached_scan.matched_mask = scan.matched_mask;
    pg_cached_scan_valid = true;
    ret = pg_collect_fs_devs(protected_mask);
    if (ret) {
        int rb = pg_update_ro_locked(false);

        if (rb) {
            pr_err("partition_guard: filesystem-stage rollback incomplete (%d); keeping references\n",
                   rb);
            keep_refs = true;
        }
        goto clear_activation;
    }
    /* Publish the requested strict mode before the file layer scans: its mmap
     * hooks consult pg_strict while preparing, and a stale compatible value
     * would exempt root/manager/owner mappings from the race-closing deny. */
    WRITE_ONCE(pg_strict, strict);
    ret = ksu_partition_guard_files_prepare(protected_mask, strict);
    if (ret) {
        int rb = pg_update_ro_locked(false);

        if (rb) {
            pr_err("partition_guard: file-layer rollback incomplete (%d); keeping references\n", rb);
            keep_refs = true;
        }
        goto clear_activation;
    }
    for (i = 0; i < pg_resolved_count; i++) {
        struct block_device *bdev = I_BDEV(pg_block_files[i]->f_mapping->host);

        if (!bdev) {
            ret = -ENODEV;
            break;
        }
        /* Mapping gate: cmpxchg(0 -> -1) proves there is no live writer and
         * refuses every new shared writable mapping. In strict mode a live
         * writer is fatal; compatible mode tolerates it because the pages cannot
         * be revoked and the guard would otherwise never arm. */
        if (!pg_hold_mapping_refs(i, bdev)) {
            if (strict) {
                ret = -EBUSY;
                break;
            }
            pr_warn("partition_guard: compatible mode tolerates an existing writable mapping on %u:%u\n",
                    MAJOR(pg_devices[i]), MINOR(pg_devices[i]));
        }
        if (deny_write_access(pg_block_files[i])) {
            if (strict) {
                ret = -EBUSY;
                break;
            }
        } else {
            pg_denied_writes[i] = true;
        }
    }
    if (ret) {
        int rb = pg_update_ro_locked(false);

        if (rb) {
            pr_err("partition_guard: arm rollback incomplete (%d); keeping device references\n", rb);
            keep_refs = true;
        } else {
            pg_release_devices_locked();
        }
        goto clear_activation;
    }
    pg_protected_mask = protected_mask;
    pg_strict = strict;
    WRITE_ONCE(pg_armed_mask, protected_mask);
    smp_wmb();
    WRITE_ONCE(pg_enabled, true);
    smp_wmb();
    ksu_partition_guard_key_window(true);
    pr_info("partition_guard: protecting %u aliases (mask=0x%llx, raw=%u files=%u)\n", pg_resolved_count,
            (unsigned long long)protected_mask, pg_disk_count, pg_fs_dev_count);
    goto out;

clear_activation:
    /* A failure after the file layer was prepared must tear it down as well:
     * otherwise the held superblocks and the pg_files_preparing/ready state
     * leak into a not-armed guard. */
    ksu_partition_guard_files_disable();
    if (!keep_refs) {
        pg_release_devices_locked();
    } else {
        pr_err("partition_guard: keeping %u held device references for retry\n", pg_resolved_count);
    }
    pg_path_count = 0;
    pg_missing_count = 0;
    pg_ro_failures = 0;
out:
    WRITE_ONCE(pg_activating, false);
    smp_wmb();
    kvfree(paths);
    kvfree(masks);
    return ret;
}

void ksu_partition_guard_physical_bypass(void)
{
    int ret;

    mutex_lock(&pg_lock);
    pg_bypassed = true;
    ret = pg_disable_locked(true);
    mutex_unlock(&pg_lock);
    ksu_sulog_emit_kernel_event(ret, "partition_guard", "boot-volume-down-bypass", GFP_KERNEL);
    pr_warn("partition_guard: volume-down rescue; protection bypassed for this boot\n");
}

static int pg_set_enabled(bool enabled, u64 protected_mask, bool strict)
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
        ret = pg_enable_locked(protected_mask, strict);
    } else {
        ret = pg_disable_locked(true);
        pg_protected_mask = protected_mask;
        /* Strict is also the next-arm preference. Recording it while disabled
         * keeps GET and a later manager enable consistent with the UI toggle. */
        pg_strict = strict;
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
    u64 mask = READ_ONCE(pg_protected_mask);
    int ret = 0;

    /* `1` is the boolean ABI ("complete default set"); a larger value is an
     * explicit KSU_PARTITION_GUARD_* mask, so force_feature=partition_guard:0x203
     * keeps its meaning instead of being rejected. */
    if (value > 1) {
        if (value & ~KSU_PARTITION_GUARD_KNOWN_MASK) {
            return -EINVAL;
        }
        mask = value;
        value = 1;
    }
    /* The generic feature path is also reachable from a root process. The guard
     * contract is manager-only once boot completed, and disable is always
     * manager-only: a root caller must not be able to drop protection. */
    if (!is_manager() && (!value || READ_ONCE(ksu_boot_completed))) {
        return -EPERM;
    }
    if (value && ksu_is_safe_mode()) {
        return pg_set_enabled(true, mask, false);
    }

    mutex_lock(&pg_lock);
    if (value && pg_bypassed) {
        ret = -EPERM;
    } else if (value) {
        ret = pg_enable_locked(mask, false);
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
    cmd.reserved[0] = READ_ONCE(pg_strict) ? KSU_PARTITION_GUARD_FLAG_STRICT : 0;
    /* No rescan here: a settings page polls this ioctl, and every rescan walks
     * /dev/block under pg_lock. The armed state was scanned when it was armed. */
    if (pg_cached_scan_valid) {
        cmd.partition_count = pg_cached_scan.partition_count;
        cmd.matched_count = pg_cached_scan.matched_count;
        cmd.scan_errors = pg_cached_scan.scan_errors;
        cmd.matched_mask = pg_cached_scan.matched_mask;
    } else {
        cmd.partition_count = 0;
        cmd.matched_count = 0;
        cmd.scan_errors = 0;
        cmd.matched_mask = 0;
    }
    mutex_unlock(&pg_lock);

    return copy_to_user(arg, &cmd, sizeof(cmd)) ? -EFAULT : 0;
}

int ksu_partition_guard_set(void __user *arg)
{
    struct ksu_partition_guard_cmd cmd;
    const struct cred *saved_cred;
    bool strict;
    int ret;

    if (copy_from_user(&cmd, arg, sizeof(cmd))) {
        return -EFAULT;
    }
    if (cmd.version != KSU_PARTITION_GUARD_VERSION || cmd.enabled > 1 || !cmd.protected_mask ||
        (cmd.protected_mask & ~KSU_PARTITION_GUARD_KNOWN_MASK) || cmd.reserved[1] != 0 ||
        (cmd.reserved[0] & ~KSU_PARTITION_GUARD_KNOWN_FLAGS)) {
        return -EINVAL;
    }
    strict = (cmd.reserved[0] & KSU_PARTITION_GUARD_FLAG_STRICT) != 0;
    /* Manager-only boundary: the dedicated ioctl is the manager's path. A root
     * process may re-arm before boot completed (boot replay), but must never be
     * able to disable protection once the system is up. */
    if (!is_manager() && (!cmd.enabled || READ_ONCE(ksu_boot_completed))) {
        return -EPERM;
    }
    saved_cred = override_creds(ksu_cred);
    ret = pg_set_enabled(cmd.enabled != 0, cmd.protected_mask, strict);
    revert_creds(saved_cred);
    ksu_sulog_emit_kernel_event(ret, "partition_guard", cmd.enabled ? "enable" : "disable", GFP_KERNEL);
    return ret;
}

void __init ksu_partition_guard_init(void)
{
    if (ksu_partition_guard_key_init()) {
        pr_err("partition_guard: volume-down rescue unavailable\n");
    }
    if (ksu_register_feature_handler(&pg_feature)) {
        pr_err("partition_guard: failed to register feature handler\n");
    }
}

void __exit ksu_partition_guard_exit(void)
{
    mutex_lock(&pg_lock);
    if (pg_disable_locked(true)) {
        pr_err("partition_guard: failed to restore original block RO flags at exit\n");
    }
    pg_release_devices_locked();
    pg_uninstall_hooks_locked();
    mutex_unlock(&pg_lock);
    ksu_partition_guard_files_exit();
    ksu_partition_guard_key_exit();
    ksu_unregister_feature_handler(KSU_FEATURE_PARTITION_GUARD);
}
