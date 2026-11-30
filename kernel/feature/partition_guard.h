#ifndef __KSU_FEATURE_PARTITION_GUARD_H
#define __KSU_FEATURE_PARTITION_GUARD_H

#include <linux/types.h>
#include <linux/uaccess.h>

int ksu_partition_guard_get(void __user *arg);
int ksu_partition_guard_set(void __user *arg);

void ksu_partition_guard_init(void);
void ksu_partition_guard_exit(void);

bool ksu_partition_guard_active(void);
bool ksu_partition_guard_enabled(void);
struct inode;
int ksu_partition_guard_mapping_hold(struct inode *inode);
bool ksu_partition_guard_files_denied(struct inode *inode, int mask);
bool ksu_partition_guard_files_mapping_denied(struct inode *inode);
bool ksu_partition_guard_files_ioctl_denied(struct inode *inode);
void ksu_partition_guard_physical_bypass(void);
int ksu_partition_guard_files_prepare(const dev_t *devices, u32 count, u64 mask);
void ksu_partition_guard_files_disable(void);
void ksu_partition_guard_files_exit(void);
bool ksu_partition_guard_key_available(void);
int ksu_partition_guard_key_init(void);
void ksu_partition_guard_key_exit(void);

#endif
