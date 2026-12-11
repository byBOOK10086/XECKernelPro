#ifndef __STUB_LINUX_IOCTL_H
#define __STUB_LINUX_IOCTL_H
#define _IOC_NONE 0u
#define _IOC_WRITE 1u
#define _IOC_READ 2u
/* Linux asm-generic ioctl encoding shared by ARM64 and x86. */
#define _IOC(dir, type, nr, size)                                               \
    (((unsigned int)(dir) << 30) | ((unsigned int)(size) << 16) |                \
     ((unsigned int)(type) << 8) | (unsigned int)(nr))
#define _IOWR(t, n, type) _IOC(_IOC_READ | _IOC_WRITE, t, n, sizeof(type))
#define _IOW(t, n, type) _IOC(_IOC_WRITE, t, n, sizeof(type))
#define _IOR(t, n, type) _IOC(_IOC_READ, t, n, sizeof(type))
#define _IO(t, n) _IOC(_IOC_NONE, t, n, 0)
#endif
