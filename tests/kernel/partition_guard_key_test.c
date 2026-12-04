// Host-side regression test for the volume-down rescue state machine.
//
// The real kernel source is compiled into this translation unit with minimal
// kernel stubs, so the test exercises the shipped functions (pg_key_event,
// pg_key_connect/disconnect, ksu_partition_guard_key_window, pg_hold_check)
// rather than a re-implementation.
#include <assert.h>
#include <stdio.h>
#include <string.h>

#include <linux/atomic.h>
#include <linux/input.h>
#include <linux/jiffies.h>
#include <linux/list.h>
#include <linux/slab.h>
#include <linux/spinlock.h>
#include <linux/workqueue.h>

unsigned long jiffies = 0;
struct workqueue_struct *system_wq = NULL;

static int bypass_calls;

void ksu_partition_guard_physical_bypass(void)
{
    bypass_calls++;
}

#include "../../kernel/feature/partition_guard_key.c"

static struct input_dev test_dev;

static struct pg_key_handle *first_handle(void)
{
    if (pg_key_handles.next == &pg_key_handles) {
        return NULL;
    }
    return list_entry(pg_key_handles.next, struct pg_key_handle, node);
}

static void run_worker(void)
{
    if (pg_hold_work.work.func) {
        pg_hold_work.work.func(&pg_hold_work.work);
    }
}

static void clear_all(void)
{
    while (pg_key_handles.next != &pg_key_handles) {
        struct pg_key_handle *handle = list_entry(pg_key_handles.next, struct pg_key_handle, node);

        pg_key_disconnect(&handle->handle);
    }
    ksu_partition_guard_key_window(false);
    bypass_calls = 0;
    jiffies = 0;
}

static void connect_device(void)
{
    memset(&test_dev, 0, sizeof(test_dev));
    test_dev.keybit[BIT_WORD(KEY_VOLUMEDOWN)] |= BIT_MASK(KEY_VOLUMEDOWN);
    test_dev.keybit[BIT_WORD(KEY_VOLUMEUP)] |= BIT_MASK(KEY_VOLUMEUP);
    pg_key_connect(&pg_key_handler, &test_dev, NULL);
}

// A clean two-second hold triggers the rescue.
static void test_two_second_rescue(void)
{
    struct pg_key_handle *handle;

    clear_all();
    connect_device();
    ksu_partition_guard_key_window(true);
    handle = first_handle();
    assert(handle);
    pg_key_event(&handle->handle, EV_KEY, KEY_VOLUMEDOWN, 1);
    jiffies += msecs_to_jiffies(2100);
    run_worker();
    assert(bypass_calls == 1);
    clear_all();
    printf("PASS two_second_rescue\n");
}

// U4: an input device that disappears while its key is held must not fire the
// rescue on its own, and must not leave a stale down count behind.
static void test_disconnect_while_held(void)
{
    struct pg_key_handle *handle;

    clear_all();
    connect_device();
    ksu_partition_guard_key_window(true);
    handle = first_handle();
    assert(handle);
    pg_key_event(&handle->handle, EV_KEY, KEY_VOLUMEDOWN, 1);
    assert(pg_down_devices == 1);
    pg_key_disconnect(&handle->handle);
    assert(pg_down_devices == 0);
    jiffies += msecs_to_jiffies(2100);
    run_worker();
    assert(bypass_calls == 0);
    clear_all();
    printf("PASS disconnect_while_held\n");
}

// U5: a volume-up key already held when the window opens is physical state and
// must veto the rescue gesture.
static void test_volume_up_held_before_open(void)
{
    struct pg_key_handle *handle;

    clear_all();
    connect_device();
    handle = first_handle();
    assert(handle);
    pg_key_event(&handle->handle, EV_KEY, KEY_VOLUMEUP, 1);
    ksu_partition_guard_key_window(true);
    pg_key_event(&handle->handle, EV_KEY, KEY_VOLUMEDOWN, 1);
    jiffies += msecs_to_jiffies(2100);
    run_worker();
    assert(bypass_calls == 0);
    clear_all();
    printf("PASS volume_up_held_before_open\n");
}

// The documented gesture excludes the two-volume-key combination.
static void test_double_key_not_rescue(void)
{
    struct pg_key_handle *handle;

    clear_all();
    connect_device();
    ksu_partition_guard_key_window(true);
    handle = first_handle();
    assert(handle);
    pg_key_event(&handle->handle, EV_KEY, KEY_VOLUMEUP, 1);
    pg_key_event(&handle->handle, EV_KEY, KEY_VOLUMEDOWN, 1);
    jiffies += msecs_to_jiffies(2100);
    run_worker();
    assert(bypass_calls == 0);
    clear_all();
    printf("PASS double_key_not_rescue\n");
}

// Release while the window is closed, then re-arm: the next fresh hold must work
// (previous review's regression).
static void test_reopen_after_release(void)
{
    struct pg_key_handle *handle;

    clear_all();
    connect_device();
    ksu_partition_guard_key_window(true);
    handle = first_handle();
    assert(handle);
    pg_key_event(&handle->handle, EV_KEY, KEY_VOLUMEDOWN, 1);
    ksu_partition_guard_key_window(false);
    pg_key_event(&handle->handle, EV_KEY, KEY_VOLUMEDOWN, 0);
    ksu_partition_guard_key_window(true);
    pg_key_event(&handle->handle, EV_KEY, KEY_VOLUMEDOWN, 1);
    jiffies += msecs_to_jiffies(2100);
    run_worker();
    assert(bypass_calls == 1);
    clear_all();
    printf("PASS reopen_after_release\n");
}

int main(void)
{
    /* Production calls this from ksu_partition_guard_init(); the test needs the
     * delayed work initialised before driving the state machine. */
    assert(ksu_partition_guard_key_init() == 0);
    test_two_second_rescue();
    test_disconnect_while_held();
    test_volume_up_held_before_open();
    test_double_key_not_rescue();
    test_reopen_after_release();
    ksu_partition_guard_key_exit();
    printf("partition_guard_key_test: all passed\n");
    return 0;
}
