/* Host regression for the partition scanner that fills pg_scan_state.
 *
 * A real Android 16 /dev/block exposes more than the old 192-name table held,
 * so these cases pin the current contract: discovered entries are counted
 * independently of selected paths, path capacity fails closed, aliases in
 * different parents survive until dev_t resolution, and every error keeps the
 * first errno while releasing both temporary buffers.
 *
 * The runner (scripts/test_kernel_regressions.py) extracts the functions from
 * kernel/feature/partition_guard.c into the KERNEL_FUNCTIONS marker below.
 */
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <stddef.h>
typedef uint64_t u64;
typedef uint32_t u32;
typedef uint8_t u8;
typedef int64_t loff_t;
#define ARRAY_SIZE(x) (sizeof(x) / sizeof((x)[0]))
#define container_of(ptr, type, member) ((type *)((char *)(ptr) - offsetof(type, member)))
#define GFP_KERNEL 0
#define O_RDONLY 0
#define O_NOFOLLOW 0
#define O_NOATIME 0
#define O_DIRECTORY 0
#define DT_UNKNOWN 0
#define DT_DIR 4
#define DT_BLK 6
#define DT_LNK 10
#define IS_ERR(p) ((uintptr_t)(p) > (uintptr_t)-4096)
#define PTR_ERR(p) ((int)(intptr_t)(p))
/* android16-6.12 (the KMI this guard ships for) uses the bool filldir actor.
 * The int variant is covered by the standalone harness under _scratch. */
#if defined(TEST_OLD_FILLDIR)
#define PG_FILLDIR_RETURN int
#define PG_FILLDIR_CONTINUE 0
#else
#define PG_FILLDIR_RETURN bool
#define PG_FILLDIR_CONTINUE true
#endif
struct dir_context {
    PG_FILLDIR_RETURN (*actor)(struct dir_context *, const char *, int, loff_t, u64, unsigned int);
};
struct file { int unused; };
struct ksu_partition_guard_cmd { u32 partition_count, matched_count, scan_errors; u64 matched_mask; };
static bool fail_alloc;
static unsigned alloc_live, close_count;
static int open_error, iterate_error;
static struct file mock_file;
static void *kvzalloc(size_t size, int flags) {
    if (fail_alloc) return NULL;
    void *p = calloc(1, size); if (p) alloc_live++;
    return p;
}
static void kvfree(void *p) { if (p) { assert(alloc_live); alloc_live--; free(p); } }
static long strscpy(char *dst, const char *src, size_t cap) {
    size_t length = strlen(src); if (!cap) return -1;
    size_t take = length < cap - 1 ? length : cap - 1;
    memcpy(dst, src, take); dst[take] = 0;
    return length < cap ? (long)length : -1;
}
static struct file *ksu_filp_open_nonotify(const char *path, int flags) {
    return open_error ? (struct file *)(intptr_t)open_error : &mock_file;
}
static int iterate_dir(struct file *f, struct dir_context *ctx) { return iterate_error; }
static void filp_close(struct file *f, void *unused) { close_count++; }
#define PG_MAX_DEPTH 8
#define PG_MAX_DIRS 128
#define PG_NAME_LEN 256
#define PG_SCAN_PATH_LEN 512
#define PG_MAX_PATHS 512
#define PG_PATH_LEN 512
#define KSU_PARTITION_GUARD_BOOT (1ULL << 0)
#define KSU_PARTITION_GUARD_INIT_BOOT (1ULL << 1)
#define KSU_PARTITION_GUARD_VENDOR_BOOT (1ULL << 2)
#define KSU_PARTITION_GUARD_VENDOR_KERNEL_BOOT (1ULL << 3)
#define KSU_PARTITION_GUARD_DTBO (1ULL << 4)
#define KSU_PARTITION_GUARD_RECOVERY (1ULL << 5)
#define KSU_PARTITION_GUARD_VBMETA (1ULL << 6)
#define KSU_PARTITION_GUARD_VBMETA_SYSTEM (1ULL << 7)
#define KSU_PARTITION_GUARD_VBMETA_VENDOR (1ULL << 8)
#define KSU_PARTITION_GUARD_SYSTEM (1ULL << 9)
#define KSU_PARTITION_GUARD_VENDOR (1ULL << 10)
#define KSU_PARTITION_GUARD_DATA (1ULL << 11)
#define KSU_PARTITION_GUARD_DEV (1ULL << 12)
#define KSU_PARTITION_GUARD_ALL_RAW (1ULL << 13)
#define KSU_PARTITION_GUARD_FILES (1ULL << 14)
struct pg_partition_def {
    const char *name;
    u64 bit;
};

static const struct pg_partition_def pg_partitions[] = {
    { "boot", KSU_PARTITION_GUARD_BOOT },
    { "init_boot", KSU_PARTITION_GUARD_INIT_BOOT },
    { "vendor_boot", KSU_PARTITION_GUARD_VENDOR_BOOT },
    { "vendor_kernel_boot", KSU_PARTITION_GUARD_VENDOR_KERNEL_BOOT },
    { "dtbo", KSU_PARTITION_GUARD_DTBO },
    { "recovery", KSU_PARTITION_GUARD_RECOVERY },
    { "vbmeta", KSU_PARTITION_GUARD_VBMETA },
    { "vbmeta_system", KSU_PARTITION_GUARD_VBMETA_SYSTEM },
    { "vbmeta_vendor", KSU_PARTITION_GUARD_VBMETA_VENDOR },
    { "system", KSU_PARTITION_GUARD_SYSTEM },
    { "vendor", KSU_PARTITION_GUARD_VENDOR },
    { "data", KSU_PARTITION_GUARD_DATA },
    { "userdata", KSU_PARTITION_GUARD_DATA },
    { "dev", KSU_PARTITION_GUARD_DEV },
};

struct pg_scan_state {
    char pending[PG_MAX_DIRS][PG_SCAN_PATH_LEN];
    u8 pending_depth[PG_MAX_DIRS];
    u32 pending_count;
    char selected_paths[PG_MAX_PATHS][PG_PATH_LEN];
    u64 selected_masks[PG_MAX_PATHS];
    u32 partition_count;
    u32 matched_count;
    u32 scan_errors;
    int first_error;
    u64 protected_mask;
    u64 matched_mask;
};

struct pg_dir_context {
    struct dir_context ctx;
    struct pg_scan_state *state;
    const char *path;
    u32 depth;
    bool names_dir;
};

/* KERNEL_FUNCTIONS */

static void reset(struct pg_scan_state *s, u64 mask) { memset(s, 0, sizeof(*s)); s->protected_mask = mask; }
int main(void) {
    struct pg_scan_state *s = calloc(1, sizeof(*s)); assert(s);
    reset(s, KSU_PARTITION_GUARD_ALL_RAW);
    for (unsigned i = 0; i < 222; i++) {
        char name[24]; snprintf(name, sizeof(name), "part_%03u", i);
        pg_record_name(s, "/dev/block/by-name", name, (int)strlen(name));
    }
    const char *long_names[] = {"com.android.configinfrastructure", "com.android.ondevicepersonalization"};
    for (unsigned i = 0; i < ARRAY_SIZE(long_names); i++)
        pg_record_name(s, "/dev/block/mapper", long_names[i], (int)strlen(long_names[i]));
    assert(s->matched_count == 224 && !s->scan_errors);
    puts("PASS: 222 names and both reported long mapper names");

    reset(s, KSU_PARTITION_GUARD_ALL_RAW);
    for (unsigned i = 0; i <= PG_MAX_PATHS; i++) {
        char name[24]; snprintf(name, sizeof(name), "part_%03u", i);
        pg_record_name(s, "/dev/block/by-name", name, (int)strlen(name));
        if (i == PG_MAX_PATHS - 1) assert(s->matched_count == PG_MAX_PATHS && !s->scan_errors);
    }
    assert(s->matched_count == PG_MAX_PATHS && s->scan_errors == 1 && s->first_error == -EOVERFLOW);
    puts("PASS: 512 candidates accepted; 513th fails closed");

    reset(s, KSU_PARTITION_GUARD_BOOT);
    for (unsigned i = 0; i < 1000; i++) pg_record_name(s, "/dev/block/mapper", long_names[1], (int)strlen(long_names[1]));
    pg_record_name(s, "/dev/block/by-name", "boot_a", 6);
    assert(s->matched_count == 1 && !s->scan_errors);
    puts("PASS: unselected names do not consume selected capacity");

    reset(s, KSU_PARTITION_GUARD_ALL_RAW);
    pg_record_name(s, "/dev/block/by-name", "boot_a", 6);
    pg_record_name(s, "/dev/block/by-name", "boot_a", 6);
    pg_record_name(s, "/dev/block/platform/different/by-name", "boot_a", 6);
    assert(s->matched_count == 2 && !s->scan_errors);
    puts("PASS: identical paths merge; different parents preserved for dev_t resolution");

    char name[300]; memset(name, 'n', sizeof(name));
    reset(s, KSU_PARTITION_GUARD_ALL_RAW);
    pg_record_name(s, "/dev/block/mapper", name, 255);
    assert(s->matched_count == 1 && !s->scan_errors);
    pg_record_name(s, "/dev/block/mapper", name, 256);
    assert(s->first_error == -ENAMETOOLONG && s->scan_errors == 1);
    char parent[PG_PATH_LEN]; memset(parent, 'p', sizeof(parent) - 1); parent[sizeof(parent) - 1] = 0;
    pg_record_name(s, parent, "boot", 4);
    assert(s->first_error == -ENAMETOOLONG && s->scan_errors == 2);
    puts("PASS: NAME_MAX accepted; excessive name/path lengths fail closed");

    reset(s, KSU_PARTITION_GUARD_ALL_RAW);
    struct pg_dir_context ctx = {.ctx.actor = pg_actor, .state = s, .path = "/dev/block/mapper", .names_dir = true};
    assert(pg_actor(&ctx.ctx, ".", 1, 0, 0, DT_DIR) == PG_FILLDIR_CONTINUE);
    assert(pg_actor(&ctx.ctx, "by-uuid", 7, 0, 0, DT_DIR) == PG_FILLDIR_CONTINUE);
    assert(!s->matched_count && !s->scan_errors);
    assert(pg_actor(&ctx.ctx, "boot", 4, 0, 0, DT_UNKNOWN) == PG_FILLDIR_CONTINUE);
    assert(s->matched_count == 1);
    ctx.names_dir = false; ctx.depth = PG_MAX_DEPTH;
    assert(pg_actor(&ctx.ctx, "deeper", 6, 0, 0, DT_DIR) == PG_FILLDIR_CONTINUE);
    assert(s->first_error == -EOVERFLOW);
    reset(s, KSU_PARTITION_GUARD_ALL_RAW); s->pending_count = PG_MAX_DIRS;
    pg_enqueue_dir(s, "/dev/block", 1, "x", 1);
    assert(s->first_error == -EOVERFLOW);
    puts("PASS: mapper directories skipped; unknown entries retained; traversal bounds fail closed");

    struct ksu_partition_guard_cmd cmd = {0};
    char (*paths)[PG_PATH_LEN] = calloc(PG_MAX_PATHS, PG_PATH_LEN);
    u64 *masks = calloc(PG_MAX_PATHS, sizeof(*masks)); assert(paths && masks);
    fail_alloc = true;
    assert(pg_collect_stats(KSU_PARTITION_GUARD_ALL_RAW, &cmd, paths, masks) == -ENOMEM && !alloc_live);
    fail_alloc = false; open_error = -EACCES;
    assert(pg_collect_stats(KSU_PARTITION_GUARD_ALL_RAW, &cmd, paths, masks) == -EACCES && !alloc_live && cmd.scan_errors == 1);
    assert(pg_collect_stats(KSU_PARTITION_GUARD_ALL_RAW, &cmd, NULL, NULL) == 0 && !alloc_live && cmd.scan_errors == 1);
    open_error = 0; iterate_error = -EIO;
    assert(pg_collect_stats(KSU_PARTITION_GUARD_ALL_RAW, &cmd, paths, masks) == -EIO && !alloc_live);
    assert(close_count == 1);
    iterate_error = 0;
    assert(pg_collect_stats(KSU_PARTITION_GUARD_ALL_RAW, &cmd, paths, masks) == 0 && !alloc_live && !cmd.scan_errors);
    puts("PASS: allocation, open and iterate failures preserve errno and free buffers");
    free(masks); free(paths); free(s);
    return 0;
}
