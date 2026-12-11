/* SPDX-License-Identifier: GPL-2.0-only */
#include <assert.h>
#include <errno.h>
#include <stdbool.h>
#include <stdint.h>

#include "kernel/include/uapi/supercall.h"

#define __user
#define READ_ONCE(value) (value)
#define WRITE_ONCE(target, value) ((target) = (value))
#define pr_info(...) ((void)0)
#define pr_warn(...) ((void)0)
#define pr_warn_ratelimited(...) ((void)0)
#define KSU_SUPERKEY_AUTH_OK 0x534b5959
typedef uint64_t u64;

struct file {
    bool authenticated;
};

static bool guard_armed;
static bool key_present;
static bool permitted;
static bool auth_proof_valid;
static int mutations;

static bool ksu_superkey_is_set(void) { return key_present; }
static bool ksu_fd_is_superkey_authed(const struct file *fd) { return fd->authenticated; }
static void ksu_fd_mark_superkey_authed(struct file *fd) { fd->authenticated = true; }
static bool ksu_is_su_session_fd(const struct file *fd) { return false; }
static bool check_permission(void) { return permitted; }
static int authorize(void *arg) { return auth_proof_valid ? KSU_SUPERKEY_AUTH_OK : -EACCES; }
static int mutate(void *arg)
{
    mutations++;
    return 0;
}

static const struct {
    unsigned int cmd;
    int (*handler)(void *);
    bool (*perm_check)(void);
    bool allow_su_session;
} ksu_ioctl_handlers[] = {
    { KSU_IOCTL_SET_APP_PROFILE, mutate, check_permission, false },
    { KSU_IOCTL_SUPERKEY_AUTH, authorize, check_permission, false },
    { 0 },
};

/* KERNEL_FUNCTIONS */

int main(void)
{
    struct file first = { 0 }, second = { 0 };

    assert(superkey_guard_set(1) == -EINVAL);
    assert(!ksu_superkey_guard_armed());
    assert(ksu_supercall_handle_ioctl(&first, KSU_IOCTL_SET_APP_PROFILE, 0) == -EPERM);
    permitted = true;
    assert(ksu_supercall_handle_ioctl(&first, KSU_IOCTL_SET_APP_PROFILE, 0) == 0);

    key_present = true;
    assert(superkey_guard_set(1) == 0);
    assert(ksu_superkey_guard_armed());
    assert(ksu_supercall_handle_ioctl(&first, KSU_IOCTL_SET_APP_PROFILE, 0) == -EACCES);
    assert(ksu_supercall_handle_ioctl(&first, KSU_IOCTL_SUPERKEY_AUTH, 0) == -EACCES);
    assert(!first.authenticated && mutations == 1);

    auth_proof_valid = true;
    assert(ksu_supercall_handle_ioctl(&first, KSU_IOCTL_SUPERKEY_AUTH, 0) == 0);
    assert(ksu_supercall_handle_ioctl(&first, KSU_IOCTL_SET_APP_PROFILE, 0) == 0);
    assert(ksu_supercall_handle_ioctl(&second, KSU_IOCTL_SET_APP_PROFILE, 0) == -EACCES);
    permitted = false;
    assert(ksu_supercall_handle_ioctl(&first, KSU_IOCTL_SET_APP_PROFILE, 0) == -EPERM);
    assert(mutations == 2);

    assert(superkey_guard_set(0) == 0);
    permitted = true;
    assert(ksu_supercall_handle_ioctl(&second, KSU_IOCTL_SET_APP_PROFILE, 0) == 0);
    assert(mutations == 3);
    return 0;
}
