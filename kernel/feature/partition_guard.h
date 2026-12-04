#ifndef __KSU_FEATURE_PARTITION_GUARD_H
#define __KSU_FEATURE_PARTITION_GUARD_H

#include <linux/types.h>
#include <linux/uaccess.h>

int ksu_partition_guard_get(void __user *arg);
int ksu_partition_guard_set(void __user *arg);

void ksu_partition_guard_init(void);
void ksu_partition_guard_exit(void);

/* Two-second volume-down rescue (partition_guard_key.c). Available only before
 * boot_completed; the guard refuses to arm when no rescue input device exists. */
bool ksu_partition_guard_key_available(void);
void ksu_partition_guard_key_window(bool open);
int ksu_partition_guard_key_init(void);
void ksu_partition_guard_key_exit(void);
void ksu_partition_guard_physical_bypass(void);

#endif
