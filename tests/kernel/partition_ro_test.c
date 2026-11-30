#include <assert.h>
#include <stdbool.h>
#define KERNEL_VERSION(a,b,c) (((a) << 16) | ((b) << 8) | (c))
#define READ_ONCE(v) (v)
#define WRITE_ONCE(v, value) ((v) = (value))
#define BD_READ_ONLY 1
struct hd_struct { int policy; };
struct block_device { struct hd_struct *bd_part; bool bd_read_only; unsigned int flags; };
static bool __attribute__((unused)) bdev_test_flag(struct block_device *b, unsigned int flag) { return (b->flags & flag) != 0; }
static void __attribute__((unused)) bdev_set_flag(struct block_device *b, unsigned int flag) { b->flags |= flag; }
static void __attribute__((unused)) bdev_clear_flag(struct block_device *b, unsigned int flag) { b->flags &= ~flag; }
/* KERNEL_FUNCTIONS */
int main(void) {
  struct hd_struct part = {0};
  struct block_device bdev = {&part, false, 8};
  assert(!pg_device_ro(&bdev));
  pg_set_device_ro(&bdev, 1);
  assert(pg_device_ro(&bdev));
  pg_set_device_ro(&bdev, 0);
  assert(!pg_device_ro(&bdev));
  assert(bdev.flags == 8); // Independent flags are preserved.
  return 0;
}
