#ifndef __STUB_LINUX_LIST_H
#define __STUB_LINUX_LIST_H
#include <stddef.h>
#include <linux/compiler.h>

struct list_head {
    struct list_head *next;
    struct list_head *prev;
};

#define LIST_HEAD_INIT(name) { &(name), &(name) }
#define LIST_HEAD(name) struct list_head name = LIST_HEAD_INIT(name)

static inline void INIT_LIST_HEAD(struct list_head *list)
{
    list->next = list;
    list->prev = list;
}

static inline void list_add(struct list_head *node, struct list_head *head)
{
    node->next = head->next;
    node->prev = head;
    head->next->prev = node;
    head->next = node;
}

static inline void list_del(struct list_head *node)
{
    node->prev->next = node->next;
    node->next->prev = node->prev;
    node->next = node->prev = node;
}

#define list_entry(ptr, type, member) container_of(ptr, type, member)
#define container_of(ptr, type, member) ((type *)((char *)(ptr) - offsetof(type, member)))
#define list_for_each_entry(pos, head, member)                                                              \
    for (pos = list_entry((head)->next, __typeof__(*pos), member); &pos->member != (head);                  \
         pos = list_entry(pos->member.next, __typeof__(*pos), member))
#endif
