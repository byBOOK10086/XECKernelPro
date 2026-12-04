#include <stdbool.h>
#include <stddef.h>

#include "../../uapi/supercall.h"

#define PG_ASSERT_FIELD(field, expected)                                       \
  _Static_assert(offsetof(struct ksu_partition_guard_cmd, field) ==            \
                     (expected),                                               \
                 "partition guard UAPI offset drift: " #field)

_Static_assert(KSU_PARTITION_GUARD_VERSION == 1,
               "partition guard UAPI version drift");
_Static_assert(
    KSU_PARTITION_GUARD_KNOWN_MASK == 0xffffULL,
    "all sixteen partition classes (thirteen block classes plus ALL_RAW, "
    "FILES and the BASEBAND preset) must be selected by the known mask");
#define PG_ASSERT_BIT(bit, index)                                              \
  _Static_assert((bit) == (1ULL << (index)), "partition bit drift: " #bit)

PG_ASSERT_BIT(KSU_PARTITION_GUARD_BOOT, 0);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_INIT_BOOT, 1);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_VENDOR_BOOT, 2);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_VENDOR_KERNEL_BOOT, 3);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_DTBO, 4);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_RECOVERY, 5);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_VBMETA, 6);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_VBMETA_SYSTEM, 7);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_VBMETA_VENDOR, 8);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_SYSTEM, 9);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_VENDOR, 10);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_DATA, 11);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_DEV, 12);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_ALL_RAW, 13);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_FILES, 14);
PG_ASSERT_BIT(KSU_PARTITION_GUARD_BASEBAND, 15);

_Static_assert(KSU_PARTITION_GUARD_FLAG_STRICT == 1ULL,
               "strict-mode flag drift");
_Static_assert(KSU_PARTITION_GUARD_KNOWN_FLAGS ==
                   KSU_PARTITION_GUARD_FLAG_STRICT,
               "known flag mask drift");
_Static_assert(KSU_PARTITION_GUARD_DEFAULT_MASK ==
                   KSU_PARTITION_GUARD_KNOWN_MASK,
               "full protection must be the default mask");
_Static_assert(sizeof(struct ksu_partition_guard_cmd) == 72,
               "partition guard UAPI size drift");

PG_ASSERT_FIELD(version, 0);
PG_ASSERT_FIELD(enabled, 4);
PG_ASSERT_FIELD(protected_mask, 8);
PG_ASSERT_FIELD(protected_count, 16);
PG_ASSERT_FIELD(partition_count, 20);
PG_ASSERT_FIELD(matched_count, 24);
PG_ASSERT_FIELD(scan_errors, 28);
PG_ASSERT_FIELD(resolved_count, 32);
PG_ASSERT_FIELD(missing_count, 36);
PG_ASSERT_FIELD(ro_failures, 40);
PG_ASSERT_FIELD(bypassed, 44);
PG_ASSERT_FIELD(matched_mask, 48);
PG_ASSERT_FIELD(reserved, 56);

int main(void) { return 0; }
