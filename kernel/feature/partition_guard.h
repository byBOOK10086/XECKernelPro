#ifndef __KSU_FEATURE_PARTITION_GUARD_H
#define __KSU_FEATURE_PARTITION_GUARD_H

#include <linux/types.h>
#include <linux/uaccess.h>

struct inode;

int ksu_partition_guard_get(void __user *arg);
int ksu_partition_guard_set(void __user *arg);
/* Armed state shared with the file layer (partition_guard_files.c). */
bool ksu_partition_guard_enabled(void);

void ksu_partition_guard_init(void);
void ksu_partition_guard_exit(void);

/* Two-second volume-down rescue (partition_guard_key.c). Available only before
 * boot_completed; the guard refuses to arm when no rescue input device exists. */
/* File-content layer (partition_guard_files.c): strict denial policy on the
 * mounted protected filesystems, including metadata and mount operations. */
bool ksu_partition_guard_files_denied(struct inode *inode, int mask);
bool ksu_partition_guard_files_mapping_denied(struct inode *inode);
bool ksu_partition_guard_files_ioctl_denied(struct inode *inode);
int ksu_partition_guard_files_prepare(const dev_t *devices, u32 count, u64 mask, bool strict);
void ksu_partition_guard_files_disable(void);
void ksu_partition_guard_files_exit(void);

bool ksu_partition_guard_key_available(void);
void ksu_partition_guard_key_window(bool open);
int ksu_partition_guard_key_init(void);
void ksu_partition_guard_key_exit(void);
void ksu_partition_guard_physical_bypass(void);

#endif
