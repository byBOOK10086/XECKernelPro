// SPDX-License-Identifier: GPL-2.0-only
/*
 * XECKernelPro extension: capability-level restricted su authorization.
 *
 * Storage: a hash table keyed by uid, guarded by a mutex for writers and
 * RCU for readers (the exec path). Entries are replaced wholesale by
 * KSU_IOCTL_SET_EXEC_POLICY; count == 0 or restricted == 0 removes the uid.
 */
#include "exec_policy.h"

#include <linux/hashtable.h>
#include <linux/mm.h>
#include <linux/mutex.h>
#include <linux/rcupdate.h>
#include <linux/slab.h>
#include <linux/string.h>
#include <linux/uaccess.h>

#include "klog.h" // IWYU pragma: keep

#define POLICY_BUCKETS 8
/* A restricted su invocation only needs a short command line; bound the scan
 * so a caller cannot make the kernel walk an arbitrarily large user buffer. */
#define EXEC_POLICY_CMD_MAX 4096
/* argv[0] + flags + "-c" + command + args; xudc joins trailing slots. */
#define EXEC_POLICY_MAX_ARGV 32
/* xudc's default shell (su.rs); an explicit -s/--shell is accepted only when
 * it names this exact path, so the caller cannot swap in another executable. */
#define EXEC_POLICY_DEFAULT_SHELL "/system/bin/sh"

struct exec_policy_entry {
    u32 uid;
    bool restricted;
    u32 count;
    char paths[KSU_EXEC_POLICY_MAX][KSU_EXEC_POLICY_PATH];
    struct hlist_node node;
    struct rcu_head rcu;
};

static DEFINE_HASHTABLE(policy_ht, POLICY_BUCKETS);
static DEFINE_MUTEX(policy_lock);

/* fortify-proof fixed-array copy: member-array memcpy trips the field-
 * granularity __write/__read_overflow checks in 6.1+ fortify-string.h
 * (-Werror); a byte loop lowers to the same copy without the fortified
 * call. */
static inline void copy_path_row(u8 *dst, const u8 *src)
{
    u32 j;
    for (j = 0; j < KSU_EXEC_POLICY_PATH; j++)
        dst[j] = src[j];
}

static struct exec_policy_entry *lookup_entry(uid_t uid)
{
    struct exec_policy_entry *entry;
    hash_for_each_possible_rcu (policy_ht, entry, node, uid) {
        if (entry->uid == uid)
            return entry;
    }
    return NULL;
}

bool ksu_exec_policy_is_restricted(uid_t uid)
{
    bool restricted = false;
    rcu_read_lock();
    struct exec_policy_entry *entry = lookup_entry(uid);
    if (entry && entry->restricted && entry->count > 0)
        restricted = true;
    rcu_read_unlock();
    return restricted;
}

/*
 * The restricted uid's su is turned into `xudc` by sucompat, and xudc runs
 * `sh -c <command>` for the `-c` form. Matching only the first token is not
 * enough: bytes after that token are still parsed by the shell, and xudc's
 * other argv forms (especially `-s <shell> user <executable>`, where the
 * executable comes from a later slot) let the caller choose the program
 * without ever putting it in the -c string. The policy below therefore:
 *   - accepts only `su [safe flags] -c <command> [args...]` for restricted
 *     uids and rejects every other option or non-option argument before the
 *     command (fail closed). An explicit `-s`/`--shell` is allowed only for
 *     xudc's default `/system/bin/sh`; another shell, `-Z`/`--context`,
 *     `-g`/`-G`/`--group`, or the `su user executable` form is refused.
 *     Only the short `-c` form is accepted: xudc has
 *     no `-c` option marker for `--command`, so its first-non-option
 *     heuristic treats `--command <cmd> <extra>` as `user executable` and
 *     runs <extra> directly;
 *   - validates the entire command (and every trailing argv slot xudc joins
 *     with spaces) as shell-inert before matching;
 *   - requires a byte-exact absolute path for rules containing '/', and uses
 *     basename (PATH-style) matching only for rules without '/'.
 */

/* Shell metacharacters and control bytes that /system/bin/sh would act on.
 * Quotes are deliberately allowed: with separators, expansions, redirection,
 * globbing, escapes and control characters gone, quotes can only group
 * arguments. A quoted command token no longer equals the rule, so it fails
 * closed instead of bypassing the check. */
static bool cmd_char_is_forbidden(unsigned char c)
{
    if (c < 0x20 || c == 0x7f)
        return true;
    switch (c) {
    case ';':
    case '|':
    case '&':
    case '$':
    case '`':
    case '(':
    case ')':
    case '<':
    case '>':
    case '{':
    case '}':
    case '[':
    case ']':
    case '*':
    case '?':
    case '~':
    case '!':
    case '#':
    case '\\':
        return true;
    default:
        return false;
    }
}

/* Copy a NUL-terminated user string, rejecting truncation: a cut-off option
 * could compare differently here than the full string xudc parses. */
static int copy_arg_exact(const char __user *src, char *dst, u32 size)
{
    long n = strncpy_from_user(dst, src, size);

    if (n < 0)
        return -EFAULT;
    if (n >= size)
        return -ENAMETOOLONG;
    return 0;
}

/*
 * Scan one argv string. When @token is not NULL it extracts the first
 * whitespace-separated token (the command basename/path used for matching).
 *
 * The copy is chunked and bounded instead of truncating into the 96-byte rule
 * buffer: a metacharacter placed past a silent truncation point would still be
 * parsed by the shell while the kernel saw a clean prefix.
 */
static int scan_command_arg(const char __user *src, char *token, u32 token_size)
{
    char chunk[KSU_EXEC_POLICY_PATH];
    const char __user *p = src;
    u32 total = 0;
    u32 token_len = 0;
    bool token_done = false;
    bool terminated = false;

    while (total < EXEC_POLICY_CMD_MAX) {
        long n = strncpy_from_user(chunk, p, sizeof(chunk));
        long i;

        if (n < 0)
            return -EFAULT;
        if (n == 0) {
            terminated = true;
            break;
        }
        for (i = 0; i < n; i++) {
            unsigned char c = chunk[i];

            if (cmd_char_is_forbidden(c))
                return -EINVAL;
            if (!token || token_done)
                continue;
            if (c == ' ') {
                /* Leading or all-whitespace command: the shell would ignore
                 * it, while a naive trim would let it denote another token. */
                if (token_len == 0)
                    return -EINVAL;
                token_done = true;
                continue;
            }
            if (c == '\'' || c == '"') {
                /* A quoted command word is unquoted by the shell before exec;
                 * fail closed instead of comparing the quoted text to a rule. */
                return -EINVAL;
            }
            if (token_len + 1 >= token_size)
                return -ENAMETOOLONG;
            token[token_len++] = c;
        }
        total += n;
        if (n < (long)sizeof(chunk)) {
            terminated = true;
            break;
        }
        p += n;
    }
    if (!terminated)
        return -E2BIG;
    if (token) {
        if (token_len == 0)
            return -EINVAL;
        token[token_len] = '\0';
    }
    return 0;
}

/* Flags that do not alter which program xudc executes or under which identity
 * / SELinux context it runs. Non-default -s/--shell and -Z/--context are
 * rejected: `su -s /allowed/cmd 0 /data/local/tmp/evil` executes evil directly
 * with the whitelisted path appearing only in the shell option.
 *
 * -p/--preserve-environment is deliberately NOT safe: it would keep the
 * caller's environment (including a caller-controlled PATH) in the root
 * shell, so a basename rule could resolve to a different binary. su.rs now
 * clears the environment and sets a fixed minimal PATH by default. */
static bool exec_policy_flag_is_safe(const char *arg)
{
    static const char *const safe_flags[] = {
        "-M", "--mount-master", "-mm", "-l", "--login", "-W", "--no-wrapper",
        "--ksu-no-new-privs",
    };
    u32 i;

    for (i = 0; i < sizeof(safe_flags) / sizeof(safe_flags[0]); i++) {
        if (!strcmp(arg, safe_flags[i]))
            return true;
    }
    return false;
}

/*
 * Whitelist matching for the first command token.
 *  - A rule containing '/' must be an absolute path and the token must be
 *    byte-identical: no basename fallback, no relative path, no normalisation.
 *  - A rule without '/' is a PATH-style name: the token's basename must match.
 *    su.rs runs the shell with a fixed minimal PATH (not the caller's), but a
 *    basename rule still does not pin a directory, so absolute-path rules are
 *    preferred.
 */
static bool token_matches(const char *cmd, const char *rule)
{
    const char *base;

    if (!cmd[0] || !rule[0])
        return false;
    if (strchr(rule, '/')) {
        if (rule[0] != '/')
            return false;
        return !strcmp(cmd, rule);
    }
    base = strrchr(cmd, '/');
    base = base ? base + 1 : cmd;
    return !strcmp(base, rule);
}

bool ksu_exec_policy_allows_argv(uid_t uid, const char __user *const __user *argv_user)
{
    char command[KSU_EXEC_POLICY_PATH];
    char arg[KSU_EXEC_POLICY_PATH];
    struct exec_policy_entry *entry;
    bool restricted;
    bool allowed = false;
    bool have_command = false;
    bool argv_terminated = false;
    int i;

    if (!argv_user)
        return false;

    /*
     * Phase A: under RCU, snapshot only whether this uid is restricted. The
     * argv walk further down copies from user memory, and a page fault there
     * can sleep -- illegal inside an RCU read-side critical section (RCU
     * stall on non-preemptible RCU, which is what GKI android12-5.10 builds).
     * Keep this section free of anything that may fault or block.
     */
    rcu_read_lock();
    entry = lookup_entry(uid);
    restricted = entry && entry->restricted && entry->count > 0;
    rcu_read_unlock();

    // Not restricted at all: caller should not have asked.
    if (!restricted)
        return true;

    /*
     * Phase B, with no lock held: parse the canonical xudc invocation shape.
     * Only safe flags may precede "-c"; the next slot is the command string,
     * and any trailing slots are joined by xudc with spaces into that same
     * shell command line, so each of them is charset-checked too. No command
     * (interactive su, other forms) or any read/parse error => denied.
     */
    command[0] = '\0';
    {
        const char __user *slot;

        /* argv[0] is only the program name for xudc, but it must exist. */
        if (get_user(slot, argv_user) || !slot)
            goto phase_c;
    }

    for (i = 1; i < EXEC_POLICY_MAX_ARGV; i++) {
        const char __user *slot;

        if (get_user(slot, argv_user + i)) {
            command[0] = '\0';
            break;
        }
        if (!slot) {
            argv_terminated = true;
            break;
        }
        if (have_command) {
            if (scan_command_arg(slot, NULL, 0)) {
                have_command = false;
                command[0] = '\0';
                break;
            }
            continue;
        }
        if (copy_arg_exact(slot, arg, sizeof(arg))) {
            command[0] = '\0';
            break;
        }
        if (!strcmp(arg, "-c")) {
            i++;
            if (i >= EXEC_POLICY_MAX_ARGV || get_user(slot, argv_user + i) || !slot) {
                command[0] = '\0';
                break;
            }
            if (scan_command_arg(slot, command, sizeof(command))) {
                command[0] = '\0';
                break;
            }
            have_command = true;
            continue;
        }
        if (!strcmp(arg, "-s") || !strcmp(arg, "--shell")) {
            i++;
            if (i >= EXEC_POLICY_MAX_ARGV || get_user(slot, argv_user + i) || !slot) {
                command[0] = '\0';
                break;
            }
            if (copy_arg_exact(slot, arg, sizeof(arg)) || strcmp(arg, EXEC_POLICY_DEFAULT_SHELL)) {
                command[0] = '\0';
                break;
            }
            continue;
        }
        if (!strcmp(arg, "--shell=" EXEC_POLICY_DEFAULT_SHELL))
            continue;
        if (arg[0] == '-' && exec_policy_flag_is_safe(arg))
            continue;
        /* Unknown option, or a non-option before the command (e.g. the
         * `su user executable` form whose argv[1] is not what runs). */
        command[0] = '\0';
        break;
    }
    if (!have_command || !argv_terminated) {
        have_command = false;
        command[0] = '\0';
    }

    /*
     * Phase C: the entry may have been replaced while phase B slept, so look
     * the uid up again and decide against the current policy. A uid that is
     * no longer restricted is allowed, mirroring the phase A early return.
     */
phase_c:
    rcu_read_lock();
    entry = lookup_entry(uid);
    if (!entry || !entry->restricted || entry->count == 0) {
        rcu_read_unlock();
        return true;
    }
    if (command[0]) {
        u32 k;
        for (k = 0; k < entry->count && k < KSU_EXEC_POLICY_MAX; k++) {
            if (token_matches(command, entry->paths[k])) {
                allowed = true;
                break;
            }
        }
    }

    if (!allowed)
        pr_info("exec_policy: uid %u denied command '%s'\n", uid, command);
    rcu_read_unlock();
    return allowed;
}

static void free_entry_rcu(struct rcu_head *rcu)
{
    struct exec_policy_entry *entry =
        container_of(rcu, struct exec_policy_entry, rcu);
    kfree(entry);
}

int ksu_exec_policy_set(const void __user *arg)
{
    struct ksu_exec_policy_cmd cmd;
    struct exec_policy_entry *entry = NULL, *old;
    u32 i;

    if (copy_from_user(&cmd, arg, sizeof(cmd)))
        return -EFAULT;

    // Validate strings are NUL terminated.
    for (i = 0; i < cmd.count && i < KSU_EXEC_POLICY_MAX; i++) {
        bool terminated = false;
        u32 j;
        for (j = 0; j < KSU_EXEC_POLICY_PATH; j++) {
            if (cmd.paths[i][j] == '\0') {
                terminated = true;
                break;
            }
        }
        if (!terminated)
            return -EINVAL;
    }
    if (cmd.count > KSU_EXEC_POLICY_MAX)
        return -EINVAL;

    /*
     * Allocate the replacement before touching the hash table. The old entry
     * must stay linked until the new one is ready: unlinking it first would
     * fail open, because an allocation failure would leave the uid with no
     * entry at all -- which readers treat as "unrestricted".
     */
    if (cmd.restricted && cmd.count > 0) {
        entry = kzalloc(sizeof(*entry), GFP_KERNEL);
        if (!entry)
            return -ENOMEM;
        entry->uid = cmd.uid;
        entry->restricted = true;
        entry->count = cmd.count;
        for (i = 0; i < cmd.count; i++)
            copy_path_row((u8 *)entry->paths[i], cmd.paths[i]);
    }

    mutex_lock(&policy_lock);
    old = lookup_entry(cmd.uid);
    if (old && entry) {
        /*
         * 2026-11-13 (audit F03): replace in place. De-linking first and
         * inserting afterwards publishes a window in which the uid has no
         * entry at all, and the lookup path interprets "no entry" as
         * "unrestricted" -- so a concurrent su request could pass a command
         * that is on neither the old nor the new list. hlist_replace_rcu keeps
         * exactly one version visible at every instant.
         */
        hlist_replace_rcu(&old->node, &entry->node);
        call_rcu(&old->rcu, free_entry_rcu);
        pr_info("exec_policy: uid %u restricted to %u command(s) (replaced)\n", cmd.uid, cmd.count);
    } else if (old) {
        hash_del_rcu(&old->node);
        call_rcu(&old->rcu, free_entry_rcu);
        pr_info("exec_policy: uid %u unrestricted\n", cmd.uid);
    } else if (entry) {
        hash_add_rcu(policy_ht, &entry->node, cmd.uid);
        pr_info("exec_policy: uid %u restricted to %u command(s)\n", cmd.uid, cmd.count);
    } else {
        pr_info("exec_policy: uid %u unrestricted (no entry)\n", cmd.uid);
    }
    mutex_unlock(&policy_lock);
    return 0;
}

int ksu_exec_policy_get(void __user *arg)
{
    struct ksu_exec_policy_cmd cmd;
    struct exec_policy_entry *entry;
    u32 i;

    if (copy_from_user(&cmd, arg, sizeof(cmd)))
        return -EFAULT;

    memset(cmd.paths, 0, sizeof(cmd.paths));
    cmd.restricted = 0;
    cmd.count = 0;

    rcu_read_lock();
    entry = lookup_entry(cmd.uid);
    if (entry) {
        cmd.restricted = entry->restricted;
        cmd.count = entry->count;
        // 字节循环（copy_path_row）：memcpy 成员数组在 6.1+ fortify 下触发
        // __write/__read_overflow_field（-Werror）。
        for (i = 0; i < KSU_EXEC_POLICY_MAX; i++)
            copy_path_row(cmd.paths[i], (const u8 *)entry->paths[i]);
    }
    rcu_read_unlock();

    if (copy_to_user(arg, &cmd, sizeof(cmd)))
        return -EFAULT;
    return 0;
}

void ksu_exec_policy_exit(void)
{
    struct exec_policy_entry *entry;
    struct hlist_node *tmp;
    int bkt;

    mutex_lock(&policy_lock);
    hash_for_each_safe (policy_ht, bkt, tmp, entry, node) {
        hash_del_rcu(&entry->node);
        kfree_rcu(entry, rcu);
    }
    mutex_unlock(&policy_lock);
    synchronize_rcu();
}
