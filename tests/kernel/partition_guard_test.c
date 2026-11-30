#include <assert.h>
#include <errno.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

typedef uint64_t u64;
typedef unsigned int u32;
typedef unsigned int dev_t;
#define PG_MAX_PATHS 4
#define PG_PATH_LEN 32
#define GFP_KERNEL 0
#define READ_ONCE(x) (x)
#define WRITE_ONCE(x, v) ((x) = (v))
#define smp_wmb() ((void)0)
#define smp_rmb() ((void)0)
#define pr_info(...) ((void)0)
#define pr_warn(...) ((void)0)
#define mutex_lock(x) ((void)0)
#define mutex_unlock(x) ((void)0)
struct gendisk {
  dev_t number;
};
struct block_device {
  struct gendisk *bd_disk;
};
struct ksu_partition_guard_cmd {
  u32 matched_count, scan_errors;
  u64 reserved[2];
};
static dev_t disk_devt(struct gendisk *disk) { return disk->number; }
static bool pg_enabled, pg_activating, pg_bypassed;
static u64 pg_protected_mask;
static u32 pg_path_count, pg_resolved_count, pg_missing_count, pg_ro_failures;
static char pg_paths[PG_MAX_PATHS][PG_PATH_LEN];
static u64 pg_path_masks[PG_MAX_PATHS];
static dev_t pg_devices[PG_MAX_PATHS], pg_parent_devices[PG_MAX_PATHS];
static void *pg_set_device_ro = (void *)1;
static bool allocation_fails, caller_manager, safe_mode, files_disabled;
static int hooks_error, resolve_error, files_error;
static int pg_install_hooks_locked(void) { return hooks_error; }
static void *kcalloc(size_t count, size_t size, int flags) {
  return allocation_fails ? NULL : calloc(count, size);
}
static void kfree(void *p) { free(p); }
static int pg_collect_stats(u64 mask, struct ksu_partition_guard_cmd *cmd,
                            char paths[PG_MAX_PATHS][PG_PATH_LEN], u64 *masks) {
  cmd->matched_count = 1;
  return 0;
}
static int pg_resolve_locked(bool update, bool readonly) {
  return resolve_error;
}
static int ksu_partition_guard_files_prepare(const dev_t *devs, u32 count,
                                             u64 mask) {
  return files_error;
}
static void ksu_partition_guard_files_disable(void) { files_disabled = true; }
static bool ksu_is_safe_mode(void) { return safe_mode; }
static bool is_manager(void) { return caller_manager; }
static void pg_disable_locked(bool clear_ro) {
  pg_enabled = false;
  pg_activating = false;
}
#define BLKROGET 0x125e
#define BLKGETSIZE 0x1260
#define S_ISBLK(mode) ((mode) == 1)
struct super_block {
  dev_t s_dev;
};
struct inode {
  int i_mode;
  dev_t i_rdev;
  struct block_device *bdev;
  struct super_block *i_sb;
};
struct file {
  struct inode *inode;
};
typedef int (*pg_file_ioctl_t)(struct file *, unsigned int, unsigned long);
static struct {
  void *original;
} pg_ioctl_hook;
static struct inode *file_inode(struct file *f) { return f->inode; }
#define I_BDEV(inode) ((inode)->bdev)
static bool ksu_partition_guard_files_ioctl_denied(struct inode *inode) {
  return false;
}
static int pg_deny(dev_t dev, const char *operation) { return -EPERM; }
/* KERNEL_FUNCTIONS */

int main(void) {
  struct gendisk unrelated = {42}, parent = {20};
  struct block_device unrelated_dev = {&unrelated}, parent_dev = {&parent};
  pg_enabled = true;
  pg_resolved_count = 1;
  pg_devices[0] = 10;
  pg_parent_devices[0] = 20;
  assert(pg_block_write_denied(10, NULL));
  assert(pg_block_write_denied(20, &parent_dev));
  assert(!pg_block_write_denied(42, &unrelated_dev));
  struct inode protected_inode = {1, 10, NULL, NULL};
  struct file protected_file = {&protected_inode};
  assert(pg_file_ioctl_entry(&protected_file, BLKROGET, 0) == 0);
  assert(pg_file_ioctl_entry(&protected_file, 0x2285, 0) == -EPERM);
  protected_inode.i_rdev = 42;
  assert(pg_file_ioctl_entry(&protected_file, 0x2285, 0) == 0);
  pg_enabled = false;
  assert(!pg_block_write_denied(10, NULL));
  allocation_fails = true;
  assert(pg_enable_locked(1) == -ENOMEM);
  assert(!pg_activating && !pg_enabled);
  allocation_fails = false;
  files_error = -EBUSY;
  assert(pg_enable_locked(1) == -EBUSY);
  assert(!pg_activating && !pg_enabled && files_disabled);
  files_error = 0;
  caller_manager = false;
  pg_enabled = true;
  assert(pg_feature_set(0) == -EPERM && pg_enabled);
  caller_manager = true;
  assert(pg_feature_set(0) == 0 && !pg_enabled);
  safe_mode = true;
  caller_manager = false;
  assert(pg_feature_set(1) == 0 && pg_bypassed && !pg_enabled);
  safe_mode = false;
  assert(pg_feature_set(1) == -EPERM && !pg_enabled);
  assert(pg_feature_set(2) == -EINVAL);
  return 0;
}
