/* Host regression for selinuxfs write_op slot patch/restore lifecycle.
 * Reproduces the disable -> enable self-recursion panic caused by restoring
 * into the slot-pointer variable instead of the kernel table entry. */
#include <assert.h>
#define ENOSYS 38
#define ENOENT 2
#define EBUSY 16
#include <stdio.h>
#include <string.h>

#define KSU_PATCH_TEXT_FLUSH_DCACHE 1

typedef ssize_t (*write_op_fn)(void *file, char *buf, size_t size);

static write_op_fn *selinux_write_op;

static int fail_patch;
static int patch_calls;
static void *last_patch_dst;
static size_t last_patch_len;

static int ksu_patch_text(void *dst, void *src, size_t len, int flags)
{
    (void)flags;
    patch_calls++;
    last_patch_dst = dst;
    last_patch_len = len;
    if (fail_patch)
        return -5;
    memcpy(dst, src, len);
    return 0;
}

/* KERNEL_FUNCTIONS */

static ssize_t native_context(void *file, char *buf, size_t size)
{
    (void)file;
    (void)buf;
    return (ssize_t)size + 100;
}

static ssize_t native_access(void *file, char *buf, size_t size)
{
    (void)file;
    (void)buf;
    return (ssize_t)size + 200;
}

static ssize_t my_write_context(void *file, char *buf, size_t size)
{
    (void)file;
    (void)buf;
    return -1;
}

static ssize_t my_write_access(void *file, char *buf, size_t size)
{
    (void)file;
    (void)buf;
    return -2;
}

static write_op_fn *context_write;
static write_op_fn *access_write;
static write_op_fn orig_context_write;
static write_op_fn orig_access_write;

static int enable_one(int ino, write_op_fn handler, write_op_fn **slot_out, write_op_fn *orig_out)
{
    return hide_patch_write_op(ino, handler, slot_out, orig_out);
}

static int disable_one(write_op_fn **slot, write_op_fn *orig)
{
    int ret = hide_restore_write_op(slot, orig);

    if (!ret)
        *orig = NULL;
    return ret;
}

int main(void)
{
    write_op_fn table[8] = {0};

    table[4] = native_context;
    table[5] = native_access;
    selinux_write_op = NULL;
    assert(hide_patch_write_op(4, my_write_context, &context_write, &orig_context_write) == -ENOSYS);

    selinux_write_op = table;
    assert(hide_patch_write_op(3, my_write_context, &context_write, &orig_context_write) == -ENOENT);

    for (int cycle = 0; cycle < 4; cycle++) {
        assert(enable_one(4, my_write_context, &context_write, &orig_context_write) == 0);
        assert(enable_one(5, my_write_access, &access_write, &orig_access_write) == 0);
        assert(table[4] == my_write_context);
        assert(table[5] == my_write_access);
        assert(orig_context_write == native_context);
        assert(orig_access_write == native_access);
        assert(context_write == &table[4]);
        assert(access_write == &table[5]);

        int before_patches = patch_calls;
        assert(enable_one(4, my_write_context, &context_write, &orig_context_write) == 0);
        assert(patch_calls == before_patches);
        assert(orig_context_write == native_context);

        assert(disable_one(&context_write, &orig_context_write) == 0);
        assert(disable_one(&access_write, &orig_access_write) == 0);
        assert(table[4] == native_context);
        assert(table[5] == native_access);
        assert(orig_context_write == NULL);
        assert(orig_access_write == NULL);
        assert(context_write == NULL);
        assert(access_write == NULL);

        before_patches = patch_calls;
        assert(disable_one(&context_write, &orig_context_write) == 0);
        assert(disable_one(&context_write, &orig_context_write) == 0);
        assert(patch_calls == before_patches);
        assert(table[4] == native_context);
    }

    assert(enable_one(4, my_write_context, &context_write, &orig_context_write) == 0);
    fail_patch = 1;
    assert(enable_one(5, my_write_access, &access_write, &orig_access_write) == -5);
    assert(access_write == NULL);
    assert(orig_access_write == NULL);
    fail_patch = 0;
    assert(disable_one(&context_write, &orig_context_write) == 0);
    assert(table[4] == native_context);

    assert(enable_one(4, my_write_context, &context_write, &orig_context_write) == 0);
    fail_patch = 1;
    assert(hide_restore_write_op(&context_write, &orig_context_write) == -5);
    assert(orig_context_write == native_context);
    assert(context_write == &table[4]);
    assert(table[4] == my_write_context);
    fail_patch = 0;
    assert(hide_restore_write_op(&context_write, &orig_context_write) == 0);
    assert(last_patch_dst == (void *)&table[4]);
    assert(last_patch_len == sizeof(write_op_fn));
    assert(table[4] == native_context);

    puts("SELinux write_op patch/restore lifecycle passed");
    return 0;
}
