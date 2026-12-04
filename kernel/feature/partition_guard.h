#ifndef __KSU_FEATURE_PARTITION_GUARD_H
#define __KSU_FEATURE_PARTITION_GUARD_H

#include <linux/types.h>
#include <linux/uaccess.h>

int ksu_partition_guard_get(void __user *arg);
int ksu_partition_guard_set(void __user *arg);

void ksu_partition_guard_init(void);
void ksu_partition_guard_exit(void);

#endif
