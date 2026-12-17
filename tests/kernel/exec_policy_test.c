/*
 * Host regression for kernel/policy/exec_policy.c (audit R-01).
 *
 * The real policy functions are extracted from the kernel source by
 * scripts/test_kernel_regressions.py. User pointers are plain host pointers
 * here; Java-style kernel read helpers are stubbed below. This checks
 * authorization semantics (argv grammar, shell metacharacter rejection and
 * whitelist matching), not device behaviour.
 */
#include <assert.h>
#include <errno.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#ifndef EFAULT
#define EFAULT 14
#endif
#ifndef ENAMETOOLONG
#define ENAMETOOLONG 38
#endif
#ifndef E2BIG
#define E2BIG 7
#endif

typedef uint32_t u32;
typedef unsigned int uid_t;
typedef unsigned char u8;

#define __user
#define KSU_EXEC_POLICY_MAX 8
#define KSU_EXEC_POLICY_PATH 96
#define EXEC_POLICY_CMD_MAX 4096
#define EXEC_POLICY_MAX_ARGV 32
#define EXEC_POLICY_DEFAULT_SHELL "/system/bin/sh"
#define likely(x) (x)
#define unlikely(x) (x)

struct rcu_head {
    void *next;
};

struct hlist_node {
    struct hlist_node *next, **pprev;
};

struct exec_policy_entry {
    u32 uid;
    bool restricted;
    u32 count;
    char paths[KSU_EXEC_POLICY_MAX][KSU_EXEC_POLICY_PATH];
};

static struct exec_policy_entry *policy_ht[8];
static int rcu_depth;
static int denied_logs;

#define rcu_read_lock()                                                                                                \
    do {                                                                                                               \
        rcu_depth++;                                                                                                   \
    } while (0)
#define rcu_read_unlock()                                                                                              \
    do {                                                                                                               \
        rcu_depth--;                                                                                                   \
        assert(rcu_depth >= 0);                                                                                        \
    } while (0)

#define hash_for_each_possible_rcu(ht, obj, member, key)                                                               \
    for (int _bkt = 0; _bkt < 8; _bkt++)                                                                               \
        for ((obj) = (ht)[_bkt]; (obj) != NULL; (obj) = NULL)

static void pr_info(const char *fmt, ...)
{
    (void)fmt;
    denied_logs++;
}

#define get_user(dst, ptr)                                                                                             \
    ({                                                                                                                 \
        (dst) = *(ptr);                                                                                                \
        0;                                                                                                             \
    })

static long fixture_strncpy_from_user(char *dst, const char __user *src, long count)
{
    long i;

    for (i = 0; i < count; i++) {
        dst[i] = src[i];
        if (src[i] == '\0')
            return i;
    }
    /* Matches strncpy_from_user(): count is returned when the string does not
     * fit, without a trailing NUL. */
    return count;
}

#define strncpy_from_user fixture_strncpy_from_user

/* KERNEL_FUNCTIONS */

static struct exec_policy_entry fixture_entry;

static void set_policy(uid_t uid, bool restricted, const char *const *rules, u32 count)
{
    u32 i;

    memset(policy_ht, 0, sizeof(policy_ht));
    memset(&fixture_entry, 0, sizeof(fixture_entry));
    if (!restricted || count == 0)
        return;
    fixture_entry.uid = uid;
    fixture_entry.restricted = true;
    fixture_entry.count = count;
    for (i = 0; i < count; i++)
        strncpy(fixture_entry.paths[i], rules[i], KSU_EXEC_POLICY_PATH - 1);
    policy_ht[uid % 8] = &fixture_entry;
}

static bool allowed_for(uid_t uid, const char *const *argv)
{
    return ksu_exec_policy_allows_argv(uid, argv);
}

static void assert_denied(uid_t uid, const char *const *argv)
{
    assert(!allowed_for(uid, argv));
}

static void assert_allowed(uid_t uid, const char *const *argv)
{
    assert(allowed_for(uid, argv));
}

int main(void)
{
    static const char *const pm_rules[] = {"/system/bin/pm"};
    static const char *const bad_commands[] = {
        "/system/bin/pm ; /data/local/tmp/evil", /* semicolon injection */
        "/system/bin/pm | /data/local/tmp/evil", /* pipe */
        "/system/bin/pm && /data/local/tmp/evil",
        "/system/bin/pm & /data/local/tmp/evil",
        "/system/bin/pm $(id)",
        "/system/bin/pm `id`",
        "/system/bin/pm > /data/local/tmp/x",
        "/system/bin/pm < /data/local/tmp/x",
        "/system/bin/pm (id)",
        "/system/bin/pm {id}",
        "/system/bin/pm [a]",
        "/system/bin/pm *",
        "/system/bin/pm ?",
        "/system/bin/pm ~",
        "/system/bin/pm !",
        "/system/bin/pm # comment",
        "/system/bin/pm \\;id",
        "/system/bin/pm\nid",
        "/system/bin/pm\rid",
        "/system/bin/pm\tid",
        " /system/bin/pm", /* leading whitespace */
        "\"/system/bin/pm\" list", /* quoted command word */
        "'/system/bin/pm' list",
        "",
        "; id",
    };
    static const char *const bare_rules[] = {"pm"};
    static const char *const relative_rules[] = {"system/bin/pm"};
    u32 i;

    set_policy(10001, true, pm_rules, 1);

    /* Allowed single command and plain arguments, including quoted args and
     * the safe flags that do not change what xudc executes. */
    {
        const char *const argv[] = {"su", "-c", "/system/bin/pm list packages", NULL};
        assert_allowed(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-c", "/system/bin/pm install '/data/local/tmp/a b.apk'", NULL};
        assert_allowed(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-M", "-c", "/system/bin/pm list", NULL};
        assert_allowed(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-mm", "-c", "/system/bin/pm list", NULL};
        assert_allowed(10001, argv);
    }
    {
        const char *const argv[] = {"su", "--mount-master", "-c", "/system/bin/pm", NULL};
        assert_allowed(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-l", "-c", "/system/bin/pm list", NULL};
        assert_allowed(10001, argv);
    }
    {
        /* -p/--preserve-environment would keep a caller-controlled PATH in the
         * root shell, so it is not a safe flag for restricted uids. */
        const char *const argv[] = {"su", "-p", "-c", "/system/bin/pm list", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {
            "su", "--preserve-environment", "-c", "/system/bin/pm list", NULL};
        assert_denied(10001, argv);
    }
    {
        /* An explicit shell is accepted only when it is xudc's safe default. */
        const char *const argv[] = {"su", "-s", "/system/bin/sh", "-c", "/system/bin/pm list", NULL};
        assert_allowed(10001, argv);
    }
    {
        const char *const argv[] = {"su", "--shell", "/system/bin/sh", "-c", "/system/bin/pm list", NULL};
        assert_allowed(10001, argv);
    }
    {
        const char *const argv[] = {"su", "--shell=/system/bin/sh", "-c", "/system/bin/pm list", NULL};
        assert_allowed(10001, argv);
    }
    {
        /* Trailing argv slots are joined with spaces by xudc. */
        const char *const argv[] = {"su", "-c", "/system/bin/pm", "list", "packages", NULL};
        assert_allowed(10001, argv);
    }

    /* Shell injection via the -c string. */
    for (i = 0; i < sizeof(bad_commands) / sizeof(bad_commands[0]); i++) {
        const char *const argv[] = {"su", "-c", bad_commands[i], NULL};
        assert_denied(10001, argv);
    }

    /* Shell injection via a trailing argv slot that xudc joins into -c. */
    {
        const char *const argv[] = {"su", "-c", "/system/bin/pm", ";", "/data/local/tmp/evil", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-c", "/system/bin/pm", "$(id)", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-c", "/system/bin/pm", "new\nline", NULL};
        assert_denied(10001, argv);
    }

    /* A rule containing '/' is an exact absolute-path match: a different
     * directory (basename confusion) and a bare name must both be denied. */
    {
        const char *const argv[] = {"su", "-c", "/data/local/tmp/pm list", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-c", "pm list", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-c", "/system/bin/pm/../pm list", NULL};
        assert_denied(10001, argv);
    }

    /* A rule without '/' is PATH-style: basename matching only. */
    set_policy(10001, true, bare_rules, 1);
    {
        const char *const argv[] = {"su", "-c", "pm list", NULL};
        assert_allowed(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-c", "/system/bin/pm list", NULL};
        assert_allowed(10001, argv);
    }
    {
        /* Documented PATH limitation: a slashless rule cannot pin a directory,
         * so the basename matches a binary in an attacker-writable directory. */
        const char *const argv[] = {"su", "-c", "/data/local/tmp/pm list", NULL};
        assert_allowed(10001, argv);
    }

    /* A non-absolute rule containing '/' is never matched. */
    set_policy(10001, true, relative_rules, 1);
    {
        const char *const argv[] = {"su", "-c", "system/bin/pm list", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-c", "/system/bin/pm list", NULL};
        assert_denied(10001, argv);
    }

    set_policy(10001, true, pm_rules, 1);

    /* Only the canonical `su [safe flags] -c CMD [args...]` form is accepted.
     * xudc's `-s`/`--shell` and `user executable` forms can run a program that
     * never appears in the -c command, so they are refused outright. */
    {
        const char *const argv[] = {"su", NULL}; /* interactive su */
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-c", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-s", "/system/bin/pm", "0", "/data/local/tmp/evil", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-s", "/data/local/tmp/evil", "-c", "/system/bin/pm", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-s", "/system/bin/pm", "-c", "/system/bin/pm", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "--shell=/system/bin/pm", "-c", "/system/bin/pm", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-Z", "u:r:shell:s0", "-c", "/system/bin/pm", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-g", "1000", "-c", "/system/bin/pm", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "0", "/data/local/tmp/evil", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "/system/bin/pm", "/data/local/tmp/evil", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "-M", "0", "/data/local/tmp/evil", NULL};
        assert_denied(10001, argv);
    }
    {
        /* Only the short -c form is accepted. Without a literal "-c", xudc's
         * first-non-option heuristic treats `--command <cmd> <extra>` as
         * `user executable` and runs <extra> directly. */
        const char *const argv[] = {"su", "--command", "/system/bin/pm", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "--command", "/system/bin/pm", "arg", NULL};
        assert_denied(10001, argv);
    }
    {
        const char *const argv[] = {"su", "--command=/system/bin/pm", "arg", NULL};
        assert_denied(10001, argv);
    }
    {
        /* Options after the command are part of the joined command line and
         * stay arguments of the whitelisted program. */
        const char *const argv[] = {"su", "-c", "/system/bin/pm", "-s", "/data/local/tmp/evil", NULL};
        assert_allowed(10001, argv);
    }

    /* A metacharacter placed beyond the old 96-byte copy must not be hidden by
     * truncation. */
    {
        char long_cmd[512];
        const char *const argv[] = {"su", "-c", long_cmd, NULL};

        memset(long_cmd, 'a', sizeof(long_cmd));
        memcpy(long_cmd, "/system/bin/pm ", 15);
        strcpy(long_cmd + sizeof(long_cmd) - 8, ";evil");
        assert_denied(10001, argv);
    }

    /* A 95-byte token (the longest a rule can hold) still matches across the
     * chunk boundary; a 96-byte token cannot equal any rule. */
    {
        char rule[KSU_EXEC_POLICY_PATH];
        char cmd[KSU_EXEC_POLICY_PATH + 8];
        const char *rules[1] = {rule};
        const char *argv[4];

        memset(rule, 'a', sizeof(rule));
        rule[0] = '/';
        rule[KSU_EXEC_POLICY_PATH - 1] = '\0';
        set_policy(10001, true, rules, 1);
        snprintf(cmd, sizeof(cmd), "%s arg", rule);
        argv[0] = "su";
        argv[1] = "-c";
        argv[2] = cmd;
        argv[3] = NULL;
        assert_allowed(10001, argv);

        /* One byte longer than the rule: rejected as too long, not truncated
         * into a match. */
        memcpy(cmd, rule, KSU_EXEC_POLICY_PATH - 1);
        cmd[KSU_EXEC_POLICY_PATH - 1] = 'a';
        memcpy(cmd + KSU_EXEC_POLICY_PATH, " arg", 5);
        assert_denied(10001, argv);
    }

    /* Overlong command lines are rejected rather than scanned forever. */
    {
        char huge[EXEC_POLICY_CMD_MAX + 64];
        const char *const argv[] = {"su", "-c", huge, NULL};

        memcpy(huge, "/system/bin/pm ", 15);
        memset(huge + 15, 'x', EXEC_POLICY_CMD_MAX);
        huge[15 + EXEC_POLICY_CMD_MAX] = '\0';
        assert_denied(10001, argv);
    }

    /* Too many argv slots: the NULL terminator was never reached, fail closed. */
    {
        const char *argv[40];

        for (i = 0; i < 39; i++)
            argv[i] = "a";
        argv[0] = "su";
        argv[1] = "-c";
        argv[2] = "/system/bin/pm";
        argv[39] = NULL;
        assert_denied(10001, argv);
    }

    /* Unrestricted uids are untouched; restricted detection is per uid. */
    {
        const char *const argv[] = {"su", "-c", "/data/local/tmp/pm list", NULL};
        assert(allowed_for(20002, argv));
        assert(ksu_exec_policy_is_restricted(10001));
        assert(!ksu_exec_policy_is_restricted(20002));
    }

    /* Clearing the policy restores the fail-open "not restricted" behaviour. */
    set_policy(10001, false, pm_rules, 0);
    {
        const char *const argv[] = {"su", "-c", "/data/local/tmp/pm list", NULL};
        assert(!ksu_exec_policy_is_restricted(10001));
        assert(allowed_for(10001, argv));
    }

    assert(rcu_depth == 0);
    puts("Restricted su exec-policy allow/deny cases passed");
    return 0;
}
