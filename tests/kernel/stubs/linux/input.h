#ifndef __STUB_LINUX_INPUT_H
#define __STUB_LINUX_INPUT_H
#include <linux/list.h>

#define EV_KEY 0x01
#define KEY_VOLUMEDOWN 114
#define KEY_VOLUMEUP 115
/* Width of unsigned long on the build host, not a fixed 64: the stubs must work
 * on both LP64 and Windows LLP64 hosts. */
#define BITS_PER_LONG ((int)(sizeof(unsigned long) * 8))
#define BIT_MASK(nr) (1UL << ((nr) % BITS_PER_LONG))
#define BIT_WORD(nr) ((nr) / BITS_PER_LONG)
#define test_bit(nr, addr) (((addr)[BIT_WORD(nr)] >> ((nr) % BITS_PER_LONG)) & 1UL)

#define INPUT_DEVICE_ID_MATCH_EVBIT 0x0001

struct input_dev {
    unsigned long keybit[BIT_WORD(KEY_VOLUMEUP) + 1];
};
struct input_handler;
struct input_handle {
    struct input_dev *dev;
    struct input_handler *handler;
    const char *name;
};
struct input_device_id {
    unsigned long flags;
    unsigned long evbit[BIT_WORD(EV_KEY) + 1];
};
struct input_handler {
    void (*event)(struct input_handle *handle, unsigned int type, unsigned int code, int value);
    int (*connect)(struct input_handler *handler, struct input_dev *dev, const struct input_device_id *id);
    void (*disconnect)(struct input_handle *handle);
    const char *name;
    const struct input_device_id *id_table;
};

/* Test-visible registration state (single translation unit). */
static struct input_handler *pg_test_registered_handler;
static int pg_test_open_handles;

static inline int input_register_handler(struct input_handler *handler)
{
    pg_test_registered_handler = handler;
    return 0;
}

static inline void input_unregister_handler(struct input_handler *handler)
{
    if (pg_test_registered_handler == handler) {
        pg_test_registered_handler = NULL;
    }
}

static inline int input_register_handle(struct input_handle *handle)
{
    return handle->dev && handle->handler ? 0 : -1;
}

static inline void input_unregister_handle(struct input_handle *handle) { (void)handle; }

static inline int input_open_device(struct input_handle *handle)
{
    (void)handle;
    pg_test_open_handles++;
    return 0;
}

static inline void input_close_device(struct input_handle *handle)
{
    (void)handle;
    pg_test_open_handles--;
}
#endif
