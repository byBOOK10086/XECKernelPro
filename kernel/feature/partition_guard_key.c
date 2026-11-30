// An independent input handler leaves key delivery and bootloader behavior
// untouched. Only events after this LKM registers are visible here.
#include <linux/atomic.h>
#include <linux/input.h>
#include <linux/jiffies.h>
#include <linux/slab.h>
#include <linux/spinlock.h>
#include <linux/workqueue.h>

#include "feature/partition_guard.h"
#include "runtime/ksud_boot.h"

#define PG_HOLD_MS 2000
#define PG_BOOT_KEY_WINDOW_MS 120000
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
    bool down;
    bool up;
};

static void pg_hold_check(struct work_struct *work)
{
    unsigned long flags;
    bool bypass;

    spin_lock_irqsave(&pg_key_lock, flags);
    bypass = pg_key_window && !READ_ONCE(ksu_boot_completed) && pg_down_devices && !pg_up_devices &&
             time_after_eq(jiffies, pg_key_pressed_at + msecs_to_jiffies(PG_HOLD_MS));
    if (bypass)
        pg_key_window = false;
    spin_unlock_irqrestore(&pg_key_lock, flags);
    if (bypass)
        ksu_partition_guard_physical_bypass();
}

static void pg_window_close(struct work_struct *work)
{
    unsigned long flags;

    spin_lock_irqsave(&pg_key_lock, flags);
    pg_key_window = false;
    spin_unlock_irqrestore(&pg_key_lock, flags);
    cancel_delayed_work_sync(&pg_hold_work);
}

static void pg_key_event(struct input_handle *handle, unsigned int type, unsigned int code, int value)
{
    struct pg_key_handle *key = container_of(handle, struct pg_key_handle, handle);
    unsigned long flags;

    if (type != EV_KEY || (code != KEY_VOLUMEDOWN && code != KEY_VOLUMEUP) || value == 2)
        return;
    spin_lock_irqsave(&pg_key_lock, flags);
    if (!pg_key_window || READ_ONCE(ksu_boot_completed))
        goto out;
    if (code == KEY_VOLUMEUP) {
        if (!!value != key->up) {
            key->up = !!value;
            if (value)
                pg_up_devices++;
            else if (pg_up_devices)
                pg_up_devices--;
        }
        // A simultaneous two-volume-key combination is never the rescue gesture.
        cancel_delayed_work(&pg_hold_work);
        if (!pg_up_devices && pg_down_devices) {
            pg_key_pressed_at = jiffies;
            mod_delayed_work(system_wq, &pg_hold_work, msecs_to_jiffies(PG_HOLD_MS));
        }
        goto out;
    }
    if (!!value == key->down)
        goto out;
    key->down = !!value;
    if (value) {
        if (!pg_down_devices++) {
            pg_key_pressed_at = jiffies;
            if (!pg_up_devices)
                mod_delayed_work(system_wq, &pg_hold_work, msecs_to_jiffies(PG_HOLD_MS));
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

    if (!test_bit(KEY_VOLUMEDOWN, dev->keybit) && !test_bit(KEY_VOLUMEUP, dev->keybit))
        return -ENODEV;
    key = kzalloc(sizeof(*key), GFP_KERNEL);
    if (!key)
        return -ENOMEM;
    key->handle.dev = dev;
    key->handle.handler = handler;
    key->handle.name = "xec-partition-rescue";
    ret = input_register_handle(&key->handle);
    if (ret)
        goto free;
    ret = input_open_device(&key->handle);
    if (ret)
        goto unregister;
    if (test_bit(KEY_VOLUMEDOWN, dev->keybit))
        atomic_inc(&pg_key_devices);
    if (test_bit(KEY_VOLUMEUP, dev->key))
        pg_key_event(&key->handle, EV_KEY, KEY_VOLUMEUP, 1);
    if (test_bit(KEY_VOLUMEDOWN, dev->key))
        pg_key_event(&key->handle, EV_KEY, KEY_VOLUMEDOWN, 1);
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

    pg_key_event(handle, EV_KEY, KEY_VOLUMEDOWN, 0);
    pg_key_event(handle, EV_KEY, KEY_VOLUMEUP, 0);
    if (test_bit(KEY_VOLUMEDOWN, handle->dev->keybit))
        atomic_dec(&pg_key_devices);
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

int ksu_partition_guard_key_init(void)
{
    int ret;

    INIT_DELAYED_WORK(&pg_hold_work, pg_hold_check);
    INIT_DELAYED_WORK(&pg_window_work, pg_window_close);
    pg_key_window = !READ_ONCE(ksu_boot_completed);
    ret = input_register_handler(&pg_key_handler);
    if (ret) {
        pg_key_window = false;
        return ret;
    }
    pg_key_registered = true;
    schedule_delayed_work(&pg_window_work, msecs_to_jiffies(PG_BOOT_KEY_WINDOW_MS));
    return 0;
}

void ksu_partition_guard_key_exit(void)
{
    cancel_delayed_work_sync(&pg_window_work);
    cancel_delayed_work_sync(&pg_hold_work);
    if (pg_key_registered) {
        input_unregister_handler(&pg_key_handler);
        pg_key_registered = false;
    }
}
