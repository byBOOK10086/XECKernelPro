#ifndef __STUB_LINUX_TYPES_H
#define __STUB_LINUX_TYPES_H
#include <stdbool.h>
typedef unsigned char __u8;
typedef signed char __s8;
typedef unsigned short __u16;
typedef signed short __s16;
typedef unsigned int __u32;
typedef signed int __s32;
typedef unsigned long long __u64;
typedef signed long long __s64;
typedef __u64 __attribute__((aligned(8))) __aligned_u64;
/* Kernel shorthand types used by feature headers. */
typedef unsigned char u8;
typedef unsigned short u16;
typedef unsigned int u32;
typedef unsigned long long u64;
typedef signed int s32;
typedef signed long long s64;
/* glibc guards dev_t with __dev_t_defined; mirror that so both hosts work. */
#ifndef __dev_t_defined
typedef unsigned int dev_t;
#define __dev_t_defined 1
#endif
#ifndef __user
#define __user
#endif
#endif
