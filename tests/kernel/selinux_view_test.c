/* Host regression for the L1 stock-view type predicate. The real handlers are
 * kernel-only; this fixture extracts the pure context scanners from
 * selinux_hide.c and checks the exact type-field boundaries. */
#include <assert.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>

#define KERNEL_SU_DOMAIN "xecpro"
#define KERNEL_SU_FILE "xecpro_file"

/* KERNEL_FUNCTIONS */

static bool ctx(const char *s)
{
    return ksu_context_has_hidden_type(s, strlen(s));
}

int main(void)
{
    assert(ksu_hidden_type("xecpro", 6));
    assert(ksu_hidden_type("xecpro_file", 11));
    assert(ksu_hidden_type("zygisk_file", 11));
    assert(!ksu_hidden_type("xecprox", 7));
    assert(!ksu_hidden_type("system_file", 11));
    assert(!ksu_hidden_type("xecpro", 5));

    assert(ctx("u:r:xecpro:s0"));
    assert(ctx("u:object_r:xecpro_file:s0"));
    assert(ctx("u:object_r:zygisk_file:s0"));
    assert(ctx("u:object_r:zygisk_file:s0:c512,c768"));
    assert(ctx("u:r:xecpro:s0:c512,c768"));
    assert(ctx("u:object_r:xecpro_file:s0:c512,c768"));
    assert(!ctx("u:r:untrusted_app:s0"));
    assert(!ctx("u:object_r:system_file:s0"));
    assert(!ctx("u:r:xecproxy:s0"));
    assert(!ctx("u:object_r:zygisk_file_extra:s0"));
    assert(!ctx("xecpro"));
    assert(!ctx("u:r:foo:xecpro:s0"));

    assert(ksu_buffer_has_hidden_context("u:r:xecpro:s0", strlen("u:r:xecpro:s0")));
    assert(ksu_buffer_has_hidden_context("u:object_r:zygisk_file:s0", strlen("u:object_r:zygisk_file:s0")));
    assert(ksu_buffer_has_hidden_context("u:r:untrusted_app:s0 u:object_r:xecpro_file:s0 file",
                                         strlen("u:r:untrusted_app:s0 u:object_r:xecpro_file:s0 file")));
    assert(ksu_buffer_has_hidden_context("u:r:untrusted_app:s0\n\tu:object_r:xecpro_file:s0",
                                         strlen("u:r:untrusted_app:s0\n\tu:object_r:xecpro_file:s0")));
    assert(!ksu_buffer_has_hidden_context("u:r:untrusted_app:s0 u:object_r:system_file:s0 file",
                                          strlen("u:r:untrusted_app:s0 u:object_r:system_file:s0 file")));
    assert(!ksu_buffer_has_hidden_context("file dir process", strlen("file dir process")));

    puts("SELinux stock-view type predicate passed");
    return 0;
}
