/* SPDX-License-Identifier: GPL-2.0 */
/* Host regression for pure stock SELinux context parsing, class mapping and
 * TracerPid field scrubbing. All kernel services are mocked. */
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef uint32_t u32;
typedef uint16_t u16;
typedef uint64_t gfp_t;

#define GFP_KERNEL 0
#define SECSID_NULL 0
#define SECCLASS_NULL 0
#define EINVAL 22
#define ENOMEM 12

struct symtab {
    const char *key;
    u32 value;
    bool attribute;
    bool present;
};
struct user_datum { u32 value; };
struct role_datum { u32 value; };
struct type_datum { u32 value; bool attribute; };
static struct user_datum u_datum = { 1 };
static struct role_datum r_datum = { 2 };
static struct type_datum t_datum = { 10, false };
struct policydb {
    struct symtab p_users, p_roles, p_types;
    bool mls_enabled;
};
struct context {
    u32 user, role, type;
    struct {
        struct { u32 sens; struct { void *node; u32 highbit; } cat; } level[2];
    } range;
    char *str;
    u32 len;
    bool initialized;
};
struct selinux_mapping { u16 value; };
struct selinux_map { struct selinux_mapping *mapping; u16 size; };
struct selinux_policy { struct policydb policydb; struct selinux_map map; };

static struct selinux_mapping stock_mappings[] = {
    { 0 }, { 5 }, { 3 }, { 42 },
};
static struct selinux_policy backup_storage = {
    .map = { .mapping = stock_mappings, .size = 4 },
};
static struct selinux_policy *backup_sepolicy = &backup_storage;

static void context_init(struct context *c) { memset(c, 0, sizeof(*c)); c->initialized = true; }
static void context_destroy(struct context *c) { free(c->str); c->str = NULL; c->initialized = false; }
static void *kmemdup_nul(const char *s, size_t n, gfp_t gfp)
{
    char *p = malloc(n + 1);
    (void)gfp;
    if (!p) return NULL;
    memcpy(p, s, n);
    p[n] = '\0';
    return p;
}
static void kfree(void *p) { free(p); }

static void *symtab_search(struct symtab *s, const char *name)
{
    if (!s->present || strcmp(s->key, name) != 0) return NULL;
    if (s->value == 1) return &u_datum;
    if (s->value == 2) return &r_datum;
    return &t_datum;
}
static int mls_context_to_sid(struct policydb *p, char oldc, char *suffix, struct context *ctx, void *sidtab, u32 def_sid)
{
    (void)p; (void)ctx; (void)sidtab; (void)def_sid;
    if (oldc == ':') {
        if (strcmp(suffix, "s0") != 0) return -EINVAL;
        ctx->range.level[0].sens = 1;
        ctx->range.level[1].sens = 1;
        return 0;
    }
    return oldc == 0 ? -EINVAL : -EINVAL;
}
static bool policydb_context_isvalid(struct policydb *p, struct context *c)
{
    (void)p;
    return c->user == 1 && c->role == 2 && (c->type == 10 || c->type == 11);
}
/* KERNEL_FUNCTIONS */

static struct policydb make_pol(void)
{
    struct policydb p = {0};
    p.p_users = (struct symtab){ .key = "u", .value = 1, .present = true };
    p.p_roles = (struct symtab){ .key = "r", .value = 2, .present = true };
    p.p_types = (struct symtab){ .key = "untrusted_app", .value = 10, .present = true };
    return p;
}

int main(void)
{
    struct policydb pol = make_pol();
    struct context ctx;

    assert(ksu_stock_parse_context(&pol, "u:r:untrusted_app:s0", strlen("u:r:untrusted_app:s0"), &ctx) == 0);
    assert(ctx.user == 1 && ctx.role == 2 && ctx.type == 10);
    context_destroy(&ctx);

    assert(ksu_stock_parse_context(&pol, "u:r:xecpro:s0", strlen("u:r:xecpro:s0"), &ctx) == -EINVAL);
    assert(!ctx.initialized);
    assert(ksu_stock_parse_context(&pol, "u:r:untrusted_app", strlen("u:r:untrusted_app"), &ctx) == -EINVAL);
    assert(!ctx.initialized);
    assert(ksu_stock_parse_context(&pol, "u:r:untrusted_app:s0:c99", strlen("u:r:untrusted_app:s0:c99"), &ctx) == -EINVAL);
    assert(!ctx.initialized);

    /* Non-stock type name is absent from backup symtab even if live policy has it. */
    assert(ksu_stock_parse_context(&pol, "u:object_r:zygisk_file:s0", strlen("u:object_r:zygisk_file:s0"), &ctx) == -EINVAL);
    assert(!ctx.initialized);
    assert(ksu_stock_parse_context(NULL, "u:r:untrusted_app:s0", 19, &ctx) == -EINVAL);

    /* Class map lookup uses mapping[i].value -> index i. */
    assert(ksu_stock_map_class(0) == 0);
    assert(ksu_stock_map_class(5) == 1);
    assert(ksu_stock_map_class(3) == 2);
    assert(ksu_stock_map_class(42) == 3);
    assert(ksu_stock_map_class(99) == 0);

    /* TracerPid scrubbing collapses non-zero digits to a single '0' and reports
     * how many bytes the caller must subtract from seq_file m->count. */
    char s1[] = "Name:\tinit\nState:\tS (sleeping)\nTracerPid:\t12345\nUid:\t0\t0\n";
    size_t n1 = strlen(s1);
    size_t rm1 = ksu_scrub_tracer_pid(s1, n1);
    assert(rm1 == 4);
    s1[n1 - rm1] = '\0';
    assert(strcmp(s1, "Name:\tinit\nState:\tS (sleeping)\nTracerPid:\t0\nUid:\t0\t0\n") == 0);

    char s2[] = "Name:\tinit\nTracerPid:\t0\n";
    assert(ksu_scrub_tracer_pid(s2, strlen(s2)) == 0);
    assert(strcmp(s2, "Name:\tinit\nTracerPid:\t0\n") == 0);

    char s3[] = "Uid:\t0\n";
    assert(ksu_scrub_tracer_pid(s3, strlen(s3)) == 0);
    assert(strcmp(s3, "Uid:\t0\n") == 0);
    assert(ksu_scrub_tracer_pid(NULL, 0) == 0);

    puts("SELinux stock oracle helpers passed");
    return 0;
}
