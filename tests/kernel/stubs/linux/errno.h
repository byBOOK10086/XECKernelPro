#ifndef __STUB_LINUX_ERRNO_H
#define __STUB_LINUX_ERRNO_H
/* The real kernel gets these from <linux/errno.h>. On the host, glibc does not
 * pull errno definitions in transitively (MinGW does, through <stdlib.h>), so
 * include the host header first and only fill in the gaps with the asm-generic
 * values. This keeps the stub platform-independent without redefining errno
 * macros that the host libc already owns. */
#include <errno.h>

#ifndef EPERM
#define EPERM 1
#endif
#ifndef ENOENT
#define ENOENT 2
#endif
#ifndef EIO
#define EIO 5
#endif
#ifndef E2BIG
#define E2BIG 7
#endif
#ifndef ENOMEM
#define ENOMEM 12
#endif
#ifndef EACCES
#define EACCES 13
#endif
#ifndef EFAULT
#define EFAULT 14
#endif
#ifndef ENOTBLK
#define ENOTBLK 15
#endif
#ifndef EBUSY
#define EBUSY 16
#endif
#ifndef ENODEV
#define ENODEV 19
#endif
#ifndef ENOTDIR
#define ENOTDIR 20
#endif
#ifndef EINVAL
#define EINVAL 22
#endif
#ifndef EROFS
#define EROFS 30
#endif
#ifndef ENAMETOOLONG
#define ENAMETOOLONG 36
#endif
#ifndef ENOSYS
#define ENOSYS 38
#endif
#ifndef EOVERFLOW
#define EOVERFLOW 75
#endif
#ifndef EOPNOTSUPP
#define EOPNOTSUPP 95
#endif
#endif
