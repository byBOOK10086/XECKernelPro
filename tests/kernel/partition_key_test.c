#include <assert.h>
#include <stdbool.h>
#include <stddef.h>
#define EV_KEY 1
#define KEY_VOLUMEDOWN 114
#define KEY_VOLUMEUP 115
#define PG_HOLD_MS 2000
#define READ_ONCE(x) (x)
#define msecs_to_jiffies(x) (x)
#define time_after_eq(a, b) ((long)((a) - (b)) >= 0)
#define spin_lock_irqsave(lock, flags) ((flags) = 0)
#define spin_unlock_irqrestore(lock, flags) ((void)(flags))
#define container_of(p, type, member)                                          \
  ((type *)((char *)(p) - offsetof(type, member)))
struct work_struct {
  int unused;
};
struct delayed_work {
  int unused;
};
struct input_handle {
  int unused;
};
struct pg_key_handle {
  struct input_handle handle;
  bool down, up;
};
static struct delayed_work pg_hold_work;
static bool pg_key_window, ksu_boot_completed, bypassed, scheduled;
static unsigned int pg_down_devices, pg_up_devices;
static unsigned long pg_key_pressed_at, jiffies;
static int system_wq;
static void ksu_partition_guard_physical_bypass(void) { bypassed = true; }
static void cancel_delayed_work(struct delayed_work *w) { scheduled = false; }
static void mod_delayed_work(int q, struct delayed_work *w, int delay) {
  scheduled = true;
}
/* KERNEL_FUNCTIONS */
int main(void) {
  struct pg_key_handle key = {0};
  struct work_struct work = {0};
  pg_key_window = true;
  jiffies = 10;
  pg_key_event(&key.handle, EV_KEY, KEY_VOLUMEDOWN, 1);
  assert(scheduled);
  jiffies = 2009;
  pg_hold_check(&work);
  assert(!bypassed);
  jiffies = 2010;
  pg_hold_check(&work);
  assert(bypassed && !pg_key_window);
  bypassed = false;
  pg_key_window = true;
  pg_key_event(&key.handle, EV_KEY, KEY_VOLUMEDOWN, 0);
  pg_key_event(&key.handle, EV_KEY, KEY_VOLUMEDOWN, 1);
  pg_key_event(&key.handle, EV_KEY, KEY_VOLUMEUP, 1);
  jiffies += 3000;
  pg_hold_check(&work);
  assert(!bypassed && !scheduled);
  pg_key_event(&key.handle, EV_KEY, KEY_VOLUMEUP, 0);
  assert(scheduled);
  jiffies += 1999;
  pg_hold_check(&work);
  assert(!bypassed);
  pg_key_event(&key.handle, EV_KEY, KEY_VOLUMEDOWN, 0);
  jiffies += 100;
  pg_hold_check(&work);
  assert(!bypassed && !scheduled);
  pg_key_event(&key.handle, EV_KEY, KEY_VOLUMEDOWN, 1);
  ksu_boot_completed = true;
  jiffies += 2000;
  pg_hold_check(&work);
  assert(!bypassed);
  return 0;
}
