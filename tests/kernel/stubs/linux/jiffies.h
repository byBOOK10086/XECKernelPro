#ifndef __STUB_LINUX_JIFFIES_H
#define __STUB_LINUX_JIFFIES_H
#define HZ 100
extern unsigned long jiffies;
#define msecs_to_jiffies(ms) ((unsigned long)((ms) * HZ / 1000))
#define time_after_eq(a, b) ((long)((a) - (b)) >= 0)
#endif
