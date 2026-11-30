#include <assert.h>
#include <errno.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
typedef unsigned int u32;
typedef uint64_t u64;
#ifdef _WIN32
typedef unsigned int dev_t;
#else
#include <sys/types.h>
#endif
#ifndef ENOTBLK
#define ENOTBLK 15
#endif
#define PG_MAX_PATHS 4
#define PG_PATH_LEN 32
#define PG_MUTABLE_MASK 0x1e00
#define KSU_PARTITION_GUARD_ALL_RAW 0x2000
#define O_RDONLY 0
#define O_LARGEFILE 0
#define IS_ERR(p) ((uintptr_t)(p) > (uintptr_t)-4096)
#define PTR_ERR(p) ((int)(intptr_t)(p))
#define S_ISBLK(mode) ((mode) == 1)
#define smp_store_release(p, value) (*(p) = (value))
struct inode;
struct gendisk { dev_t number; };
struct block_device { struct gendisk *bd_disk; bool ro; };
struct address_space { struct inode *host; };
struct inode { int i_mode; dev_t i_rdev; bool internal; struct block_device *bdev; };
struct file { struct inode *node; struct address_space *f_mapping; int refs; };
static char pg_paths[PG_MAX_PATHS][PG_PATH_LEN];
static u64 pg_path_masks[PG_MAX_PATHS], pg_resolved_masks[PG_MAX_PATHS];
static dev_t pg_devices[PG_MAX_PATHS], pg_parent_devices[PG_MAX_PATHS];
static bool pg_original_ro[PG_MAX_PATHS], pg_ro_changed[PG_MAX_PATHS];
static struct file *pg_block_files[PG_MAX_PATHS], *paths[PG_MAX_PATHS];
static u32 pg_path_count, pg_resolved_count, pg_missing_count, pg_ro_failures;
static int hold_error;
static unsigned hold_count;
static struct file *filp_open(const char *path, int flags, int mode) {
  unsigned index = (unsigned)atoi(path);
  if (!paths[index]) return (struct file *)(intptr_t)-ENOENT;
  paths[index]->refs++; return paths[index];
}
static void filp_close(struct file *file, void *unused) { assert(file->refs); file->refs--; }
static struct inode *file_inode(struct file *file) { return file->node; }
static struct block_device *I_BDEV(struct inode *inode) {
  assert(inode->internal); return inode->bdev;
}
static int pg_hold_block_mappings(struct block_device *bdev) { hold_count++; return hold_error; }
static dev_t disk_devt(struct gendisk *disk) { return disk->number; }
static bool pg_device_ro(struct block_device *bdev) { return bdev->ro; }
static bool restore_fails;
static void set_ro(struct block_device *bdev, int value) { if (!restore_fails) bdev->ro = value; }
static void (*pg_set_device_ro)(struct block_device *, int) = set_ro;
/* KERNEL_FUNCTIONS */
int main(void) {
  struct gendisk disk = {100};
  struct block_device bdev = {&disk, false};
  struct inode node = {1, 101, false, NULL}, internal = {1, 101, true, &bdev};
  struct address_space mapping = {&internal};
  struct file file = {&node, &mapping, 0}, alias = {&node, &mapping, 0};
  strcpy(pg_paths[0], "0"); strcpy(pg_paths[1], "1");
  paths[0] = &file; paths[1] = &alias;
  pg_path_masks[0] = 1; pg_path_masks[1] = 2;
  pg_path_count = 2;
  assert(pg_resolve_locked() == 0 && pg_resolved_count == 1);
  assert(file.refs == 1 && alias.refs == 0 && hold_count == 1);
  assert(pg_devices[0] == 101 && pg_parent_devices[0] == 100 && pg_resolved_masks[0] == 3);
  assert(pg_update_ro_locked(true) == 0 && bdev.ro);
  paths[0] = NULL; // Restoring must use the held object, never re-resolve a replaced path.
  restore_fails = true;
  assert(pg_update_ro_locked(false) == -EIO && bdev.ro && pg_ro_changed[0]);
  restore_fails = false;
  assert(pg_update_ro_locked(false) == 0 && !bdev.ro && !pg_ro_changed[0]);
  pg_release_devices_locked();
  assert(file.refs == 0 && pg_resolved_count == 0);
  paths[0] = &file; paths[1] = NULL;
  assert(pg_resolve_locked() == -ENOENT && pg_resolved_count == 1);
  pg_release_devices_locked();
  assert(file.refs == 0);
  pg_path_count = 1; hold_error = -EBUSY;
  assert(pg_resolve_locked() == -EBUSY && pg_resolved_count == 0 && file.refs == 0);
  return 0;
}
