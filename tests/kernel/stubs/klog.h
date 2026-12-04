#ifndef __STUB_KLOG_H
#define __STUB_KLOG_H
#include <stdio.h>
#define pr_warn(fmt, ...) fprintf(stderr, "[warn] " fmt, ##__VA_ARGS__)
#define pr_err(fmt, ...) fprintf(stderr, "[err ] " fmt, ##__VA_ARGS__)
#define pr_info(fmt, ...) ((void)0)
#define pr_debug(fmt, ...) ((void)0)
#endif
