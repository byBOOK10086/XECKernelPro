#include "selinux_hide.h"
#include "feature/avc_spoof.h"
#include "infra/symbol_resolver.h"
#include "linux/jump_label.h"
#include "linux/rcupdate.h"
#include "selinux/sepolicy.h"
#include "selinux/selinux.h"
#include "ss/policydb.h"
#include <linux/audit.h>
#include <linux/capability.h>
#include <linux/cred.h>
#include <linux/cpu.h>
#include <linux/memory.h>
#include <linux/uaccess.h>
#include <linux/init.h>
#include <linux/printk.h>
#include <linux/string.h>
#include <linux/fs.h>
#include <linux/mm.h>
#include <asm-generic/errno-base.h>
#include <net/genetlink.h>
#include <linux/moduleparam.h>
#include <linux/mutex.h>
#include <linux/security.h>
#include <linux/xattr.h>
#include <linux/kprobes.h>
#include <linux/seq_file.h>
#include <linux/slab.h>
#include <linux/ptrace.h>
// security/selinux/include/security.h
#include <security.h>
#include <flask.h>
#include <ss/context.h>
#include <ss/services.h>
#include <ss/mls.h>
#include <ss/symtab.h>
#include <ss/ebitmap.h>
#include <ss/avtab.h>
#include <ss/constraint.h>
#include <ss/conditional.h>
#include "avc.h"
#include "klog.h" // IWYU pragma: keep
#include "linux/kallsyms.h"
#include "objsec.h"
#include "hook/patch_memory.h"
#include "ksu.h"
#include "policy/feature.h"
#include "hook/lsm_hook.h"
#include "util.h"

#ifdef CONFIG_KSU_SUSFS
// 50_add_susfs 打进基线内核 security/selinux/{hooks,selinuxfs}.c 的 hook
// 通过 extern 声明跨编译单元引用下列符号，因此 SUSFS 模式下它们必须保持
// 外部链接；LKM 模式维持 static。
#define KSU_SUSFS_LINKAGE
#else
#define KSU_SUSFS_LINKAGE static
#endif

/*
 * Logging policy: this file sits on a hidden SELinux surface. Anything that
 * names the feature, the patched dispatch entries or the fake status counters
 * would let a log reader prove the hide exists, so those messages are pr_debug
 * (silent unless dynamic debug is explicitly enabled). Only failure paths that
 * need operator attention stay at pr_err/pr_warn, and they never print the
 * contexts or counters we synthesized.
 */
static DEFINE_MUTEX(selinux_hide_mutex);
KSU_SUSFS_LINKAGE bool ksu_selinux_hide_enabled __read_mostly = true;
KSU_SUSFS_LINKAGE bool ksu_selinux_hide_running __read_mostly = false;
static bool ksu_selinux_hide_keep_backup __read_mostly = false;

enum sel_inos {
    SEL_ROOT_INO = 2,
    SEL_LOAD, /* load policy */
    SEL_ENFORCE, /* get or set enforcing status */
    SEL_CONTEXT, /* validate context */
    SEL_ACCESS, /* compute access decision */
    SEL_CREATE, /* compute create labeling decision */
    SEL_RELABEL, /* compute relabeling decision */
    SEL_USER, /* compute reachable user contexts */
    SEL_POLICYVERS, /* return policy version for this kernel */
    SEL_COMMIT_BOOLS, /* commit new boolean values */
    SEL_MLS, /* return if MLS policy is enabled */
    SEL_DISABLE, /* disable SELinux until next reboot */
    SEL_MEMBER, /* compute polyinstantiation membership decision */
    SEL_CHECKREQPROT, /* check requested protection, not kernel-applied one */
    SEL_COMPAT_NET, /* whether to use old compat network packet controls */
    SEL_REJECT_UNKNOWN, /* export unknown reject handling to userspace */
    SEL_DENY_UNKNOWN, /* export unknown deny handling to userspace */
    SEL_STATUS, /* export current status using mmap() */
    SEL_POLICY, /* allow userspace to read the in kernel policy */
    SEL_VALIDATE_TRANS, /* compute validatetrans decision */
    SEL_INO_NEXT, /* The next inode number to use */
};

typedef ssize_t (*write_op_fn)(struct file *, char *, size_t);

static write_op_fn *selinux_write_op;

/* L1 stock-view layer: the live policy only adds KERNEL_SU_DOMAIN,
 * KERNEL_SU_FILE and module-defined zygisk_file. A context containing one of
 * those types is unknown on a
 * factory policy, so answer -EINVAL exactly like the native converter would.
 * Every other context is delegated to the native SELinux handler; there is no
 * second policy snapshot and no copied policy parser in this path. */
static bool ksu_hidden_type(const char *type, size_t len)
{
    return (len == sizeof(KERNEL_SU_DOMAIN) - 1 && !memcmp(type, KERNEL_SU_DOMAIN, len)) ||
           (len == sizeof(KERNEL_SU_FILE) - 1 && !memcmp(type, KERNEL_SU_FILE, len)) ||
           (len == sizeof("zygisk_file") - 1 && !memcmp(type, "zygisk_file", len));
}

static bool ksu_context_has_hidden_type(const char *s, size_t len)
{
    size_t i;
    size_t colons = 0;
    size_t start = 0;
    size_t end;

    if (!s || !len)
        return false;

    for (i = 0; i < len; i++) {
        if (!s[i])
            break;
        if (s[i] == ':') {
            colons++;
            if (colons == 2) {
                start = i + 1;
                break;
            }
        }
    }
    if (colons < 2)
        return false;

    for (end = start; end < len; end++) {
        char c = s[end];

        if (!c || c == ':' || c == ' ' || c == '\t' || c == '\n' || c == '\r')
            break;
    }
    return ksu_hidden_type(s + start, end - start);
}

static bool ksu_buffer_has_hidden_context(const char *buf, size_t size)
{
    size_t i = 0;

    while (i < size) {
        size_t start;

        while (i < size && (buf[i] == ' ' || buf[i] == '\t' || buf[i] == '\n' || buf[i] == '\r'))
            i++;
        start = i;
        while (i < size && buf[i] != ' ' && buf[i] != '\t' && buf[i] != '\n' && buf[i] != '\r')
            i++;
        if (i > start && ksu_context_has_hidden_type(buf + start, i - start))
            return true;
    }
    return false;
}

static write_op_fn *context_write, *access_write;
static write_op_fn *create_write, *relabel_write, *user_write, *member_write;
static write_op_fn orig_context_write, orig_access_write;
static write_op_fn orig_create_write, orig_relabel_write, orig_user_write, orig_member_write;
static u32 ksu_stock_seqno;
static bool ksu_stock_seqno_valid;

static int context_struct_to_string(struct policydb *p, struct context *context, char **scontext, u32 *scontext_len);
static void context_struct_compute_av(struct policydb *policydb, struct context *scontext, struct context *tcontext,
                                      u16 tclass, struct av_decision *avd, struct extended_perms *xperms);
static int constraint_expr_eval(struct policydb *policydb, struct context *scontext, struct context *tcontext,
                                struct context *xcontext, struct constraint_expr *cexpr);

/* Declarations are unconditional (upstream change: the `_with_policy` helpers are
   now defined for every supported KMI, so the <6.6 `fake_state` call path is
   gone). Keep KSU_SUSFS_LINKAGE: the SUSFS selinux hunk references these symbols
   from the baseline objects, so they must not be static. */
KSU_SUSFS_LINKAGE int security_context_to_sid_with_policy(struct selinux_policy *policy, const char *scontext,
                                                          u32 scontext_len, u32 *sid, u32 def_sid, gfp_t gfp_flags,
                                                          u32 *orig_sid_p, int *orig_rc_p);
KSU_SUSFS_LINKAGE int security_sid_to_context_with_policy(struct selinux_policy *policy, u32 sid, char **scontext,
                                                          u32 *scontext_len);
KSU_SUSFS_LINKAGE void security_compute_av_user_with_policy(struct selinux_policy *policy, u32 ssid, u32 tsid,
                                                            u16 tclass, struct av_decision *avd);
static int security_context_to_sid_live(const char *scontext, u32 scontext_len, u32 *sid);
static void (*security_dump_masked_av_fn)(struct policydb *policydb, struct context *scontext, struct context *tcontext,
                                          u16 tclass, u32 permissions, const char *reason) = NULL;
static void (*context_struct_compute_av_fn)(struct policydb *policydb, struct context *scontext,
                                            struct context *tcontext, u16 tclass, struct av_decision *avd,
                                            struct extended_perms *xperms) = NULL;
/* Non-exported on android17 GKI >= 6.18.32: resolve via kallsyms so LKM
 * modpost does not fail with "undefined!" (upstream 5984b158). */
static int (*cap_capable_fn)(const struct cred *cred, struct user_namespace *targ_ns, int cap,
                             unsigned int opts) = NULL;

#if LINUX_VERSION_CODE < KERNEL_VERSION(6, 6, 0)
/* SUSFS 模式下老 KMI（<6.6）的 50_add_susfs selinux hunk 会以
     * `extern struct selinux_state fake_state;` 从基线内核对象引用它，
     * 所以这里不能是 static（与 KSU_SUSFS_LINKAGE 的其它符号同理）；
     * 初始化在 ksu_selinux_hide_enable()：initialized + backup_sepolicy。
     *
     * 上游把 <6.6 的调用路径改成了 backup_sepolicy 版 *_with_policy，本文件里
     * 已经不再引用它，只有 SUSFS 的 hunk 会引用；LKM 模式下它退化成 static，
     * 于是 -Wunused-variable（内核用 -Werror）会把编译打断。加 __maybe_unused
     * 只影响警告，不改变链接属性。 */
KSU_SUSFS_LINKAGE struct selinux_state fake_state __maybe_unused;
#endif

#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 6, 0)
#define ksu_security_bounded_transition_compat(...) security_bounded_transition(__VA_ARGS__)
#define ksu_security_validate_transition_compat(...) security_validate_transition(__VA_ARGS__)
#else
#define ksu_security_bounded_transition_compat(...) security_bounded_transition(&selinux_state, __VA_ARGS__)
#define ksu_security_validate_transition_compat(...) security_validate_transition(&selinux_state, __VA_ARGS__)
#endif

/* Native selinuxfs write handlers check SECURITY__* before they parse any
 * context. Keep that order so an app without permission gets the same error a
 * factory kernel would return, even when it probes a KSU type. */
static int ksu_security_check(u32 perms)
{
    return ksu_avc_has_perm_compat(current_sid(), SECINITSID_SECURITY, SECCLASS_SECURITY, perms, NULL);
}

#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 6, 0)
#define ksu_avc_has_perm_noaudit_compat(...) avc_has_perm_noaudit(__VA_ARGS__)
#else
#define ksu_avc_has_perm_noaudit_compat(...) avc_has_perm_noaudit(&selinux_state, __VA_ARGS__)
#endif

#if LINUX_VERSION_CODE < KERNEL_VERSION(6, 18, 0)
#define ksu_task_security_struct task_security_struct
#else
#define ksu_task_security_struct cred_security_struct
#endif

/* Pure policydb stock oracle: evaluate selinuxfs queries against
 * backup_sepolicy->policydb (captured before any KSU/module rule was added).
 * The live sidtab is never touched, so neither lookups nor allocations can
 * reveal xecpro/zygisk_file SIDs, and attribute maps of stock types come from
 * the factory policy rather than the expanded live attribute maps. */
static int ksu_stock_parse_context(struct policydb *pol, const char *scontext, u32 scontext_len, struct context *ctx)
{
    struct role_datum *role;
    struct type_datum *typdatum;
    struct user_datum *usrdatum;
    char *scontext2, *scontextp, *p, oldc;
    int rc = -EINVAL;

    context_init(ctx);
    if (!pol || !scontext || !scontext_len)
        return -EINVAL;
    scontext2 = kmemdup_nul(scontext, scontext_len, GFP_KERNEL);
    if (!scontext2)
        return -ENOMEM;

    scontextp = scontext2;
    p = scontextp;
    while (*p && *p != ':')
        p++;
    if (*p == 0)
        goto out;
    *p++ = 0;
    usrdatum = symtab_search(&pol->p_users, scontextp);
    if (!usrdatum)
        goto out;
    ctx->user = usrdatum->value;

    scontextp = p;
    while (*p && *p != ':')
        p++;
    if (*p == 0)
        goto out;
    *p++ = 0;
    role = symtab_search(&pol->p_roles, scontextp);
    if (!role)
        goto out;
    ctx->role = role->value;

    scontextp = p;
    while (*p && *p != ':')
        p++;
    oldc = *p;
    *p++ = 0;
    typdatum = symtab_search(&pol->p_types, scontextp);
    if (!typdatum || typdatum->attribute)
        goto out;
    ctx->type = typdatum->value;

    rc = mls_context_to_sid(pol, oldc, p, ctx, NULL, SECSID_NULL);
    if (rc)
        goto out;
    if (!policydb_context_isvalid(pol, ctx))
        rc = -EINVAL;
out:
    kfree(scontext2);
    if (rc)
        context_destroy(ctx);
    return rc;
}

static int ksu_stock_context_is_valid_str(const char *str, size_t len)
{
    struct context ctx;
    int rc;

    if (!backup_sepolicy || !str || !len)
        return 0;
    rc = ksu_stock_parse_context(&backup_sepolicy->policydb, str, (u32)len, &ctx);
    if (!rc)
        context_destroy(&ctx);
    return rc == 0;
}

static u16 ksu_stock_map_class(u16 pol_value)
{
    struct selinux_map *map = &backup_sepolicy->map;
    u16 i;

    for (i = 1; i < map->size; i++) {
        if (map->mapping[i].value == pol_value)
            return i;
    }
    return SECCLASS_NULL;
}

static void ksu_stock_compute_av(struct context *scontext, struct context *tcontext, u16 tclass,
                                 struct av_decision *avd)
{
    struct policydb *pol = &backup_sepolicy->policydb;

    avd->allowed = 0;
    avd->auditallow = 0;
    avd->auditdeny = 0xffffffff;
    avd->seqno = ksu_stock_seqno_valid ? ksu_stock_seqno : 1;
    avd->flags = 0;

    if (ebitmap_get_bit(&pol->permissive_map, scontext->type))
        avd->flags |= AVD_FLAGS_PERMISSIVE;
    if (unlikely(!tclass)) {
        if (pol->allow_unknown)
            avd->allowed = 0xffffffff;
        return;
    }
    context_struct_compute_av(pol, scontext, tcontext, tclass, avd, NULL);
}

static void ksu_stock_filename_compute_type(struct context *newcontext, u32 stype, u32 ttype, u16 tclass,
                                            const char *objname)
{
    struct policydb *pol = &backup_sepolicy->policydb;
    struct filename_trans_key ft;
    struct filename_trans_datum *datum;

    if (!ebitmap_get_bit(&pol->filename_trans_ttypes, ttype))
        return;
    ft.ttype = ttype;
    ft.tclass = tclass;
    ft.name = (char *)objname;
    datum = policydb_filenametr_search(pol, &ft);
    while (datum) {
        if (ebitmap_get_bit(&datum->stypes, stype - 1)) {
            newcontext->type = datum->otype;
            return;
        }
        datum = datum->next;
    }
}

static int ksu_stock_compute_sid(struct context *scontext, struct context *tcontext, u16 tclass, u16 specified,
                                 const char *objname, struct context *newcontext)
{
    struct policydb *pol = &backup_sepolicy->policydb;
    struct class_datum *cladatum = NULL;
    struct avtab_key avkey;
    struct avtab_node *avnode, *node;
    bool sock;
    int rc;

    context_init(newcontext);
    sock = security_is_socket_class(ksu_stock_map_class(tclass));
    if (tclass && tclass <= pol->p_classes.nprim)
        cladatum = pol->class_val_to_struct[tclass - 1];

    switch (specified) {
    case AVTAB_TRANSITION:
    case AVTAB_CHANGE:
        if (cladatum && cladatum->default_user == DEFAULT_TARGET)
            newcontext->user = tcontext->user;
        else
            newcontext->user = scontext->user;
        break;
    case AVTAB_MEMBER:
        newcontext->user = tcontext->user;
        break;
    }

    if (cladatum && cladatum->default_role == DEFAULT_SOURCE)
        newcontext->role = scontext->role;
    else if (cladatum && cladatum->default_role == DEFAULT_TARGET)
        newcontext->role = tcontext->role;
    else if ((tclass == pol->process_class) || sock)
        newcontext->role = scontext->role;
    else
        newcontext->role = OBJECT_R_VAL;

    if (cladatum && cladatum->default_type == DEFAULT_SOURCE)
        newcontext->type = scontext->type;
    else if (cladatum && cladatum->default_type == DEFAULT_TARGET)
        newcontext->type = tcontext->type;
    else if ((tclass == pol->process_class) || sock)
        newcontext->type = scontext->type;
    else
        newcontext->type = tcontext->type;

    avkey.source_type = scontext->type;
    avkey.target_type = tcontext->type;
    avkey.target_class = tclass;
    avkey.specified = specified;
    avnode = avtab_search_node(&pol->te_avtab, &avkey);
    if (!avnode) {
        node = avtab_search_node(&pol->te_cond_avtab, &avkey);
        for (; node; node = avtab_search_node_next(node, specified)) {
            if (node->key.specified & AVTAB_ENABLED) {
                avnode = node;
                break;
            }
        }
    }
    if (avnode)
        newcontext->type = avnode->datum.u.data;

    if (objname)
        ksu_stock_filename_compute_type(newcontext, scontext->type, tcontext->type, tclass, objname);

    if (specified & AVTAB_TRANSITION) {
        struct role_trans_key rtk = {
            .role = scontext->role,
            .type = tcontext->type,
            .tclass = tclass,
        };
        struct role_trans_datum *rtd = policydb_roletr_search(pol, &rtk);

        if (rtd)
            newcontext->role = rtd->new_role;
    }

    rc = mls_compute_sid(pol, scontext, tcontext, tclass, specified, newcontext, sock);
    if (rc)
        return rc;
    if (!policydb_context_isvalid(pol, newcontext) && enforcing_enabled())
        return -EACCES;
    return 0;
}

static int ksu_stock_validatetrans(struct context *o_ctx, struct context *n_ctx, struct context *t_ctx, u16 tclass)
{
    struct policydb *pol = &backup_sepolicy->policydb;
    struct constraint_node *constraint;

    if (!tclass || tclass > pol->p_classes.nprim)
        return -EINVAL;
    constraint = pol->class_val_to_struct[tclass - 1]->validatetrans;
    while (constraint) {
        if (!constraint_expr_eval(pol, o_ctx, n_ctx, t_ctx, constraint->expr))
            return -EPERM;
        constraint = constraint->next;
    }
    return 0;
}

static ssize_t ksu_stock_write_sid_result(char *buf, int specified, struct context *s_ctx, struct context *t_ctx,
                                          u16 tclass, const char *objname)
{
    struct context new_ctx;
    char *newcon = NULL;
    u32 len = 0;
    ssize_t length;
    int rc;

    context_init(&new_ctx);
    rc = ksu_stock_compute_sid(s_ctx, t_ctx, tclass, specified, objname, &new_ctx);
    if (rc) {
        length = rc;
        goto out;
    }
    rc = context_struct_to_string(&backup_sepolicy->policydb, &new_ctx, &newcon, &len);
    if (rc) {
        length = rc;
        goto out;
    }
    if (len > SIMPLE_TRANSACTION_LIMIT) {
        length = -ERANGE;
        goto out;
    }
    memcpy(buf, newcon, len);
    length = len;
out:
    kfree(newcon);
    context_destroy(&new_ctx);
    return length;
}

static ssize_t my_write_context(struct file *file, char *buf, size_t size)
{
    struct context ctx;
    char *canon = NULL;
    u32 len = 0;
    ssize_t length;

    if (unlikely(!orig_context_write))
        return -EINVAL;
    if (likely(current_uid().val < 10000 || !ksu_selinux_hide_enabled || !ksu_selinux_hide_running))
        return orig_context_write(file, buf, size);
    length = ksu_security_check(SECURITY__CHECK_CONTEXT);
    if (length)
        return length;
    if (ksu_buffer_has_hidden_context(buf, size))
        return -EINVAL;
    if (!backup_sepolicy)
        return orig_context_write(file, buf, size);

    length = ksu_stock_parse_context(&backup_sepolicy->policydb, buf, (u32)size, &ctx);
    if (length)
        return length;
    length = context_struct_to_string(&backup_sepolicy->policydb, &ctx, &canon, &len);
    context_destroy(&ctx);
    if (!length) {
        if (len > SIMPLE_TRANSACTION_LIMIT)
            length = -ERANGE;
        else {
            memcpy(buf, canon, len);
            length = len;
        }
    }
    kfree(canon);
    return length;
}

static ssize_t my_write_access(struct file *file, char *buf, size_t size)
{
    struct context s_ctx, t_ctx;
    char *scon = NULL, *tcon = NULL;
    u16 tclass;
    struct av_decision avd;
    ssize_t length;

    if (unlikely(!orig_access_write))
        return -EINVAL;
    if (likely(current_uid().val < 10000 || !ksu_selinux_hide_enabled || !ksu_selinux_hide_running))
        return orig_access_write(file, buf, size);
    length = ksu_security_check(SECURITY__COMPUTE_AV);
    if (length)
        return length;
    if (!backup_sepolicy)
        return orig_access_write(file, buf, size);

    scon = kzalloc(size + 1, GFP_KERNEL);
    if (!scon) {
        length = -ENOMEM;
        goto out;
    }
    tcon = kzalloc(size + 1, GFP_KERNEL);
    if (!tcon) {
        length = -ENOMEM;
        goto out;
    }
    length = -EINVAL;
    if (sscanf(buf, "%s %s %hu", scon, tcon, &tclass) != 3)
        goto out;
    length = ksu_stock_parse_context(&backup_sepolicy->policydb, scon, strlen(scon), &s_ctx);
    if (length)
        goto out;
    length = ksu_stock_parse_context(&backup_sepolicy->policydb, tcon, strlen(tcon), &t_ctx);
    if (length) {
        context_destroy(&s_ctx);
        goto out;
    }
    ksu_stock_compute_av(&s_ctx, &t_ctx, tclass, &avd);
    context_destroy(&s_ctx);
    context_destroy(&t_ctx);

    length = scnprintf(buf, SIMPLE_TRANSACTION_LIMIT, "%x %x %x %x %u %x", avd.allowed, 0xffffffff, avd.auditallow,
                       avd.auditdeny, avd.seqno, avd.flags);
out:
    kfree(tcon);
    kfree(scon);
    return length;
}

static ssize_t my_write_create(struct file *file, char *buf, size_t size)
{
    struct context s_ctx, t_ctx;
    char *scon = NULL, *tcon = NULL, *namebuf = NULL, *objname = NULL;
    u16 tclass;
    ssize_t length;
    int nargs;

    if (unlikely(!orig_create_write))
        return -EINVAL;
    if (likely(current_uid().val < 10000 || !ksu_selinux_hide_enabled || !ksu_selinux_hide_running))
        return orig_create_write(file, buf, size);
    length = ksu_security_check(SECURITY__COMPUTE_CREATE);
    if (length)
        return length;
    if (!backup_sepolicy)
        return orig_create_write(file, buf, size);

    scon = kzalloc(size + 1, GFP_KERNEL);
    tcon = kzalloc(size + 1, GFP_KERNEL);
    namebuf = kzalloc(size + 1, GFP_KERNEL);
    if (!scon || !tcon || !namebuf) {
        length = -ENOMEM;
        goto out;
    }
    nargs = sscanf(buf, "%s %s %hu %s", scon, tcon, &tclass, namebuf);
    if (nargs < 3 || nargs > 4) {
        length = -EINVAL;
        goto out;
    }
    if (nargs == 4) {
        char *r = namebuf, *w = namebuf;
        int c1, c2;

        do {
            c1 = (unsigned char)*r++;
            if (c1 == '+')
                c1 = ' ';
            else if (c1 == '%') {
                c1 = hex_to_bin(*r++);
                if (c1 < 0) {
                    length = -EINVAL;
                    goto out;
                }
                c2 = hex_to_bin(*r++);
                if (c2 < 0) {
                    length = -EINVAL;
                    goto out;
                }
                c1 = (c1 << 4) | c2;
            }
            *w++ = (char)c1;
        } while (c1 != '\0');
        objname = namebuf;
    }
    length = ksu_stock_parse_context(&backup_sepolicy->policydb, scon, strlen(scon), &s_ctx);
    if (length)
        goto out;
    length = ksu_stock_parse_context(&backup_sepolicy->policydb, tcon, strlen(tcon), &t_ctx);
    if (length) {
        context_destroy(&s_ctx);
        goto out;
    }
    length = ksu_stock_write_sid_result(buf, AVTAB_TRANSITION, &s_ctx, &t_ctx, tclass, objname);
    context_destroy(&s_ctx);
    context_destroy(&t_ctx);
out:
    kfree(namebuf);
    kfree(tcon);
    kfree(scon);
    return length;
}

static ssize_t my_write_relabel(struct file *file, char *buf, size_t size)
{
    struct context s_ctx, t_ctx;
    char *scon = NULL, *tcon = NULL;
    u16 tclass;
    ssize_t length;

    if (unlikely(!orig_relabel_write))
        return -EINVAL;
    if (likely(current_uid().val < 10000 || !ksu_selinux_hide_enabled || !ksu_selinux_hide_running))
        return orig_relabel_write(file, buf, size);
    length = ksu_security_check(SECURITY__COMPUTE_RELABEL);
    if (length)
        return length;
    if (!backup_sepolicy)
        return orig_relabel_write(file, buf, size);

    scon = kzalloc(size + 1, GFP_KERNEL);
    tcon = kzalloc(size + 1, GFP_KERNEL);
    if (!scon || !tcon) {
        length = -ENOMEM;
        goto out;
    }
    if (sscanf(buf, "%s %s %hu", scon, tcon, &tclass) != 3) {
        length = -EINVAL;
        goto out;
    }
    length = ksu_stock_parse_context(&backup_sepolicy->policydb, scon, strlen(scon), &s_ctx);
    if (length)
        goto out;
    length = ksu_stock_parse_context(&backup_sepolicy->policydb, tcon, strlen(tcon), &t_ctx);
    if (length) {
        context_destroy(&s_ctx);
        goto out;
    }
    length = ksu_stock_write_sid_result(buf, AVTAB_CHANGE, &s_ctx, &t_ctx, tclass, NULL);
    context_destroy(&s_ctx);
    context_destroy(&t_ctx);
out:
    kfree(tcon);
    kfree(scon);
    return length;
}

/* mls_setup_user_range borrows category ebitmap nodes from the policy tables
 * (plain struct assignment, no allocation); never ebitmap_destroy/context_destroy
 * the resulting usercon->range cats. */
static ssize_t my_write_user(struct file *file, char *buf, size_t size)
{
    struct context fromcon;
    struct user_datum *userd;
    struct role_datum *role;
    struct ebitmap_node *rnode, *tnode;
    char *con = NULL, *user = NULL, *ptr = NULL;
    ssize_t length, nsids = 0;
    u32 i, j, len;

    if (unlikely(!orig_user_write))
        return -EINVAL;
    if (likely(current_uid().val < 10000 || !ksu_selinux_hide_enabled || !ksu_selinux_hide_running))
        return orig_user_write(file, buf, size);
    length = ksu_security_check(SECURITY__COMPUTE_USER);
    if (length)
        return length;
    if (!backup_sepolicy)
        return orig_user_write(file, buf, size);

    con = kzalloc(size + 1, GFP_KERNEL);
    user = kzalloc(size + 1, GFP_KERNEL);
    if (!con || !user) {
        length = -ENOMEM;
        goto out;
    }
    if (sscanf(buf, "%s %s", con, user) != 2) {
        length = -EINVAL;
        goto out;
    }
    length = ksu_stock_parse_context(&backup_sepolicy->policydb, con, strlen(con), &fromcon);
    if (length)
        goto out;
    userd = symtab_search(&backup_sepolicy->policydb.p_users, user);
    if (!userd) {
        context_destroy(&fromcon);
        length = -EINVAL;
        goto out;
    }
    ebitmap_for_each_positive_bit(&userd->roles, rnode, i)
    {
        role = backup_sepolicy->policydb.role_val_to_struct[i];
        ebitmap_for_each_positive_bit(&role->types, tnode, j)
        {
            struct context usercon;

            context_init(&usercon);
            usercon.user = userd->value;
            usercon.role = i + 1;
            usercon.type = j + 1;
            if (!mls_setup_user_range(&backup_sepolicy->policydb, &fromcon, userd, &usercon))
                nsids++;
        }
    }
    if (!nsids) {
        context_destroy(&fromcon);
        length = 0;
        goto out;
    }
    length = sprintf(buf, "%u", (u32)nsids) + 1;
    ptr = buf + length;
    ebitmap_for_each_positive_bit(&userd->roles, rnode, i)
    {
        role = backup_sepolicy->policydb.role_val_to_struct[i];
        ebitmap_for_each_positive_bit(&role->types, tnode, j)
        {
            struct context usercon;
            char *newcon = NULL;

            context_init(&usercon);
            usercon.user = userd->value;
            usercon.role = i + 1;
            usercon.type = j + 1;
            if (!mls_setup_user_range(&backup_sepolicy->policydb, &fromcon, userd, &usercon)) {
                int rc = context_struct_to_string(&backup_sepolicy->policydb, &usercon, &newcon, &len);

                if (rc) {
                    context_destroy(&fromcon);
                    length = rc;
                    goto out;
                }
                if ((length + len) >= SIMPLE_TRANSACTION_LIMIT) {
                    kfree(newcon);
                    context_destroy(&fromcon);
                    length = -ERANGE;
                    goto out;
                }
                memcpy(ptr, newcon, len);
                kfree(newcon);
                ptr += len;
                length += len;
            }
        }
    }
    context_destroy(&fromcon);
out:
    kfree(user);
    kfree(con);
    return length;
}

static ssize_t my_write_member(struct file *file, char *buf, size_t size)
{
    struct context s_ctx, t_ctx;
    char *scon = NULL, *tcon = NULL;
    u16 tclass;
    ssize_t length;

    if (unlikely(!orig_member_write))
        return -EINVAL;
    if (likely(current_uid().val < 10000 || !ksu_selinux_hide_enabled || !ksu_selinux_hide_running))
        return orig_member_write(file, buf, size);
    length = ksu_security_check(SECURITY__COMPUTE_MEMBER);
    if (length)
        return length;
    if (!backup_sepolicy)
        return orig_member_write(file, buf, size);

    scon = kzalloc(size + 1, GFP_KERNEL);
    tcon = kzalloc(size + 1, GFP_KERNEL);
    if (!scon || !tcon) {
        length = -ENOMEM;
        goto out;
    }
    if (sscanf(buf, "%s %s %hu", scon, tcon, &tclass) != 3) {
        length = -EINVAL;
        goto out;
    }
    length = ksu_stock_parse_context(&backup_sepolicy->policydb, scon, strlen(scon), &s_ctx);
    if (length)
        goto out;
    length = ksu_stock_parse_context(&backup_sepolicy->policydb, tcon, strlen(tcon), &t_ctx);
    if (length) {
        context_destroy(&s_ctx);
        goto out;
    }
    length = ksu_stock_write_sid_result(buf, AVTAB_MEMBER, &s_ctx, &t_ctx, tclass, NULL);
    context_destroy(&s_ctx);
    context_destroy(&t_ctx);
out:
    kfree(tcon);
    kfree(scon);
    return length;
}

static int my_setprocattr(const char *name, void *value, size_t size);
struct ksu_lsm_hook selinux_setprocattr_hook = KSU_LSM_HOOK_INIT(setprocattr, "selinux_setprocattr", my_setprocattr, 0);

typedef int (*setprocattr_fn)(const char *name, void *value, size_t size);

static int __nocfi my_setprocattr(const char *name, void *value, size_t size)
{
    u32 perm;
    int err;

    if (likely(current_uid().val < 10000 || !ksu_selinux_hide_enabled || !ksu_selinux_hide_running))
        goto call_orig;
    if (!strcmp(name, "current"))
        perm = PROCESS__SETCURRENT;
    else if (!strcmp(name, "exec"))
        perm = PROCESS__SETEXEC;
    else if (!strcmp(name, "fscreate")) {
        perm = PROCESS__SETFSCREATE;
    } else if (!strcmp(name, "keycreate"))
        perm = PROCESS__SETKEYCREATE;
    else if (!strcmp(name, "sockcreate"))
        perm = PROCESS__SETSOCKCREATE;
    else
        goto call_orig;

    /* selinux_setprocattr checks PROCESS__SETCURRENT before parsing the target
     * context. Preserve that order so a permission-denied app sees EACCES, not
     * the KSU-type EINVAL that would reveal the type's existence. */
    err = ksu_avc_has_perm_compat(current_sid(), current_sid(), SECCLASS_PROCESS, perm, NULL);
    if (err)
        return err;

    /* Answer a KSU type exactly like a factory policy answers an unknown type.
     * Stock contexts stay on the native path, so every transition check and
     * audit remains SELinux's own. */
    if (value && size && ksu_context_has_hidden_type(value, size))
        return -EINVAL;
    if (value && size && backup_sepolicy) {
        char *copy;
        size_t n = size;
        bool valid;

        if (!((char *)value)[0] || ((char *)value)[0] == '\n')
            goto call_orig;
        copy = kmemdup_nul(value, size, GFP_KERNEL);
        if (!copy)
            return -ENOMEM;
        if (n && copy[n - 1] == '\n') {
            copy[n - 1] = '\0';
            n--;
        }
        valid = ksu_stock_context_is_valid_str(copy, n);
        kfree(copy);
        if (!valid)
            return -EINVAL;
    }

call_orig:
    return ((setprocattr_fn)selinux_setprocattr_hook.original)(name, value, size);
}

static int (*inode_doinit_with_dentry_fn)(struct inode *inode, struct dentry *dentry);
static struct ksu_lsm_hook selinux_inode_setxattr_hook;
typedef typeof(((union security_list_options *)0)->inode_setxattr) inode_setxattr_fn;

#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 3, 0)
static int __nocfi my_inode_setxattr(struct mnt_idmap *idmap, struct dentry *dentry, const char *name,
                                     const void *value, size_t size, int flags)
#elif LINUX_VERSION_CODE >= KERNEL_VERSION(5, 12, 0)
static int __nocfi my_inode_setxattr(struct user_namespace *mnt_userns, struct dentry *dentry, const char *name,
                                     const void *value, size_t size, int flags)
#else
static int __nocfi my_inode_setxattr(struct dentry *dentry, const char *name, const void *value, size_t size, int flags)
#endif
{
    struct inode *inode = d_backing_inode(dentry);
    struct inode_security_struct *isec;
    struct superblock_security_struct *sbsec;
    struct common_audit_data ad;
    u32 sid = current_sid();
    int rc;

    if (likely(current_uid().val < 10000 || !ksu_selinux_hide_enabled || !ksu_selinux_hide_running) ||
        strcmp(name, XATTR_NAME_SELINUX))
        goto call_orig;

    if (!backup_sepolicy || !inode)
        goto call_orig;

    sbsec = ksu_selinux_superblock(inode->i_sb);
    if (!(sbsec->flags & SBLABEL_MNT))
        return -EOPNOTSUPP;

#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 3, 0)
    if (!inode_owner_or_capable(idmap, inode))
#elif LINUX_VERSION_CODE >= KERNEL_VERSION(5, 12, 0)
    if (!inode_owner_or_capable(mnt_userns, inode))
#else
    if (!inode_owner_or_capable(inode))
#endif
        return -EPERM;

    isec = ksu_selinux_inode(inode);
    if (IS_ERR(isec))
        return PTR_ERR(isec);
    if (READ_ONCE(isec->initialized) != LABEL_INITIALIZED && inode_doinit_with_dentry_fn)
        inode_doinit_with_dentry_fn(inode, dentry);

    ad.type = LSM_AUDIT_DATA_DENTRY;
    ad.u.dentry = dentry;
    rc = ksu_avc_has_perm_compat(sid, isec->sid, isec->sclass, FILE__RELABELFROM, &ad);
    if (rc)
        return rc;

    if (value && size && !ksu_stock_context_is_valid_str(value, size)) {
        bool mac_admin = cap_capable_fn ? !cap_capable_fn(current_cred(), &init_user_ns, CAP_MAC_ADMIN, CAP_OPT_NOAUDIT)
                                        : capable(CAP_MAC_ADMIN);

        if (!mac_admin)
            return -EINVAL;
    }

call_orig:
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 3, 0)
    return ((inode_setxattr_fn)selinux_inode_setxattr_hook.original)(idmap, dentry, name, value, size, flags);
#elif LINUX_VERSION_CODE >= KERNEL_VERSION(5, 12, 0)
    return ((inode_setxattr_fn)selinux_inode_setxattr_hook.original)(mnt_userns, dentry, name, value, size, flags);
#else
    return ((inode_setxattr_fn)selinux_inode_setxattr_hook.original)(dentry, name, value, size, flags);
#endif
}

static struct ksu_lsm_hook selinux_inode_setxattr_hook =
    KSU_LSM_HOOK_INIT(inode_setxattr, "selinux_inode_setxattr", my_inode_setxattr, 0);

static int selinux_hide_init_setxattr()
{
    int ret = ksu_selinux_superblock_init();

    if (ret)
        return ret;
    inode_doinit_with_dentry_fn = ksu_resolve_symbol_for_functable_hook("inode_doinit_with_dentry");
    selinux_inode_setxattr_hook.original = ksu_resolve_symbol_for_functable_hook("selinux_inode_setxattr");
    return (inode_doinit_with_dentry_fn && selinux_inode_setxattr_hook.original) ? 0 : -ENOENT;
}

/* validatetrans is the one context-taking selinuxfs node that does not use the
 * transaction write_op[] table: it has its own fops and a user-pointer write
 * signature. Keep the same policy: stock contexts run natively, KSU types get
 * the factory "unknown type" error. */
typedef ssize_t (*transition_write_fn)(struct file *, const char __user *, size_t, loff_t *);
static struct file_operations *sel_transition_ops;
static void **transition_write_slot;
static transition_write_fn orig_transition_write;

static ssize_t my_write_validatetrans(struct file *file, const char __user *ubuf, size_t count, loff_t *ppos)
{
    char *req = NULL, *oldcon = NULL, *newcon = NULL, *taskcon = NULL;
    struct context o_ctx, n_ctx, t_ctx;
    u16 tclass;
    int rc;

    if (unlikely(!orig_transition_write))
        return -EINVAL;
    if (likely(current_uid().val < 10000 || !ksu_selinux_hide_enabled || !ksu_selinux_hide_running) || !backup_sepolicy)
        return orig_transition_write(file, ubuf, count, ppos);
    rc = ksu_security_check(SECURITY__VALIDATE_TRANS);
    if (rc)
        return rc;
    if (count >= PAGE_SIZE)
        return -ENOMEM;
    if (ppos && *ppos != 0)
        return -EINVAL;

    req = memdup_user_nul(ubuf, count);
    if (IS_ERR(req))
        return PTR_ERR(req);
    oldcon = kzalloc(count + 1, GFP_KERNEL);
    newcon = kzalloc(count + 1, GFP_KERNEL);
    taskcon = kzalloc(count + 1, GFP_KERNEL);
    if (!oldcon || !newcon || !taskcon) {
        rc = -ENOMEM;
        goto out;
    }
    if (sscanf(req, "%s %s %hu %s", oldcon, newcon, &tclass, taskcon) != 4) {
        rc = -EINVAL;
        goto out;
    }
    rc = ksu_stock_parse_context(&backup_sepolicy->policydb, oldcon, strlen(oldcon), &o_ctx);
    if (rc)
        goto out;
    rc = ksu_stock_parse_context(&backup_sepolicy->policydb, newcon, strlen(newcon), &n_ctx);
    if (rc) {
        context_destroy(&o_ctx);
        goto out;
    }
    rc = ksu_stock_parse_context(&backup_sepolicy->policydb, taskcon, strlen(taskcon), &t_ctx);
    if (rc) {
        context_destroy(&n_ctx);
        context_destroy(&o_ctx);
        goto out;
    }
    rc = ksu_stock_validatetrans(&o_ctx, &n_ctx, &t_ctx, tclass);
    context_destroy(&o_ctx);
    context_destroy(&n_ctx);
    context_destroy(&t_ctx);
    if (!rc)
        rc = count;
out:
    kfree(taskcon);
    kfree(newcon);
    kfree(oldcon);
    kfree(req);
    return rc;
}

#if defined(CONFIG_KPROBES) && defined(CONFIG_KRETPROBES)
/* ReZygisk keeps init seized (PTRACE_O_TRACEFORK) to track zygote forks, which
 * sets /proc/<init>/status TracerPid to the monitor's pid. Apps probing that
 * field see Zygisk activity even when every SELinux answer is stock. Rewrite
 * collapse the decimal digits of TracerPid to a single '0' and shift the tail
 * left (kretprobe caller adjusts m->count by the same amount) so the line is
 * byte-identical to an untraced status file for app uids. */
static size_t ksu_scrub_tracer_pid(char *buf, size_t count)
{
    static const char needle[] = "TracerPid:";
    size_t i;

    if (!buf || count < sizeof(needle) - 1)
        return 0;
    for (i = 0; i + sizeof(needle) - 1 <= count; i++) {
        size_t ds, de, shift;

        if (memcmp(buf + i, needle, sizeof(needle) - 1))
            continue;
        ds = i + sizeof(needle) - 1;
        while (ds < count && (buf[ds] == ' ' || buf[ds] == '\t'))
            ds++;
        de = ds;
        while (de < count && buf[de] >= '0' && buf[de] <= '9')
            de++;
        if (de == ds || (de - ds == 1 && buf[ds] == '0'))
            return 0;
        shift = de - ds - 1;
        memmove(buf + ds + 1, buf + de, count - de);
        buf[ds] = '0';
        return shift;
    }
    return 0;
}

struct ksu_init_status_krp_data {
    struct seq_file *m;
};

static int __nocfi ksu_init_status_entry(struct kretprobe_instance *ri, struct pt_regs *regs)
{
    struct ksu_init_status_krp_data *data = (void *)ri->data;
    struct seq_file *m = (struct seq_file *)PT_REGS_PARM1(regs);

    data->m = NULL;
    if (!ksu_selinux_hide_enabled || !ksu_selinux_hide_running || current_uid().val < 10000)
        return 1;
    if (m && m->buf)
        data->m = m;
    return 0;
}

static int __nocfi ksu_init_status_ret(struct kretprobe_instance *ri, struct pt_regs *regs)
{
    struct ksu_init_status_krp_data *data = (void *)ri->data;
    struct seq_file *m = data->m;
    size_t removed;

    if (m && m->buf && m->count >= 10 && !memcmp(m->buf, "Name:\tinit\n", 10))
        removed = ksu_scrub_tracer_pid(m->buf, m->count);
    else
        removed = 0;
    if (removed && removed < m->count)
        m->count -= removed;
    return 0;
}

#define KSU_INIT_STATUS_KRP_INIT                                       \
    {                                                                 \
        .kp =                                                         \
            {                                                         \
                .symbol_name = "proc_pid_status",                     \
            },                                                        \
        .entry_handler = ksu_init_status_entry,                       \
        .handler = ksu_init_status_ret,                               \
        .data_size = sizeof(struct ksu_init_status_krp_data),         \
        .maxactive = 64,                                              \
    }

static struct kretprobe ksu_init_status_krp = KSU_INIT_STATUS_KRP_INIT;
static bool ksu_init_status_krp_registered;

static void ksu_tracer_hide_start(void)
{
    int ret;

    if (ksu_init_status_krp_registered)
        return;
    /* unregister_kretprobe() leaves kp.list unlinked-but-not-INIT_LIST_HEAD and
     * leaves internal handles behind; reinitialise before re-registration. */
    ksu_init_status_krp = (struct kretprobe)KSU_INIT_STATUS_KRP_INIT;
    ret = register_kretprobe(&ksu_init_status_krp);
    if (ret) {
        pr_warn("selinux_hide: register proc_pid_status kretprobe failed: %d\n", ret);
        return;
    }
    ksu_init_status_krp_registered = true;
}

static void ksu_tracer_hide_stop(void)
{
    if (!ksu_init_status_krp_registered)
        return;
    unregister_kretprobe(&ksu_init_status_krp);
    ksu_init_status_krp_registered = false;
}
#else
static void ksu_tracer_hide_start(void)
{
}

static void ksu_tracer_hide_stop(void)
{
}
#endif

KSU_SUSFS_LINKAGE DEFINE_STATIC_KEY_FALSE(fake_status_initialize_key);
KSU_SUSFS_LINKAGE struct page *fake_status = NULL;

/*
 * 状态页里应该出现的「初始」计数器。
 *
 * 探测器（Maple 2.8.2）会按内核代际判断这组值是不是一次干净启动该有的样子：
 * 落在它认识的初值之外就记为 "Non-initial status counters"。厂商内核在开机
 * 阶段可能自己重载过策略，所以「复制当时的状态页」并不可靠——KSU 自己的策略
 * 加载同样会把 sequence/policyload 推高（实测 5.10.226 上是 4/4）。
 *
 * 因此这里按内核代际给固定初值，并且伪造页与 access 节点的 seqno 必须用同
 * 一个值：两者对不上本身就是一条可比的信号。
 */
static u32 ksu_initial_status_sequence(void)
{
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 10, 0)
    return 4; /* modern initial */
#else
    return 0; /* legacy initial */
#endif
}

static u32 ksu_initial_policyload(void)
{
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 10, 0)
    return 1;
#else
    return 0;
#endif
}

KSU_SUSFS_LINKAGE void initialize_fake_status()
{
    mutex_lock(&selinux_state.status_lock);
    if (fake_status)
        goto out;
    if (!selinux_state.status_page) {
        pr_debug("initialize_fake_status: status_page not exist\n");
        goto out;
    }

    struct selinux_kernel_status *status = page_address(selinux_state.status_page);
    /* /sys/fs/selinux/access 的 avd.seqno：检测器（Maple 的 ChunqiuSelinuxReport
     * 与 SelinuxDirtySepolicyCompatibility）要求它是首次加载策略时的 1，与状态页
     * 的 sequence 初值（<6.10 为 0，>=6.10 为 4）不是同一个数，不能复用。 */
    ksu_stock_seqno = 1;
    ksu_stock_seqno_valid = true;
    if (!status->enforcing && !xec_late_loaded) {
        pr_debug("initialize_fake_status: skip not enforcing\n");
        goto out;
    }

    struct page *new_page = alloc_page(GFP_KERNEL | __GFP_ZERO);
    if (!new_page) {
        pr_err("initialize_fake_status: failed to allocate page\n");
        goto out;
    }

    struct selinux_kernel_status *new_status = page_address(new_page);
    memcpy(new_status, status, sizeof(*status));
    /* 只把两个计数器归一到该内核代的干净初值；version/enforcing/deny_unknown
     * 仍按本机 stock 页，避免和厂商内核的 ABI 差异冲突。 */
    new_status->sequence = ksu_initial_status_sequence();
    new_status->policyload = ksu_initial_policyload();
    if (!new_status->enforcing) {
        new_status->enforcing = 1;
    }

    fake_status = new_page;
    pr_debug("initialize_fake_status initialized: sequence=%d, policyload=%d, enforcing=%d\n", new_status->sequence,
            new_status->policyload, new_status->enforcing);

out:
    mutex_unlock(&selinux_state.status_lock);
}

typedef int (*sel_open_handle_status_fn)(struct inode *inode, struct file *filp);
static sel_open_handle_status_fn orig_sel_open_handle_status, *sel_open_handle_status_slot;
static int my_sel_open_handle_status(struct inode *inode, struct file *filp)
{
    if (unlikely(!orig_sel_open_handle_status))
        return -EINVAL;
    /*
     * uid >= 10000 = Android 应用（FIRST_APPLICATION_UID），只有它们拿到伪造页；
     * root / shell（uid < 10000）走的仍是原始的 sel_open_handle_status，看到的是
     * 真实状态页。
     *
     * 这条分界是**有意的**，不是漏判：保留 root 侧的真实读数，出问题时才能用
     * `od /sys/fs/selinux/status` 直接对账，否则我们连自己伪造成了什么都要靠猜。
     * 代价是"root 能看出页被换过"——但能拿到 root 的那一方本来就不在隐藏目标里。
     * 审计 2026-11-06 要求把这个设计写成注释，此处即为其结果。
     */
    if (likely(current_uid().val >= 10000 && ksu_selinux_hide_enabled && ksu_selinux_hide_running)) {
        void *data;
        mutex_lock(&selinux_state.status_lock);
        data = fake_status;
        mutex_unlock(&selinux_state.status_lock);
        if (data) {
            filp->private_data = data;
            return 0;
        }
    }

    int ret = orig_sel_open_handle_status(inode, filp);
    if (static_branch_unlikely(&fake_status_initialize_key) && !ret && !fake_status) {
        initialize_fake_status();
    }
    return ret;
}

static void hook_selinux_status_open();
static int ksu_selinux_hide_unhook();

static int hide_patch_write_op(int ino, write_op_fn replacement, write_op_fn **slot_out, write_op_fn *orig_out)
{
    write_op_fn *slot;
    write_op_fn fn = replacement;
    int ret;

    if (!selinux_write_op)
        return -ENOSYS;
    slot = &selinux_write_op[ino];
    if (!slot || !*slot)
        return -ENOENT;
    *slot_out = slot;
    if (*slot == replacement) {
        /* Already hooked: never overwrite orig_out with our own handler. */
        if (!*orig_out || *orig_out == replacement)
            return -EBUSY;
        return 0;
    }
    if (*orig_out == replacement) {
        *slot_out = NULL;
        return -EBUSY;
    }
    *orig_out = *slot;
    ret = ksu_patch_text(slot, &fn, sizeof(fn), KSU_PATCH_TEXT_FLUSH_DCACHE);
    if (ret) {
        *slot_out = NULL;
        *orig_out = NULL;
    }
    return ret;
}

static int hide_restore_write_op(write_op_fn **slot, write_op_fn *orig)
{
    write_op_fn orig_fn;
    int ret;

    if (!slot || !*slot || !orig || !*orig)
        return 0;
    orig_fn = *orig;
    ret = ksu_patch_text(*slot, &orig_fn, sizeof(orig_fn), KSU_PATCH_TEXT_FLUSH_DCACHE);
    if (!ret)
        *slot = NULL;
    return ret;
}

static int ksu_selinux_hide_enable()
{
    int ret;
    pr_debug("selinux_hide: init selinux hide\n");
    if (!backup_sepolicy) {
        /* The L1 stock-view layer no longer reads the backup policy. Keep the
         * warning for diagnostics, but do not let a missing snapshot disable
         * the whole feature: all handlers below delegate to native SELinux. */
        pr_warn("no backup sepolicy; continuing with the native stock-view layer\n");
    }
    ret = selinux_hide_init_setxattr();
    if (ret) {
        pr_err("selinux_hide: init: setxattr helpers err: %d\n", ret);
        return ret;
    }
    selinux_write_op = find_kernel_symbol_exact("write_op");
    if (!selinux_write_op) {
        pr_err("selinux_hide: no write_op found!\n");
        return -ENOSYS;
    }
    hook_selinux_status_open();

    security_dump_masked_av_fn = (void *)ksu_resolve_symbol_for_functable_hook("security_dump_masked_av");
    if (!security_dump_masked_av_fn) {
        pr_debug("security_dump_masked_av not found!\n");
    }
    context_struct_compute_av_fn = (void *)ksu_resolve_symbol_for_functable_hook("context_struct_compute_av");
    if (!context_struct_compute_av_fn) {
        pr_debug("context_struct_compute_av not found!\n");
    }
    cap_capable_fn = (void *)find_kernel_symbol_exact("cap_capable");
    if (!cap_capable_fn) {
        pr_warn("cap_capable not found!\n");
    }

    ret = hide_patch_write_op(SEL_CONTEXT, my_write_context, &context_write, &orig_context_write);
    if (ret) {
        pr_err("selinux_hide: init: patch context err: %d\n", ret);
        goto unhook;
    }
    ret = hide_patch_write_op(SEL_ACCESS, my_write_access, &access_write, &orig_access_write);
    if (ret) {
        pr_err("selinux_hide: init: patch access err: %d\n", ret);
        goto unhook;
    }
    ret = hide_patch_write_op(SEL_CREATE, my_write_create, &create_write, &orig_create_write);
    if (ret) {
        pr_err("selinux_hide: init: patch create err: %d\n", ret);
        goto unhook;
    }
    ret = hide_patch_write_op(SEL_RELABEL, my_write_relabel, &relabel_write, &orig_relabel_write);
    if (ret) {
        pr_err("selinux_hide: init: patch relabel err: %d\n", ret);
        goto unhook;
    }
    ret = hide_patch_write_op(SEL_USER, my_write_user, &user_write, &orig_user_write);
    if (ret) {
        pr_err("selinux_hide: init: patch user err: %d\n", ret);
        goto unhook;
    }
    ret = hide_patch_write_op(SEL_MEMBER, my_write_member, &member_write, &orig_member_write);
    if (ret) {
        pr_err("selinux_hide: init: patch member err: %d\n", ret);
        goto unhook;
    }

    sel_transition_ops = (struct file_operations *)find_kernel_symbol_exact("sel_transition_ops");
    if (sel_transition_ops && sel_transition_ops->write) {
        transition_write_fn cur = (transition_write_fn)sel_transition_ops->write;

        transition_write_slot = (void **)&sel_transition_ops->write;
        if (cur == my_write_validatetrans) {
            if (!orig_transition_write) {
                transition_write_slot = NULL;
                ret = -EBUSY;
                goto unhook;
            }
        } else {
            transition_write_fn fn = my_write_validatetrans;

            orig_transition_write = cur;
            ret = ksu_patch_text(transition_write_slot, &fn, sizeof(fn), KSU_PATCH_TEXT_FLUSH_DCACHE);
            if (ret) {
                pr_warn("selinux_hide: init: patch validatetrans err: %d\n", ret);
                orig_transition_write = NULL;
                transition_write_slot = NULL;
                ret = 0;
            }
        }
    } else {
        pr_debug("selinux_hide: sel_transition_ops not found; validatetrans stays native\n");
    }

    // Keep backup once hooks may run, including failed enable attempts
    ksu_selinux_hide_keep_backup = true;
    ret = ksu_lsm_hook(&selinux_setprocattr_hook);
    if (ret) {
        pr_err("selinux_hide: init: selinux_setprocattr_hook err: %d\n", ret);
        goto unhook;
    }

    ret = ksu_lsm_hook(&selinux_inode_setxattr_hook);
    if (ret) {
        pr_err("selinux_hide: init: selinux_inode_setxattr_hook err: %d\n", ret);
        goto unhook;
    }

    ksu_tracer_hide_start();
    return 0;

unhook:
    ret = ksu_selinux_hide_unhook();
    if (ret) {
        /*
         * Part of the surface is still patched. The caller will not set running,
         * and on_boot_completed() frees policy state whenever running is false,
         * so flag the feature as live here to keep any referenced state alive.
         */
        pr_err("selinux_hide: enable failed and the surface is still patched (%d),"
               " keeping backup_sepolicy\n", ret);
        ksu_selinux_hide_running = true;
    }
    return -ENOSYS;
}

/*
 * 返回值只有一个含义：setprocattr 这个 LSM hook 是不是真的摘掉了。
 *
 * ksu_lsm_unhook() 是 void，而且槽位恢复失败时会提前返回——那次提前返回发生在
 * synchronize_rcu() 之前，也不清 hook->entry。所以 entry 非空就是"还在挂着"。
 * 调用方必须据此决定能不能把 ksu_selinux_hide_running 清掉：清早了，
 * on_boot_completed() 那条 drop 就会在 hook 还活着的时候把 backup_sepolicy 释放掉。
 */
static int ksu_selinux_hide_unhook()
{
    int ret;
    int restore_failed = 0;

    ksu_lsm_unhook(&selinux_inode_setxattr_hook);
    ret = hide_restore_write_op(&context_write, &orig_context_write);
    if (ret) {
        pr_err("selinux_hide: exit: restore context err: %d\n", ret);
        restore_failed = 1;
    } else {
        orig_context_write = NULL;
    }
    ret = hide_restore_write_op(&access_write, &orig_access_write);
    if (ret) {
        pr_err("selinux_hide: exit: restore access err: %d\n", ret);
        restore_failed = 1;
    } else {
        orig_access_write = NULL;
    }
    ret = hide_restore_write_op(&create_write, &orig_create_write);
    if (ret) {
        pr_err("selinux_hide: exit: restore create err: %d\n", ret);
        restore_failed = 1;
    } else {
        orig_create_write = NULL;
    }
    ret = hide_restore_write_op(&relabel_write, &orig_relabel_write);
    if (ret) {
        pr_err("selinux_hide: exit: restore relabel err: %d\n", ret);
        restore_failed = 1;
    } else {
        orig_relabel_write = NULL;
    }
    ret = hide_restore_write_op(&user_write, &orig_user_write);
    if (ret) {
        pr_err("selinux_hide: exit: restore user err: %d\n", ret);
        restore_failed = 1;
    } else {
        orig_user_write = NULL;
    }
    ret = hide_restore_write_op(&member_write, &orig_member_write);
    if (ret) {
        pr_err("selinux_hide: exit: restore member err: %d\n", ret);
        restore_failed = 1;
    } else {
        orig_member_write = NULL;
    }
    if (transition_write_slot && orig_transition_write) {
        transition_write_fn orig_tr = orig_transition_write;

        ret = ksu_patch_text(transition_write_slot, &orig_tr, sizeof(orig_tr),
                             KSU_PATCH_TEXT_FLUSH_DCACHE);
        if (ret) {
            pr_err("selinux_hide: exit: restore validatetrans err: %d\n", ret);
            restore_failed = 1;
        } else {
            orig_transition_write = NULL;
            transition_write_slot = NULL;
        }
    }
    if (sel_open_handle_status_slot && orig_sel_open_handle_status) {
        sel_open_handle_status_fn orig_open = orig_sel_open_handle_status;

        ret = ksu_patch_text(sel_open_handle_status_slot, &orig_open, sizeof(orig_open), KSU_PATCH_TEXT_FLUSH_DCACHE);
        if (ret) {
            pr_err("selinux_hide: exit: patch_text sel_open_handle_status err: %d\n", ret);
            restore_failed = 1;
        } else {
            orig_sel_open_handle_status = NULL;
            sel_open_handle_status_slot = NULL;
        }
    }
    ksu_lsm_unhook(&selinux_setprocattr_hook);
    if (selinux_setprocattr_hook.entry || selinux_inode_setxattr_hook.entry) {
        pr_err("selinux_hide: exit: SELinux hook is still installed, keeping backup_sepolicy\n");
        return -EBUSY;
    }
    if (restore_failed) {
        /* Part of the surface could not be restored; stay "running" so nothing frees state
         * the remaining patch still depends on. */
        return -EIO;
    }
    ksu_tracer_hide_stop();
    return 0;
}

static int ksu_selinux_hide_disable()
{
    pr_debug("selinux_hide: exit selinux hide\n");
    return ksu_selinux_hide_unhook();
}

static int selinux_hide_feature_get(u64 *value)
{
    *value = ksu_selinux_hide_enabled ? 1 : 0;
    return 0;
}

static int selinux_hide_feature_set(u64 value)
{
    bool enable = value != 0;
    int ret = 0;
    pr_debug("selinux_hide: set to %d\n", enable);
    mutex_lock(&selinux_hide_mutex);
    ksu_selinux_hide_enabled = enable;
    if (enable) {
        if (!ksu_selinux_hide_running) {
            ret = ksu_selinux_hide_enable();
            if (!ret) {
                ksu_selinux_hide_running = true;
            }
        }
    } else {
        if (ksu_selinux_hide_running) {
            ret = ksu_selinux_hide_disable();
            if (ret) {
                /* hook 没摘掉：keep running so nothing frees the policy under it */
                pr_err("selinux_hide: disable failed (%d), hook stays installed\n", ret);
            } else {
                ksu_selinux_hide_running = false;
            }
        }
    }
    mutex_unlock(&selinux_hide_mutex);
    return ret;
}

static const struct ksu_feature_handler selinux_hide_handler = {
    .feature_id = KSU_FEATURE_SELINUX_HIDE,
    .name = "selinux_hide",
    .get_handler = selinux_hide_feature_get,
    .set_handler = selinux_hide_feature_set,
};

void ksu_selinux_hide_handle_second_stage()
{
    initialize_fake_status();
    // Forced-on by default: auto-enable unless stages fail gracefully.
    mutex_lock(&selinux_hide_mutex);
    if (ksu_selinux_hide_enabled && !ksu_selinux_hide_running && ksu_selinux_hide_enable() == 0)
        ksu_selinux_hide_running = true;
    mutex_unlock(&selinux_hide_mutex);
    // https://github.com/torvalds/linux/blame/e8c2f9fdadee7cbc75134dc463c1e0d856d6e5c7/security/selinux/selinuxfs.c#L2014
    if (fake_status) {
        static_key_disable(&fake_status_initialize_key.key);
    } else {
        pr_debug("selinux_hide: fake status need late initialization\n");
    }
}

void ksu_selinux_hide_handle_post_fs_data()
{
    static_key_disable(&fake_status_initialize_key.key);
    // Retry forced-enable if second stage ran before the stock policy backup was ready.
    mutex_lock(&selinux_hide_mutex);
    if (ksu_selinux_hide_enabled && !ksu_selinux_hide_running && ksu_selinux_hide_enable() == 0)
        ksu_selinux_hide_running = true;
    mutex_unlock(&selinux_hide_mutex);
    if (!fake_status) {
        pr_err("selinux_hide: fake status is not initialized after post-fs-data!\n");
    }
    ksu_avc_spoof_init();
}

/*
 * R-14: late-load never runs on_post_fs_data(), so the normal-boot enable path
 * above is never reached. ksu_selinux_hide_init() already initialized
 * fake_status for xec_late_loaded; this helper runs after the late-load init
 * path has applied the KernelSU rules and cached SIDs, and installs the same
 * context/access/xattr/setprocattr hiding surface (without the lazy-init
 * static key disable that only applies to the normal boot sequence).
 */
void ksu_selinux_hide_handle_late_load(void)
{
    mutex_lock(&selinux_hide_mutex);
    if (ksu_selinux_hide_enabled && !ksu_selinux_hide_running && ksu_selinux_hide_enable() == 0)
        ksu_selinux_hide_running = true;
    mutex_unlock(&selinux_hide_mutex);
    if (!fake_status)
        initialize_fake_status();
    ksu_avc_spoof_init();
}

static void hook_selinux_status_open()
{
    if (orig_sel_open_handle_status)
        return;
    if (!sel_open_handle_status_slot) {
        struct file_operations *ops = find_kernel_symbol_exact("sel_handle_status_ops");
        if (!ops) {
            pr_err("selinux_hide: sel_handle_status_ops not found, fake status will not work\n");
            return;
        }
        sel_open_handle_status_slot = &ops->open;
    }
    sel_open_handle_status_fn new_fn = my_sel_open_handle_status;
    if (*sel_open_handle_status_slot == my_sel_open_handle_status) {
        if (orig_sel_open_handle_status)
            return;
        sel_open_handle_status_slot = NULL;
        return;
    }
    orig_sel_open_handle_status = *sel_open_handle_status_slot;
    int ret = ksu_patch_text(sel_open_handle_status_slot, &new_fn, sizeof(new_fn), KSU_PATCH_TEXT_FLUSH_DCACHE);
    if (ret) {
        pr_err("selinux_hide: init: patch_text sel_open_handle_status err: %d\n", ret);
        sel_open_handle_status_slot = NULL;
        orig_sel_open_handle_status = NULL;
    }
}

void __init ksu_selinux_hide_init()
{
    if (ksu_register_feature_handler(&selinux_hide_handler)) {
        pr_err("Failed to register selinux_hide feature handler\n");
    }
    if (xec_late_loaded) {
        initialize_fake_status();
    } else {
        static_key_enable(&fake_status_initialize_key.key);
    }
    hook_selinux_status_open();
}

void __exit ksu_selinux_hide_exit()
{
    ksu_avc_spoof_exit();
    ksu_tracer_hide_stop();
    mutex_lock(&selinux_hide_mutex);
    if (ksu_selinux_hide_running) {
        if (ksu_selinux_hide_disable() == 0) {
            ksu_selinux_hide_running = false;
        } else {
            pr_err("selinux_hide: exit: hook still installed, leaving the policy alone\n");
        }
    }
    mutex_unlock(&selinux_hide_mutex);
    ksu_unregister_feature_handler(KSU_FEATURE_SELINUX_HIDE);
    mutex_lock(&selinux_state.status_lock);
    /*
     * Only release the page when nothing can reach it any more: the hide surface
     * must be fully restored (no patched call site, no setprocattr hook). A
     * half-restored surface still hands this page out to every opener, and a
     * caller may hold a mapping of it - freeing here would be a use-after-free.
     * Leaking one page at module exit is the cheaper failure.
     */
    if (fake_status && !ksu_selinux_hide_running && !selinux_setprocattr_hook.entry &&
        !selinux_inode_setxattr_hook.entry) {
        __free_page(fake_status);
        fake_status = NULL;
    } else if (fake_status) {
        pr_err("selinux_hide: exit: hiding still reachable, keeping the status page\n");
    }
    mutex_unlock(&selinux_state.status_lock);
}

void ksu_selinux_hide_drop_backup_if_unused()
{
    mutex_lock(&selinux_hide_mutex);
    if (!ksu_selinux_hide_keep_backup && !ksu_selinux_hide_running &&
        !selinux_setprocattr_hook.entry && !selinux_inode_setxattr_hook.entry && backup_sepolicy) {
        pr_debug("selinux_hide is not enabled - drop backup_sepolicy\n");
        sidtab_destroy(backup_sepolicy->sidtab);
        kfree(backup_sepolicy->sidtab);
        ksu_destroy_sepolicy(backup_sepolicy);
        backup_sepolicy = NULL;
    }
    mutex_unlock(&selinux_hide_mutex);
}

/*
 * Caveat:  Mutates scontext.
 */
static int string_to_context_struct(struct policydb *pol, struct policydb *orig_pol, struct sidtab *sidtabp,
                                    struct sidtab *orig_sidtabp, char *scontext, const char *source, u32 source_len,
                                    struct context *ctx, struct context *orig_ctx, u32 policy_generation, u32 def_sid,
                                    int *orig_rc_p)
{
    struct role_datum *role, *orig_role;
    struct type_datum *typdatum, *orig_typdatum;
    struct user_datum *usrdatum, *orig_usrdatum;
    char *scontextp, *p, oldc;
    bool orig_valid = true;
    bool live_valid = true;
    int rc = -EINVAL, orig_rc = -EINVAL;
    int type_is_original;

    context_init(ctx);
    context_init(orig_ctx);

    // split fields once
    // look up both policies
    scontextp = scontext;

    /* Extract the user. */
    p = scontextp;
    while (*p && *p != ':')
        p++;

    if (*p == 0)
        goto out;

    *p++ = 0;

    usrdatum = symtab_search(&pol->p_users, scontextp);
    // Match native early return for an unknown user
    // Scanning later fields would add time based on their length
    if (!usrdatum)
        goto out;
    ctx->user = usrdatum->value;

    orig_usrdatum = symtab_search(&orig_pol->p_users, scontextp);
    if (orig_usrdatum)
        orig_ctx->user = orig_usrdatum->value;
    else
        orig_valid = false;

    /* Extract role. */
    scontextp = p;
    while (*p && *p != ':')
        p++;

    if (*p == 0)
        goto out;

    *p++ = 0;

    role = symtab_search(&pol->p_roles, scontextp);
    // Match native early return for an unknown role before scanning type
    if (!role)
        goto out;
    ctx->role = role->value;

    orig_role = symtab_search(&orig_pol->p_roles, scontextp);
    if (orig_role)
        orig_ctx->role = orig_role->value;
    else
        orig_valid = false;

    /* Extract type. */
    scontextp = p;
    while (*p && *p != ':')
        p++;
    oldc = *p;
    *p++ = 0;

    typdatum = symtab_search(&pol->p_types, scontextp);
    if (!typdatum || typdatum->attribute) {
        live_valid = false;
    } else {
        ctx->type = typdatum->value;
        // Type values stay stable when KSU copies the live policy
        type_is_original = ksu_type_is_original(orig_pol, policy_generation, typdatum->value);
        if (type_is_original < 0) {
            orig_typdatum = symtab_search(&orig_pol->p_types, scontextp);
            if (orig_typdatum && !orig_typdatum->attribute)
                orig_ctx->type = orig_typdatum->value;
            else
                orig_valid = false;
        } else if (type_is_original) {
            orig_ctx->type = typdatum->value;
        } else {
            orig_valid = false;
        }
    }

    if (!live_valid)
        goto out;

    rc = mls_context_to_sid(pol, oldc, p, ctx, sidtabp, def_sid);
    if (orig_valid) {
        if (oldc) {
            size_t offset = p - scontext;

            // restore MLS suffix for live policy
            memcpy(p, source + offset, source_len - offset);
            p[source_len - offset] = '\0';
        }
        // validate live context with live policy
        orig_rc = mls_context_to_sid(orig_pol, oldc, p, orig_ctx, orig_sidtabp, def_sid);
        if (!orig_rc && !policydb_context_isvalid(orig_pol, orig_ctx))
            orig_rc = -EINVAL;
    }

    if (!rc && !policydb_context_isvalid(pol, ctx))
        rc = -EINVAL;
out:
    if (rc) {
        context_destroy(ctx);
        // ignore live result if backup fails
        orig_rc = -EINVAL;
    }
    if (rc || orig_rc)
        context_destroy(orig_ctx);
    *orig_rc_p = orig_rc;
    return rc;
}

KSU_SUSFS_LINKAGE int security_context_to_sid_with_policy(struct selinux_policy *policy, const char *scontext,
                                                          u32 scontext_len, u32 *sid, u32 def_sid, gfp_t gfp_flags,
                                                          u32 *orig_sid_p, int *orig_rc_p)
{
    struct selinux_policy *orig_policy;
    struct policydb *policydb, *orig_policydb;
    struct sidtab *sidtab, *orig_sidtab;
    char *scontext2;
    struct context context, orig_context;
    int rc = 0, orig_rc = -EINVAL;
    u32 orig_sid;

    /* Failed conversions must not expose outputs from an earlier call. */
    *sid = SECSID_NULL;
    if (orig_sid_p)
        *orig_sid_p = SECSID_NULL;
    if (orig_rc_p)
        *orig_rc_p = -EINVAL;

    /* An empty security context is never valid. */
    if (!scontext_len)
        return -EINVAL;

    /* Copy the string to allow changes and ensure a NUL terminator */
    scontext2 = kmemdup_nul(scontext, scontext_len, gfp_flags);
    if (!scontext2) {
        if (orig_rc_p)
            *orig_rc_p = -ENOMEM;
        return -ENOMEM;
    }

    // removed: if (force)
retry:
    rcu_read_lock();
    policydb = &policy->policydb;
    sidtab = policy->sidtab;
    orig_policy = rcu_dereference(selinux_state.policy);
    orig_policydb = &orig_policy->policydb;
    orig_sidtab = orig_policy->sidtab;

    // parse both policies together
    orig_rc = -EINVAL;
    rc = string_to_context_struct(policydb, orig_policydb, sidtab, orig_sidtab, scontext2, scontext, scontext_len,
                                  &context, &orig_context, orig_policy->latest_granting, def_sid, &orig_rc);
    if (rc)
        goto out_unlock;

    // update backup sidtab first
    rc = sidtab_context_to_sid(sidtab, &context, sid);
    context_destroy(&context);
    if (rc) {
        if (!orig_rc)
            context_destroy(&orig_context);
        // backup sidtab is not reloaded
        orig_rc = rc;
        goto out_unlock;
    }

    if (orig_rc)
        goto out_unlock;

    // only sync valid contexts
    // sync to live sidtab
    orig_rc = sidtab_context_to_sid(orig_sidtab, &orig_context, &orig_sid);
    context_destroy(&orig_context);
    if (!orig_rc && orig_sid_p)
        *orig_sid_p = orig_sid;
    if (orig_rc == -ESTALE) {
        // retry after live policy reload
        rcu_read_unlock();
        memcpy(scontext2, scontext, scontext_len);
        scontext2[scontext_len] = '\0';
        goto retry;
    }
out_unlock:
    rcu_read_unlock();
    /* A retry may have already produced a SID before its final failure. */
    if (rc)
        *sid = SECSID_NULL;
    if (orig_rc_p)
        *orig_rc_p = orig_rc;
    kfree(scontext2);
    return rc;
}

/*
 * Caveat:  Mutates scontext.
 */
static int backup_string_to_context_struct(struct policydb *pol, struct policydb *live_pol, struct sidtab *sidtabp,
                                           char *scontext, struct context *ctx, u32 policy_generation, u32 def_sid)
{
    struct role_datum *role;
    struct type_datum *typdatum;
    struct user_datum *usrdatum;
    char *scontextp, *p, oldc;
    int rc = 0, type_is_original;

    context_init(ctx);

    /* Parse the security context. */

    rc = -EINVAL;
    scontextp = scontext;

    /* Extract the user. */
    p = scontextp;
    while (*p && *p != ':')
        p++;

    if (*p == 0)
        goto out;

    *p++ = 0;

    usrdatum = symtab_search(&pol->p_users, scontextp);
    if (!usrdatum)
        goto out;

    ctx->user = usrdatum->value;

    /* Extract role. */
    scontextp = p;
    while (*p && *p != ':')
        p++;

    if (*p == 0)
        goto out;

    *p++ = 0;

    role = symtab_search(&pol->p_roles, scontextp);
    if (!role)
        goto out;
    ctx->role = role->value;

    /* Extract type. */
    scontextp = p;
    while (*p && *p != ':')
        p++;
    oldc = *p;
    *p++ = 0;

    // ksu types fail like unknown types
    typdatum = symtab_search(&pol->p_types, scontextp);
    if (!typdatum || typdatum->attribute)
        goto out;

    type_is_original = ksu_type_is_original(live_pol, policy_generation, typdatum->value);
    if (type_is_original <= 0) {
        rc = -EAGAIN;
        goto out;
    }

    ctx->type = typdatum->value;

    rc = mls_context_to_sid(pol, oldc, p, ctx, sidtabp, def_sid);
    if (rc)
        goto out;

    /* Check the validity of the new context. */
    // user, role and original type values are the same in both policies
    rc = -EINVAL;
    if (!policydb_context_isvalid(pol, ctx) || !policydb_context_isvalid(live_pol, ctx))
        goto out;
    rc = 0;
out:
    if (rc)
        context_destroy(ctx);
    return rc;
}

// parse once like security_context_to_sid(), -EAGAIN if the type mark is stale
static int security_context_to_sid_live(const char *scontext, u32 scontext_len, u32 *sid)
{
    struct selinux_policy *policy;
    struct context context;
    char *scontext2;
    u32 backup_sid;
    int rc;

    *sid = SECSID_NULL;

    /* An empty security context is never valid. */
    if (!scontext_len)
        return -EINVAL;

    /* Copy the string to allow changes and ensure a NUL terminator */
    scontext2 = kmemdup_nul(scontext, scontext_len, GFP_KERNEL);
    if (!scontext2)
        return -ENOMEM;

retry:
    rcu_read_lock();
    policy = rcu_dereference(selinux_state.policy);
    rc = backup_string_to_context_struct(&backup_sepolicy->policydb, &policy->policydb, backup_sepolicy->sidtab,
                                         scontext2, &context, policy->latest_granting, SECSID_NULL);
    if (rc)
        goto out_unlock;

    // update backup sidtab first
    rc = sidtab_context_to_sid(backup_sepolicy->sidtab, &context, &backup_sid);
    if (!rc)
        rc = sidtab_context_to_sid(policy->sidtab, &context, sid);
    context_destroy(&context);
    if (rc == -ESTALE) {
        // retry after live policy reload
        rcu_read_unlock();
        memcpy(scontext2, scontext, scontext_len);
        scontext2[scontext_len] = '\0';
        goto retry;
    }
out_unlock:
    rcu_read_unlock();
    if (rc)
        *sid = SECSID_NULL;
    kfree(scontext2);
    return rc;
}

/*
 * Write the security context string representation of
 * the context structure `context' into a dynamically
 * allocated string of the correct size.  Set `*scontext'
 * to point to this string and set `*scontext_len' to
 * the length of the string.
 */
static int context_struct_to_string(struct policydb *p, struct context *context, char **scontext, u32 *scontext_len)
{
    char *scontextp;

    if (scontext)
        *scontext = NULL;
    *scontext_len = 0;

    if (context->len) {
        *scontext_len = context->len;
        if (scontext) {
            *scontext = kstrdup(context->str, GFP_ATOMIC);
            if (!(*scontext))
                return -ENOMEM;
        }
        return 0;
    }

    /* Compute the size of the context. */
    *scontext_len += strlen(sym_name(p, SYM_USERS, context->user - 1)) + 1;
    *scontext_len += strlen(sym_name(p, SYM_ROLES, context->role - 1)) + 1;
    *scontext_len += strlen(sym_name(p, SYM_TYPES, context->type - 1)) + 1;
    *scontext_len += mls_compute_context_len(p, context);

    if (!scontext)
        return 0;

    /* Allocate space for the context; caller must free this space. */
    scontextp = kmalloc(*scontext_len, GFP_ATOMIC);
    if (!scontextp)
        return -ENOMEM;
    *scontext = scontextp;

    /*
     * Copy the user name, role name and type name into the context.
     */
    scontextp += sprintf(scontextp, "%s:%s:%s", sym_name(p, SYM_USERS, context->user - 1),
                         sym_name(p, SYM_ROLES, context->role - 1), sym_name(p, SYM_TYPES, context->type - 1));

    mls_sid_to_context(p, context, &scontextp);

    *scontextp = 0;

    return 0;
}

static int sidtab_entry_to_string(struct policydb *p, struct sidtab *sidtab, struct sidtab_entry *entry,
                                  char **scontext, u32 *scontext_len)
{
    int rc = sidtab_sid2str_get(sidtab, entry, scontext, scontext_len);

    if (rc != -ENOENT)
        return rc;

    rc = context_struct_to_string(p, &entry->context, scontext, scontext_len);
    if (!rc && scontext)
        sidtab_sid2str_put(sidtab, entry, *scontext, *scontext_len);
    return rc;
}

KSU_SUSFS_LINKAGE int security_sid_to_context_with_policy(struct selinux_policy *policy, u32 sid, char **scontext,
                                                          u32 *scontext_len)
{
    struct policydb *policydb;
    struct sidtab *sidtab;
    struct sidtab_entry *entry;
    int rc = 0;

    if (scontext)
        *scontext = NULL;
    *scontext_len = 0;

    // removed: if (!selinux_initialized())
    // removed: rcu lock
    policydb = &policy->policydb;
    sidtab = policy->sidtab;

    // removed: force
    entry = sidtab_search_entry(sidtab, sid);
    if (!entry) {
        pr_err("SELinux: %s:  unrecognized SID %d\n", __func__, sid);
        rc = -EINVAL;
        goto out_unlock;
    }
    // removed: only_invalid

    rc = sidtab_entry_to_string(policydb, sidtab, entry, scontext, scontext_len);

out_unlock:
    return rc;
}

static void avd_init(struct selinux_policy *policy, struct av_decision *avd)
{
    avd->allowed = 0;
    avd->auditallow = 0;
    avd->auditdeny = 0xffffffff;
    if (policy)
        avd->seqno = policy->latest_granting;
    else
        avd->seqno = 0;
    avd->flags = 0;
}

static void context_struct_compute_av(struct policydb *policydb, struct context *scontext, struct context *tcontext,
                                      u16 tclass, struct av_decision *avd, struct extended_perms *xperms);

/*
 * security_boundary_permission - drops violated permissions
 * on boundary constraint.
 */
static void __nocfi type_attribute_bounds_av(struct policydb *policydb, struct context *scontext,
                                             struct context *tcontext, u16 tclass, struct av_decision *avd)
{
    struct context lo_scontext;
    struct context lo_tcontext, *tcontextp = tcontext;
    struct av_decision lo_avd;
    struct type_datum *source;
    struct type_datum *target;
    u32 masked = 0;

    source = policydb->type_val_to_struct[scontext->type - 1];
    BUG_ON(!source);

    if (!source->bounds)
        return;

    target = policydb->type_val_to_struct[tcontext->type - 1];
    BUG_ON(!target);

    memset(&lo_avd, 0, sizeof(lo_avd));

    memcpy(&lo_scontext, scontext, sizeof(lo_scontext));
    lo_scontext.type = source->bounds;

    if (target->bounds) {
        memcpy(&lo_tcontext, tcontext, sizeof(lo_tcontext));
        lo_tcontext.type = target->bounds;
        tcontextp = &lo_tcontext;
    }

    context_struct_compute_av(policydb, &lo_scontext, tcontextp, tclass, &lo_avd, NULL);

    masked = ~lo_avd.allowed & avd->allowed;

    if (likely(!masked))
        return; /* no masked permission */

    /* mask violated permissions */
    avd->allowed &= ~masked;

    /* audit masked permissions */
    if (security_dump_masked_av_fn)
        security_dump_masked_av_fn(policydb, scontext, tcontext, tclass, masked, "bounds");
}

/*
 * Return the boolean value of a constraint expression
 * when it is applied to the specified source and target
 * security contexts.
 *
 * xcontext is a special beast...  It is used by the validatetrans rules
 * only.  For these rules, scontext is the context before the transition,
 * tcontext is the context after the transition, and xcontext is the context
 * of the process performing the transition.  All other callers of
 * constraint_expr_eval should pass in NULL for xcontext.
 */
static int constraint_expr_eval(struct policydb *policydb, struct context *scontext, struct context *tcontext,
                                struct context *xcontext, struct constraint_expr *cexpr)
{
    u32 val1, val2;
    struct context *c;
    struct role_datum *r1, *r2;
    struct mls_level *l1, *l2;
    struct constraint_expr *e;
    int s[CEXPR_MAXDEPTH];
    int sp = -1;

    for (e = cexpr; e; e = e->next) {
        switch (e->expr_type) {
        case CEXPR_NOT:
            BUG_ON(sp < 0);
            s[sp] = !s[sp];
            break;
        case CEXPR_AND:
            BUG_ON(sp < 1);
            sp--;
            s[sp] &= s[sp + 1];
            break;
        case CEXPR_OR:
            BUG_ON(sp < 1);
            sp--;
            s[sp] |= s[sp + 1];
            break;
        case CEXPR_ATTR:
            if (sp == (CEXPR_MAXDEPTH - 1))
                return 0;
            switch (e->attr) {
            case CEXPR_USER:
                val1 = scontext->user;
                val2 = tcontext->user;
                break;
            case CEXPR_TYPE:
                val1 = scontext->type;
                val2 = tcontext->type;
                break;
            case CEXPR_ROLE:
                val1 = scontext->role;
                val2 = tcontext->role;
                r1 = policydb->role_val_to_struct[val1 - 1];
                r2 = policydb->role_val_to_struct[val2 - 1];
                switch (e->op) {
                case CEXPR_DOM:
                    s[++sp] = ebitmap_get_bit(&r1->dominates, val2 - 1);
                    continue;
                case CEXPR_DOMBY:
                    s[++sp] = ebitmap_get_bit(&r2->dominates, val1 - 1);
                    continue;
                case CEXPR_INCOMP:
                    s[++sp] =
                        (!ebitmap_get_bit(&r1->dominates, val2 - 1) && !ebitmap_get_bit(&r2->dominates, val1 - 1));
                    continue;
                default:
                    break;
                }
                break;
            case CEXPR_L1L2:
                l1 = &(scontext->range.level[0]);
                l2 = &(tcontext->range.level[0]);
                goto mls_ops;
            case CEXPR_L1H2:
                l1 = &(scontext->range.level[0]);
                l2 = &(tcontext->range.level[1]);
                goto mls_ops;
            case CEXPR_H1L2:
                l1 = &(scontext->range.level[1]);
                l2 = &(tcontext->range.level[0]);
                goto mls_ops;
            case CEXPR_H1H2:
                l1 = &(scontext->range.level[1]);
                l2 = &(tcontext->range.level[1]);
                goto mls_ops;
            case CEXPR_L1H1:
                l1 = &(scontext->range.level[0]);
                l2 = &(scontext->range.level[1]);
                goto mls_ops;
            case CEXPR_L2H2:
                l1 = &(tcontext->range.level[0]);
                l2 = &(tcontext->range.level[1]);
                goto mls_ops;
            mls_ops:
                switch (e->op) {
                case CEXPR_EQ:
                    s[++sp] = mls_level_eq(l1, l2);
                    continue;
                case CEXPR_NEQ:
                    s[++sp] = !mls_level_eq(l1, l2);
                    continue;
                case CEXPR_DOM:
                    s[++sp] = mls_level_dom(l1, l2);
                    continue;
                case CEXPR_DOMBY:
                    s[++sp] = mls_level_dom(l2, l1);
                    continue;
                case CEXPR_INCOMP:
                    s[++sp] = mls_level_incomp(l2, l1);
                    continue;
                default:
                    BUG();
                    return 0;
                }
                break;
            default:
                BUG();
                return 0;
            }

            switch (e->op) {
            case CEXPR_EQ:
                s[++sp] = (val1 == val2);
                break;
            case CEXPR_NEQ:
                s[++sp] = (val1 != val2);
                break;
            default:
                BUG();
                return 0;
            }
            break;
        case CEXPR_NAMES:
            if (sp == (CEXPR_MAXDEPTH - 1))
                return 0;
            c = scontext;
            if (e->attr & CEXPR_TARGET)
                c = tcontext;
            else if (e->attr & CEXPR_XTARGET) {
                c = xcontext;
                if (!c) {
                    BUG();
                    return 0;
                }
            }
            if (e->attr & CEXPR_USER)
                val1 = c->user;
            else if (e->attr & CEXPR_ROLE)
                val1 = c->role;
            else if (e->attr & CEXPR_TYPE)
                val1 = c->type;
            else {
                BUG();
                return 0;
            }

            switch (e->op) {
            case CEXPR_EQ:
                s[++sp] = ebitmap_get_bit(&e->names, val1 - 1);
                break;
            case CEXPR_NEQ:
                s[++sp] = !ebitmap_get_bit(&e->names, val1 - 1);
                break;
            default:
                BUG();
                return 0;
            }
            break;
        default:
            BUG();
            return 0;
        }
    }

    BUG_ON(sp != 0);
    return s[0];
}

/*
 * Compute access vectors and extended permissions based on a context
 * structure pair for the permissions in a particular class.
 */
static void context_struct_compute_av(struct policydb *policydb, struct context *scontext, struct context *tcontext,
                                      u16 tclass, struct av_decision *avd, struct extended_perms *xperms)
{
    struct constraint_node *constraint;
    struct role_allow *ra;
    struct avtab_key avkey;
    struct avtab_node *node;
    struct class_datum *tclass_datum;
    struct ebitmap *sattr, *tattr;
    struct ebitmap_node *snode, *tnode;
    unsigned int i, j;

    avd->allowed = 0;
    avd->auditallow = 0;
    avd->auditdeny = 0xffffffff;
    if (xperms) {
        memset(&xperms->drivers, 0, sizeof(xperms->drivers));
        xperms->len = 0;
    }

    if (unlikely(!tclass || tclass > policydb->p_classes.nprim)) {
        pr_warn_ratelimited("SELinux:  Invalid class %u\n", tclass);
        return;
    }

    tclass_datum = policydb->class_val_to_struct[tclass - 1];

    /*
     * If a specific type enforcement rule was defined for
     * this permission check, then use it.
     */
    avkey.target_class = tclass;
    avkey.specified = AVTAB_AV | AVTAB_XPERMS;
    sattr = &policydb->type_attr_map_array[scontext->type - 1];
    tattr = &policydb->type_attr_map_array[tcontext->type - 1];
    ebitmap_for_each_positive_bit(sattr, snode, i)
    {
        ebitmap_for_each_positive_bit(tattr, tnode, j)
        {
            avkey.source_type = i + 1;
            avkey.target_type = j + 1;
            for (node = avtab_search_node(&policydb->te_avtab, &avkey); node;
                 node = avtab_search_node_next(node, avkey.specified)) {
                if (node->key.specified == AVTAB_ALLOWED)
                    avd->allowed |= node->datum.u.data;
                else if (node->key.specified == AVTAB_AUDITALLOW)
                    avd->auditallow |= node->datum.u.data;
                else if (node->key.specified == AVTAB_AUDITDENY)
                    avd->auditdeny &= node->datum.u.data;
                else if (xperms && (node->key.specified & AVTAB_XPERMS))
                    services_compute_xperms_drivers(xperms, node);
            }

            /* Check conditional av table for additional permissions */
            cond_compute_av(&policydb->te_cond_avtab, &avkey, avd, xperms);
        }
    }

    /*
     * Remove any permissions prohibited by a constraint (this includes
     * the MLS policy).
     */
    constraint = tclass_datum->constraints;
    while (constraint) {
        if ((constraint->permissions & (avd->allowed)) &&
            !constraint_expr_eval(policydb, scontext, tcontext, NULL, constraint->expr)) {
            avd->allowed &= ~(constraint->permissions);
        }
        constraint = constraint->next;
    }

    /*
     * If checking process transition permission and the
     * role is changing, then check the (current_role, new_role)
     * pair.
     */
    if (tclass == policydb->process_class && (avd->allowed & policydb->process_trans_perms) &&
        scontext->role != tcontext->role) {
        for (ra = policydb->role_allow; ra; ra = ra->next) {
            if (scontext->role == ra->role && tcontext->role == ra->new_role)
                break;
        }
        if (!ra)
            avd->allowed &= ~policydb->process_trans_perms;
    }

    /*
     * If the given source and target types have boundary
     * constraint, lazy checks have to mask any violated
     * permission and notice it to userspace via audit.
     */
    type_attribute_bounds_av(policydb, scontext, tcontext, tclass, avd);
}

KSU_SUSFS_LINKAGE void __nocfi security_compute_av_user_with_policy(struct selinux_policy *policy, u32 ssid, u32 tsid,
                                                                    u16 tclass, struct av_decision *avd)
{
    struct policydb *policydb;
    struct sidtab *sidtab;
    struct context *scontext = NULL, *tcontext = NULL;

    // remove: rcu lock
    avd_init(policy, avd);
    // remove: if (!selinux_initialized())

    policydb = &policy->policydb;
    sidtab = policy->sidtab;

    scontext = sidtab_search(sidtab, ssid);
    if (!scontext) {
        pr_err("SELinux: %s:  unrecognized SID %d\n", __func__, ssid);
        goto out;
    }

    /* permissive domain? */
    if (ebitmap_get_bit(&policydb->permissive_map, scontext->type))
        avd->flags |= AVD_FLAGS_PERMISSIVE;

    tcontext = sidtab_search(sidtab, tsid);
    if (!tcontext) {
        pr_err("SELinux: %s:  unrecognized SID %d\n", __func__, tsid);
        goto out;
    }

    if (unlikely(!tclass)) {
        if (policydb->allow_unknown)
            goto allow;
        goto out;
    }

    if (context_struct_compute_av_fn) {
        context_struct_compute_av_fn(policydb, scontext, tcontext, tclass, avd, NULL);
    } else {
        context_struct_compute_av(policydb, scontext, tcontext, tclass, avd, NULL);
    }
out:
    return;
allow:
    avd->allowed = 0xffffffff;
    goto out;
}
