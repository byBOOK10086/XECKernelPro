#include <assert.h>
#include <errno.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdlib.h>
#define GFP_KERNEL 0
#define PG_MAX_MAPPINGS 4
struct list_head { struct list_head *next, *prev; };
#define LIST_HEAD(name) struct list_head name = {&name, &name}
#define list_entry(ptr, type, member) ((type *)((char *)(ptr) - offsetof(type, member)))
#define list_for_each_entry_safe(pos, nextpos, head, member) \
  for (pos = list_entry((head)->next, __typeof__(*pos), member), \
       nextpos = list_entry(pos->member.next, __typeof__(*pos), member); \
       &pos->member != (head); \
       pos = nextpos, nextpos = list_entry(nextpos->member.next, __typeof__(*nextpos), member))
static void list_add_tail(struct list_head *node, struct list_head *head) {
  node->prev = head->prev; node->next = head;
  head->prev->next = node; head->prev = node;
}
static void list_del(struct list_head *node) {
  node->prev->next = node->next; node->next->prev = node->prev;
}
struct address_space { int writable; };
struct inode { struct address_space *i_mapping; int refs; bool dying; };
struct pg_mapping_guard {
  struct list_head list;
  struct inode *inode;
  struct address_space *mapping;
};
static LIST_HEAD(pg_mapping_guards);
static unsigned int pg_mapping_count;
static bool allocation_fails;
static void *kmalloc(size_t size, int gfp) { return allocation_fails ? NULL : malloc(size); }
static void kfree(void *p) { free(p); }
static struct inode *igrab(struct inode *inode) {
  if (inode->dying) return NULL;
  inode->refs++; return inode;
}
static void iput(struct inode *inode) { assert(inode->refs > 0); inode->refs--; }
/* Model the documented kernel primitive to check guard lifetime and rollback.
 * Real mmap/VFS serialization is assessed by kernel/device testing. */
static int mapping_deny_writable(struct address_space *mapping) {
  if (mapping->writable > 0) return -EBUSY;
  mapping->writable--; return 0;
}
static void mapping_allow_writable(struct address_space *mapping) { mapping->writable++; }
/* KERNEL_FUNCTIONS */
int main(void) {
  struct address_space mapping = {0}, busy = {1};
  struct inode inode = {&mapping, 1, false}, writer = {&busy, 1, false};
  assert(ksu_partition_guard_mapping_hold(&inode) == 0);
  assert(mapping.writable == -1 && inode.refs == 2 && pg_mapping_count == 1);
  assert(ksu_partition_guard_mapping_hold(&writer) == -EBUSY);
  assert(busy.writable == 1 && writer.refs == 1 && pg_mapping_count == 1);
  pg_release_mappings();
  assert(mapping.writable == 0 && inode.refs == 1 && pg_mapping_count == 0);
  allocation_fails = true;
  assert(ksu_partition_guard_mapping_hold(&inode) == -ENOMEM);
  allocation_fails = false;
  inode.dying = true;
  assert(ksu_partition_guard_mapping_hold(&inode) == -EBUSY);
  inode.dying = false;
  for (unsigned i = 0; i < PG_MAX_MAPPINGS; i++)
    assert(ksu_partition_guard_mapping_hold(&inode) == 0);
  assert(ksu_partition_guard_mapping_hold(&inode) == -E2BIG);
  pg_release_mappings();
  pg_release_mappings();
  assert(mapping.writable == 0 && inode.refs == 1);
  return 0;
}
