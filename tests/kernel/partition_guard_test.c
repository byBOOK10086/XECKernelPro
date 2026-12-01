#include <assert.h>
#include <errno.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

typedef uint64_t u64;
typedef unsigned int u32;
#ifdef _WIN32
typedef unsigned int dev_t;
#else
#include <sys/types.h>
#endif
#define PG_MAX_PATHS 4
#define PG_PATH_LEN 32
#define GFP_KERNEL 0
#define READ_ONCE(x) (x)
#define WRITE_ONCE(x, v) ((x) = (v))
#define smp_wmb() ((void)0)
#define smp_rmb() ((void)0)
#define smp_load_acquire(p) (*(p))
#define rcu_read_lock() ((void)0)
#define rcu_read_unlock() ((void)0)
#define __user
#define KSU_PARTITION_GUARD_VERSION 1
#define KSU_PARTITION_GUARD_KNOWN_MASK 0x7fff
#define hweight64(v) __builtin_popcountll(v)
#define pr_info(...) ((void)0)
#define pr_warn(...) ((void)0)
#define mutex_lock(x) ((void)0)
#define mutex_unlock(x) ((void)0)
struct ksu_partition_guard_cmd {
  u32 version, enabled;
  u64 protected_mask;
  u32 protected_count, partition_count, matched_count, scan_errors;
  u32 resolved_count, missing_count, ro_failures, bypassed;
  u64 matched_mask, reserved[2];
};
static bool pg_enabled, pg_activating, pg_bypassed;
static u64 pg_protected_mask;
static u32 pg_path_count, pg_resolved_count, pg_missing_count, pg_ro_failures;
static char pg_paths[PG_MAX_PATHS][PG_PATH_LEN];
static u64 pg_path_masks[PG_MAX_PATHS];
static dev_t pg_devices[PG_MAX_PATHS], pg_parent_devices[PG_MAX_PATHS];
static bool ksu_boot_completed;
static bool allocation_fails, caller_manager, safe_mode, files_disabled;
static int hooks_error, resolve_error, files_error;
static bool rescue_available = true;
static bool ksu_partition_guard_key_available(void) { return rescue_available; }
static int pg_install_hooks_locked(void) { return hooks_error; }
/* The activation buffers outgrew the kernel stack once the scanner stopped
 * bounding itself to a 192-entry table; the real code allocates them with the
 * kv* helpers so large kmalloc() requests fall back to vmalloc(). */
static void *kvcalloc(size_t count, size_t size, int flags) {
  return allocation_fails ? NULL : calloc(count, size);
}
static void kvfree(void *p) { free(p); }
static int pg_collect_stats(u64 mask, struct ksu_partition_guard_cmd *cmd,
                            char paths[PG_MAX_PATHS][PG_PATH_LEN], u64 *masks) {
  cmd->matched_count = 1;
  return 0;
}
static int pg_resolve_locked(void) {
  return resolve_error;
}
static int ksu_partition_guard_files_prepare(const dev_t *devs, u32 count,
                                             u64 mask) {
  return files_error;
}
static int pg_update_ro_locked(bool readonly) { return 0; }
static bool ksu_is_safe_mode(void) { return safe_mode; }
static bool is_manager(void) { return caller_manager; }
static int pg_disable_locked(bool clear_ro) {
  pg_enabled = false;
  pg_activating = false;
  files_disabled = true;
  pg_missing_count = 0;
  pg_resolved_count = 0;
  return 0;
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
  struct super_block *i_sb;
};
struct file {
  struct inode *inode;
};
typedef int (*pg_file_ioctl_t)(struct file *, unsigned int, unsigned long);
static struct {
  void *original;
} pg_ioctl_hook, pg_compat_ioctl_hook;
static int compat_original(struct file *file, unsigned int cmd, unsigned long arg) { return 17; }
static struct inode *file_inode(struct file *f) { return f->inode; }
static bool ksu_partition_guard_files_ioctl_denied(struct inode *inode) {
  return false;
}
static int pg_deny(dev_t dev, const char *operation) { return -EPERM; }
static bool credentials_overridden;
static int credential_calls;
struct cred { int unused; };
static const struct cred privileged, saved;
static const struct cred *ksu_cred = &privileged;
static const struct cred *override_creds(const struct cred *cred) {
  assert(!credentials_overridden);
  credentials_overridden = true;
  credential_calls++;
  return &saved;
}
static void revert_creds(const struct cred *cred) {
  assert(credentials_overridden && cred == &saved);
  credentials_overridden = false;
}
static int copy_from_user(void *dst, const void *src, size_t size) {
  memcpy(dst, src, size); return 0;
}
static int copy_to_user(void *dst, const void *src, size_t size) {
  memcpy(dst, src, size); return 0;
}
static void ksu_sulog_emit_kernel_event(int ret, const char *a, const char *b, int gfp) {}
/* KERNEL_FUNCTIONS */

int main(void) {
  pg_enabled = true;
  pg_resolved_count = 1;
  pg_devices[0] = 10;
  pg_parent_devices[0] = 20;
  assert(pg_block_write_denied(10));
  assert(pg_block_write_denied(20));
  assert(!pg_block_write_denied(42));
  struct inode protected_inode = {1, 10, NULL};
  struct file protected_file = {&protected_inode};
  assert(pg_file_ioctl_entry(&protected_file, BLKROGET, 0) == 0);
  assert(pg_file_ioctl_entry(&protected_file, 0x2285, 0) == -EPERM);
  pg_compat_ioctl_hook.original = (void *)compat_original;
  assert(pg_file_ioctl_compat_entry(&protected_file, 0x2285, 0) == -EPERM);
  assert(pg_file_ioctl_compat_entry(&protected_file, BLKROGET, 0) == 17);
  protected_inode.i_rdev = 42;
  assert(pg_file_ioctl_entry(&protected_file, 0x2285, 0) == 0);
  assert(pg_file_ioctl_compat_entry(&protected_file, 0x2285, 0) == 17);
  pg_enabled = false;
  assert(!pg_block_write_denied(10));
  rescue_available = false;
  assert(pg_enable_locked(1) == -EOPNOTSUPP);
  rescue_available = true;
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
  struct ksu_partition_guard_cmd cmd = {
    .version = KSU_PARTITION_GUARD_VERSION, .enabled = 0, .protected_mask = 0x7fff
  };
  pg_bypassed = false;
  caller_manager = false;
  credential_calls = 0;
  pg_enabled = true;
  assert(ksu_partition_guard_set(&cmd) == -EPERM);
  assert(pg_enabled && credential_calls == 0 && !credentials_overridden);
  caller_manager = true;
  assert(ksu_partition_guard_set(&cmd) == 0 && !pg_enabled);
  assert(credential_calls == 1 && !credentials_overridden);
  caller_manager = false;
  cmd.enabled = 1;
  ksu_boot_completed = true;
  assert(ksu_partition_guard_set(&cmd) == -EPERM && !pg_enabled);
  assert(pg_feature_set(1) == -EPERM && !pg_enabled);
  ksu_boot_completed = false;
  assert(ksu_partition_guard_set(&cmd) == 0 && pg_enabled);
  assert(!credentials_overridden);
  assert(ksu_partition_guard_get(&cmd) == 0 && cmd.enabled == 1);
  assert(!credentials_overridden && cmd.protected_mask == 0x7fff);
  cmd.reserved[1] = 1;
  assert(ksu_partition_guard_set(&cmd) == -EINVAL);
  return 0;
}
