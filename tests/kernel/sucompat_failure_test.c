/*
 * Host regression for the audit R-02 exec-failure handling in
 * kernel/feature/sucompat.c.
 *
 * The real helper functions are extracted from the kernel source. The test
 * verifies:
 *   - credential tracking distinguishes an already-root/no-op escape from a
 *     committed root profile;
 *   - the LKM and SUSFS failure decision only kills after an actual escape;
 *   - the SUSFS task_work safety net kills when the exec never reaches the
 *     post hook and stays quiet after a successful exec (flag cleared).
 *
 * It cannot exercise the real syscall/exec path on the host; the static wiring
 * of the kill calls is checked in scripts/test_kernel_regressions.py.
 */
#include <assert.h>
#include <errno.h>
#include <setjmp.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifndef EAGAIN
#define EAGAIN 11
#endif

struct cred {
    int marker;
};

struct callback_head {
    struct callback_head *next;
    void (*func)(struct callback_head *head);
};

struct ksu_su_escape_work {
    struct callback_head cb;
};

struct ksu_su_escape_state {
    const struct cred *before;
};

struct task_struct {
    unsigned long flags;
};

struct filename;

enum ksu_su_post_exec_action {
    KSU_SU_POST_EXEC_NONE = 0,
    KSU_SU_POST_EXEC_INSTALL_FD,
    KSU_SU_POST_EXEC_KILL,
};

#define container_of(ptr, type, member) ((type *)((char *)(ptr) - offsetof(type, member)))
#define SIGKILL 9
#define TWA_RESUME 1
#define GFP_KERNEL 0
#define TIF_KSU_SU_ESCAPE_PENDING 36
#define PF_EXITING 0x00000004

static struct task_struct fake_current_task;

#define current (&fake_current_task)

static const struct cred cred_app = {1};
static const struct cred cred_root = {2};
static const struct cred *fake_current_cred = &cred_app;
static int put_cred_calls;
static int kfree_calls;
static bool escape_flag;
static int exit_code = -1;
static jmp_buf exit_jmp;
static bool exit_armed;
static int install_fd_calls;

static struct callback_head *queued_work;
static int task_work_fail;

#define current_cred() (fake_current_cred)

static const struct cred *get_cred(const struct cred *cred)
{
    return cred;
}

static void put_cred(const struct cred *cred)
{
    (void)cred;
    put_cred_calls++;
}

static void *kzalloc(size_t size, int flags)
{
    (void)flags;
    return calloc(1, size);
}

static void kfree(const void *ptr)
{
    if (ptr)
        kfree_calls++;
    free((void *)ptr);
}

static int task_work_add(void *task, struct callback_head *work, int mode)
{
    (void)task;
    (void)mode;
    if (task_work_fail)
        return -1;
    queued_work = work;
    return 0;
}

#define test_and_clear_thread_flag(flag)                                                                               \
    ({                                                                                                                 \
        bool _was = escape_flag;                                                                                       \
        (void)(flag);                                                                                                  \
        escape_flag = false;                                                                                           \
        _was;                                                                                                          \
    })

#define set_thread_flag(flag)                                                                                          \
    do {                                                                                                               \
        (void)(flag);                                                                                                  \
        escape_flag = true;                                                                                            \
    } while (0)

#define clear_thread_flag(flag)                                                                                        \
    do {                                                                                                               \
        (void)(flag);                                                                                                  \
        escape_flag = false;                                                                                           \
    } while (0)

static void do_exit(long code)
{
    exit_code = (int)code;
    if (exit_armed)
        longjmp(exit_jmp, 1);
}

static void pr_err(const char *fmt, ...)
{
    (void)fmt;
}

static int ksu_install_su_fd(void)
{
    install_fd_calls++;
    return 42;
}

/* KERNEL_FUNCTIONS */

static void reset_work_state(void)
{
    escape_flag = false;
    queued_work = NULL;
    kfree_calls = 0;
    task_work_fail = 0;
    exit_code = -1;
    exit_armed = false;
    fake_current_task.flags = 0;
    install_fd_calls = 0;
}

static void run_queued_work(void)
{
    struct callback_head *cb = queued_work;

    assert(cb != NULL);
    queued_work = NULL;
    cb->func(cb);
}

int main(void)
{
    /* --- credential tracking: already root / refused escape vs committed --- */
    {
        struct ksu_su_escape_state state;

        fake_current_cred = &cred_app;
        put_cred_calls = 0;
        ksu_su_escape_begin(&state);
        assert(state.before == &cred_app);
        /* euid==0 (already root) or TIF_KSU_DISABLE_ESCAPE_WITH_ROOT: escape
         * returns 0 without changing current->cred. */
        assert(!ksu_su_escape_end(&state));
        assert(put_cred_calls == 1);
        assert(state.before == NULL);
    }
    {
        struct ksu_su_escape_state state;

        fake_current_cred = &cred_app;
        put_cred_calls = 0;
        ksu_su_escape_begin(&state);
        fake_current_cred = &cred_root; /* commit_creds() installed a new cred */
        assert(ksu_su_escape_end(&state));
        assert(put_cred_calls == 1);
        fake_current_cred = &cred_app;
    }

    /* --- decision helpers --- */
    assert(ksu_sucompat_should_kill_on_failed_exec(true));
    assert(!ksu_sucompat_should_kill_on_failed_exec(false));
    assert(ksu_sucompat_post_exec_action(true, -14) == KSU_SU_POST_EXEC_KILL);
    assert(ksu_sucompat_post_exec_action(true, 0) == KSU_SU_POST_EXEC_INSTALL_FD);
    assert(ksu_sucompat_post_exec_action(false, -14) == KSU_SU_POST_EXEC_NONE);
    assert(ksu_sucompat_post_exec_action(false, 0) == KSU_SU_POST_EXEC_INSTALL_FD);

    /* --- SUSFS tracking: successful track queues work + sets flag --- */
    {
        reset_work_state();
        assert(ksu_su_escape_track() == 0);
        assert(escape_flag);
        assert(queued_work != NULL);

        /* Exec failure before the post hook (e.g. bad envp/argv, E2BIG): the
         * task_work runs on syscall exit and must kill before user mode. */
        exit_armed = true;
        if (setjmp(exit_jmp) == 0) {
            run_queued_work();
            assert(0 && "task_work should have killed the task");
        } else {
            assert(exit_code == SIGKILL);
        }
        exit_armed = false;
        assert(!escape_flag);
        assert(kfree_calls == 1);
    }

    /* --- SUSFS tracking: successful exec clears flag; the work self-frees at return-to-user --- */
    {
        reset_work_state();
        assert(ksu_su_escape_track() == 0);
        assert(escape_flag && queued_work != NULL);

        /* Post hook on retval >= 0: test_and_clear_thread_flag + untrack.
         * untrack 不再 task_work_cancel（6.6.87+/5.10.224+ 与旧内核签名不同）：
         * work 留在队列 → 回调看到 PENDING 已清 → 只 kfree、不误杀。 */
        assert(test_and_clear_thread_flag(TIF_KSU_SU_ESCAPE_PENDING));
        ksu_su_escape_untrack();
        assert(!escape_flag);
        assert(queued_work != NULL);
        assert(kfree_calls == 0);
        exit_armed = true;
        if (setjmp(exit_jmp) == 0) {
            run_queued_work();
        } else {
            assert(0 && "cleared flag must not terminate the task");
        }
        exit_armed = false;
        assert(queued_work == NULL);
        assert(kfree_calls == 1);
    }

    /* --- SUSFS tracking: callback with cleared flag (post success race) stays quiet --- */
    {
        struct ksu_su_escape_work *work = calloc(1, sizeof(*work));

        reset_work_state();
        assert(work != NULL);
        work->cb.func = ksu_su_escape_work_fn;
        exit_armed = true;
        if (setjmp(exit_jmp) == 0) {
            work->cb.func(&work->cb);
        } else {
            assert(0 && "cleared flag must not terminate the task");
        }
        exit_armed = false;
        assert(exit_code == -1);
        assert(kfree_calls == 1);
    }

    /* --- SUSFS tracking: a task already PF_EXITING must not recurse into do_exit --- */
    {
        reset_work_state();
        assert(ksu_su_escape_track() == 0);
        fake_current_task.flags = PF_EXITING;
        exit_armed = true;
        if (setjmp(exit_jmp) == 0) {
            run_queued_work();
        } else {
            assert(0 && "PF_EXITING task must not call do_exit recursively");
        }
        exit_armed = false;
        assert(kfree_calls == 1);
    }

    /* --- SUSFS tracking: allocation/queue failure is reported, flag cleared --- */
    {
        reset_work_state();
        task_work_fail = 1;
        assert(ksu_su_escape_track() != 0);
        assert(!escape_flag);
        assert(queued_work == NULL);
        assert(kfree_calls == 1);
    }

    /* --- actual SUSFS post hook: failed exec after escape kills, no fd install --- */
    {
        int retval = -14;

        reset_work_state();
        assert(ksu_su_escape_track() == 0);
        exit_armed = true;
        if (setjmp(exit_jmp) == 0) {
            ksu_handle_post_execveat_sucompat(NULL, NULL, NULL, NULL, NULL, &retval);
            assert(0 && "failed exec after escape must kill the task");
        } else {
            assert(exit_code == SIGKILL);
        }
        exit_armed = false;
        assert(!escape_flag);
        /* untrack 不再 cancel：work 留给返回用户态时自 free。 */
        assert(queued_work != NULL);
        assert(kfree_calls == 0);
        assert(install_fd_calls == 0);
        run_queued_work(); /* 任务退出路径上的 task_work_run：PENDING 已清 → 只 kfree */
        assert(kfree_calls == 1);
        assert(queued_work == NULL);
    }

    /* --- actual SUSFS post hook: successful exec installs fd and clears tracking --- */
    {
        int retval = 0;

        reset_work_state();
        assert(ksu_su_escape_track() == 0);
        assert(ksu_handle_post_execveat_sucompat(NULL, NULL, NULL, NULL, NULL, &retval) == 0);
        assert(exit_code == -1);
        assert(!escape_flag);
        assert(queued_work != NULL);
        assert(kfree_calls == 0);
        assert(install_fd_calls == 1);
        /* 返回用户态：回调看到 PENDING 已清 → 只 kfree。 */
        run_queued_work();
        assert(kfree_calls == 1);
        assert(queued_work == NULL);
    }

    /* --- actual SUSFS post hook: an already-root su had no escape pending --- */
    {
        int retval = -14;

        reset_work_state();
        assert(ksu_handle_post_execveat_sucompat(NULL, NULL, NULL, NULL, NULL, &retval) == 0);
        assert(exit_code == -1);
        assert(install_fd_calls == 0);
    }

    /* --- actual SUSFS post hook: PF_EXITING must not recurse into do_exit --- */
    {
        int retval = -14;

        reset_work_state();
        assert(ksu_su_escape_track() == 0);
        fake_current_task.flags = PF_EXITING;
        exit_armed = true;
        if (setjmp(exit_jmp) == 0) {
            assert(ksu_handle_post_execveat_sucompat(NULL, NULL, NULL, NULL, NULL, &retval) == 0);
        } else {
            assert(0 && "PF_EXITING task must not call do_exit");
        }
        exit_armed = false;
        assert(!escape_flag);
        assert(kfree_calls == 0);
        assert(install_fd_calls == 0);
        run_queued_work(); /* 退出路径：PF_EXITING 早退，只 kfree */
        assert(kfree_calls == 1);
        assert(queued_work == NULL);
    }

    /* --- LKM: post-escape exec failure kills; already-root failure does not --- */
    assert(ksu_sucompat_should_kill_on_failed_exec(true));
    assert(!ksu_sucompat_should_kill_on_failed_exec(false));

    puts("sucompat R-02 escape/failure decision and SUSFS tracking cases passed");
    return 0;
}
