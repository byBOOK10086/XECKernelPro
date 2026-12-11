#ifndef __STUB_LINUX_SLAB_H
#define __STUB_LINUX_SLAB_H
#include <stdlib.h>
#define GFP_KERNEL 0
static inline void *kzalloc(unsigned long size, int flags)
{
    (void)flags;
    return calloc(1, size);
}
static inline void kfree(void *p) { free(p); }
#endif
