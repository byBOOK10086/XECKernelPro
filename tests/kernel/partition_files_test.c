#include <assert.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#define READ_ONCE(x) (x)
#define smp_load_acquire(x) (*(x))
#define rcu_read_lock() ((void)0)
#define rcu_read_unlock() ((void)0)
#define MAY_WRITE 2
#define MAY_APPEND 8
#define MAY_READ 4
#define S_ISREG(mode) ((mode) == 1)
#define S_ISDIR(mode) ((mode) == 2)
#define S_ISLNK(mode) ((mode) == 3)
struct super_block {
  int unused;
};
struct inode {
  struct super_block *i_sb;
  int i_mode;
};
typedef unsigned int u32;
static struct super_block *pg_supers[4];
static u32 pg_super_count;
static struct super_block *pg_dev_super;
static bool pg_files_ready, pg_files_preparing, active;
static bool ksu_partition_guard_enabled(void) { return active; }
/* KERNEL_FUNCTIONS */
int main(void) {
  struct super_block selected = {0}, other = {0};
  struct inode file = {&selected, 1}, dir = {&selected, 2},
               symlink = {&selected, 3}, character = {&selected, 4};
  struct inode foreign = {&other, 1};
  static struct super_block devtmpfs = {0};
  struct inode property = {&devtmpfs, 1};
  pg_dev_super = &devtmpfs;
  pg_supers[1] = &devtmpfs; // Even an alias selected accidentally is excluded.
  pg_supers[0] = &selected;
  pg_super_count = 2;
  assert(!ksu_partition_guard_files_denied(&file, MAY_WRITE));
  pg_files_preparing = true;
  assert(!ksu_partition_guard_files_denied(&file, MAY_WRITE));
  assert(ksu_partition_guard_files_mapping_denied(&file));
  pg_files_ready = true;
  active = true;
  assert(!ksu_partition_guard_files_denied(&property, MAY_WRITE));
  assert(!ksu_partition_guard_files_mapping_denied(&property));
  assert(ksu_partition_guard_files_denied(&file, MAY_WRITE));
  assert(ksu_partition_guard_files_denied(&dir, MAY_WRITE));
  assert(ksu_partition_guard_files_denied(&symlink, MAY_WRITE));
  assert(!ksu_partition_guard_files_denied(&character, MAY_WRITE));
  assert(!ksu_partition_guard_files_denied(&file, MAY_READ));
  assert(!ksu_partition_guard_files_denied(&foreign, MAY_WRITE));
  assert(ksu_partition_guard_files_mapping_denied(&file));
  assert(!ksu_partition_guard_files_mapping_denied(NULL));
  assert(ksu_partition_guard_files_ioctl_denied(&dir));
  assert(!ksu_partition_guard_files_ioctl_denied(&character));
  pg_files_ready = true;
  pg_files_preparing = false;
  active = true;
  assert(ksu_partition_guard_files_denied(&file, MAY_APPEND));
  active = false;
  assert(!ksu_partition_guard_files_denied(&file, MAY_WRITE));
  return 0;
}
