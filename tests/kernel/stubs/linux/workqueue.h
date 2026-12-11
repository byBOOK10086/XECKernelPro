#ifndef __STUB_LINUX_WORKQUEUE_H
#define __STUB_LINUX_WORKQUEUE_H
#include <linux/jiffies.h>

struct work_struct;
typedef void (*work_func_t)(struct work_struct *);
struct work_struct {
    work_func_t func;
};
struct workqueue_struct;
struct delayed_work {
    struct work_struct work;
    unsigned long expires;
    int pending;
};
extern struct workqueue_struct *system_wq;

#define INIT_DELAYED_WORK(_w, _f)                                                                          \
    do {                                                                                                   \
        (_w)->work.func = (_f);                                                                            \
        (_w)->pending = 0;                                                                                 \
        (_w)->expires = 0;                                                                                 \
    } while (0)

static inline int mod_delayed_work(struct workqueue_struct *wq, struct delayed_work *dw, unsigned long delay)
{
    (void)wq;
    dw->pending = 1;
    dw->expires = jiffies + delay;
    return 1;
}

static inline int cancel_delayed_work(struct delayed_work *dw)
{
    int was_pending = dw->pending;

    dw->pending = 0;
    return was_pending;
}

static inline int cancel_delayed_work_sync(struct delayed_work *dw)
{
    return cancel_delayed_work(dw);
}
#endif
