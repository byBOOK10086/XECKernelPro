// An independent input handler leaves key delivery and bootloader behavior
// untouched. The rescue window follows the guard state: it is open exactly while
// the partition guard is armed, so a two-second volume-down hold releases the
// freeze (the recovery path promised by the contract).
//
// Locking: pg_key_lock only guards the small counters and the handle list.
// ksu_partition_guard_key_window(false) must never synchronously cancel the
// worker: callers hold pg_lock, and the worker acquires pg_lock when it performs
// the bypass. The synchronous cancel therefore lives in key_exit() only, where
// no guard lock is held.
#include <linux/atomic.h>
#include <linux/errno.h>
#include <linux/input.h>
#include <linux/jiffies.h>
#include <linux/list.h>
#include <linux/slab.h>
#include <linux/spinlock.h>
#include <linux/workqueue.h>

#include "feature/partition_guard.h"
#include "klog.h"

#define PG_HOLD_MS 2000
/* The rescue gesture is only accepted for this long after arming. Keeping the
 * window open for the whole armed lifetime would let ordinary volume-down use
 * (a long press) silently bypass the guard. */
#define PG_RESCUE_WINDOW_MS 120000

static DEFINE_SPINLOCK(pg_key_lock);
static bool pg_key_window;
static bool pg_key_registered;
static atomic_t pg_key_devices = ATOMIC_INIT(0);
static unsigned long pg_key_pressed_at;
static unsigned int pg_down_devices;
static unsigned int pg_up_devices;
static struct delayed_work pg_hold_work;
static struct delayed_work pg_window_work;

struct pg_key_handle {
    struct input_handle handle;
    struct list_head node;
    bool down;
    bool up;
};

/* Every registered handle, so closing the window can reset per-device key state.
 * A stale "down" bit would otherwise swallow the first press after re-arming. */
static LIST_HEAD(pg_key_handles);

static void pg_window_close(struct work_struct *work)
{
    ksu_partition_guard_key_window(false);
}

static void pg_hold_check(struct work_struct *work)
{
    unsigned long flags;
    bool rescue;

    spin_lock_irqsave(&pg_key_lock, flags);
    rescue = pg_key_window && pg_down_devices && !pg_up_devices &&
             time_after_eq(jiffies, pg_key_pressed_at + msecs_to_jiffies(PG_HOLD_MS));
    if (rescue) {
        pg_key_window = false;
    }
    spin_unlock_irqrestore(&pg_key_lock, flags);
    if (rescue) {
        pr_warn("partition_guard: volume-down held for two seconds; bypassing for this boot\n");
        ksu_partition_guard_physical_bypass();
    }
}

static void pg_key_event(struct input_handle *handle, unsigned int type, unsigned int code, int value)
{
    struct pg_key_handle *key = container_of(handle, struct pg_key_handle, handle);
    unsigned long flags;

    if (type != EV_KEY || (code != KEY_VOLUMEDOWN && code != KEY_VOLUMEUP) || value == 2) {
        return;
    }
    spin_lock_irqsave(&pg_key_lock, flags);
    if (!pg_key_window) {
        /* Keep the physical state current while closed so reopening starts from
         * reality instead of a stale "down" bit. */
        if (code == KEY_VOLUMEUP) {
            key->up = !!value;
        } else {
            key->down = !!value;
        }
        goto out;
    }
    if (code == KEY_VOLUMEUP) {
        if (!!value != key->up) {
            key->up = !!value;
            if (value) {
                pg_up_devices++;
            } else if (pg_up_devices) {
                pg_up_devices--;
            }
        }
        /* A simultaneous two-volume-key combination is never the rescue gesture. */
        cancel_delayed_work(&pg_hold_work);
        if (!pg_up_devices && pg_down_devices) {
            pg_key_pressed_at = jiffies;
            mod_delayed_work(system_wq, &pg_hold_work, msecs_to_jiffies(PG_HOLD_MS));
        }
        goto out;
    }
    if (!!value == key->down) {
        goto out;
    }
    key->down = !!value;
    if (value) {
        if (!pg_down_devices++) {
            pg_key_pressed_at = jiffies;
            if (!pg_up_devices) {
                mod_delayed_work(system_wq, &pg_hold_work, msecs_to_jiffies(PG_HOLD_MS));
            }
        }
    } else if (pg_down_devices && !--pg_down_devices) {
        cancel_delayed_work(&pg_hold_work);
    }
out:
    spin_unlock_irqrestore(&pg_key_lock, flags);
}

static int pg_key_connect(struct input_handler *handler, struct input_dev *dev, const struct input_device_id *id)
{
    struct pg_key_handle *key;
    int ret;

    if (!test_bit(KEY_VOLUMEDOWN, dev->keybit) && !test_bit(KEY_VOLUMEUP, dev->keybit)) {
        return -ENODEV;
    }
    key = kzalloc(sizeof(*key), GFP_KERNEL);
    if (!key) {
        return -ENOMEM;
    }
    key->handle.dev = dev;
    key->handle.handler = handler;
    key->handle.name = "xec-partition-rescue";
    ret = input_register_handle(&key->handle);
    if (ret) {
        goto free;
    }
    ret = input_open_device(&key->handle);
    if (ret) {
        goto unregister;
    }
    spin_lock_irq(&pg_key_lock);
    list_add(&key->node, &pg_key_handles);
    spin_unlock_irq(&pg_key_lock);
    if (test_bit(KEY_VOLUMEDOWN, dev->keybit)) {
        atomic_inc(&pg_key_devices);
    }
    return 0;
unregister:
    input_unregister_handle(&key->handle);
free:
    kfree(key);
    return ret;
}

static void pg_key_disconnect(struct input_handle *handle)
{
    struct pg_key_handle *key = container_of(handle, struct pg_key_handle, handle);
    unsigned long flags;

    spin_lock_irqsave(&pg_key_lock, flags);
    /* Remove this device's contribution before it disappears: an input device
     * can vanish (USB/BT keys, dock) while a key is held, and a stale down count
     * would fire the rescue on its own. */
    if (key->down && pg_down_devices) {
        pg_down_devices--;
    }
    if (key->up && pg_up_devices) {
        pg_up_devices--;
    }
    key->down = false;
    key->up = false;
    list_del(&key->node);
    if (pg_key_window) {
        if (pg_down_devices && !pg_up_devices) {
            pg_key_pressed_at = jiffies;
            mod_delayed_work(system_wq, &pg_hold_work, msecs_to_jiffies(PG_HOLD_MS));
        } else {
            cancel_delayed_work(&pg_hold_work);
        }
    }
    spin_unlock_irqrestore(&pg_key_lock, flags);
    if (test_bit(KEY_VOLUMEDOWN, handle->dev->keybit) && atomic_read(&pg_key_devices) > 0) {
        atomic_dec(&pg_key_devices);
    }
    input_close_device(handle);
    input_unregister_handle(handle);
    kfree(key);
}

static const struct input_device_id pg_key_ids[] = {
    { .flags = INPUT_DEVICE_ID_MATCH_EVBIT, .evbit = { BIT_MASK(EV_KEY) } },
    {},
};
static struct input_handler pg_key_handler = {
    .event = pg_key_event,
    .connect = pg_key_connect,
    .disconnect = pg_key_disconnect,
    .name = "xec-partition-rescue",
    .id_table = pg_key_ids,
};

bool ksu_partition_guard_key_available(void)
{
    return READ_ONCE(pg_key_registered) && atomic_read(&pg_key_devices) > 0;
}

/* Open the rescue window exactly while the guard is armed.
 *
 * Physical key state (per handle) is *not* cleared: a volume-up key held before
 * the window opens must still veto the rescue, so the counts are recomputed from
 * the real state instead of being zeroed. Closing only abandons the pending
 * gesture; the worker is cancelled without waiting because this runs under
 * pg_lock and the worker takes that same lock for the bypass. */
void ksu_partition_guard_key_window(bool open)
{
    struct pg_key_handle *key;
    unsigned long flags;

    spin_lock_irqsave(&pg_key_lock, flags);
    pg_key_window = open;
    pg_down_devices = 0;
    pg_up_devices = 0;
    list_for_each_entry(key, &pg_key_handles, node) {
        if (key->down) {
            pg_down_devices++;
        }
        if (key->up) {
            pg_up_devices++;
        }
    }
    if (open && pg_down_devices && !pg_up_devices) {
        pg_key_pressed_at = jiffies;
        mod_delayed_work(system_wq, &pg_hold_work, msecs_to_jiffies(PG_HOLD_MS));
    } else {
        cancel_delayed_work(&pg_hold_work);
    }
    if (open) {
        mod_delayed_work(system_wq, &pg_window_work, msecs_to_jiffies(PG_RESCUE_WINDOW_MS));
    } else {
        cancel_delayed_work(&pg_window_work);
    }
    spin_unlock_irqrestore(&pg_key_lock, flags);
}

int ksu_partition_guard_key_init(void)
{
    int ret;

    INIT_DELAYED_WORK(&pg_hold_work, pg_hold_check);
    INIT_DELAYED_WORK(&pg_window_work, pg_window_close);
    ret = input_register_handler(&pg_key_handler);
    if (ret) {
        return ret;
    }
    pg_key_registered = true;
    return 0;
}

void ksu_partition_guard_key_exit(void)
{
    ksu_partition_guard_key_window(false);
    cancel_delayed_work_sync(&pg_window_work);
    cancel_delayed_work_sync(&pg_hold_work);
    if (pg_key_registered) {
        input_unregister_handler(&pg_key_handler);
        pg_key_registered = false;
    }
}
