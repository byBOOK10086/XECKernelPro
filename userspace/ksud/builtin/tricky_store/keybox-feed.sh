#!/system/bin/sh
# Carrier-owned update transaction. Source after engineconf.sh.
# FD 9 is separate from service worker FD 8; closing this subshell releases it.
keybox_lock() {
    exec 9>"$RUNTIME/.keybox-update.lock" || return 1
    if command -v flock >/dev/null 2>&1; then
        flock -n 9
    else
        local bb
        bb=$(_busybox_bin) || return 1
        "$bb" flock -n 9
    fi
}

feed_status() {
    local previous
    previous=$(cut -d' ' -f2- "$RUNTIME/.keybox-feed.status" 2>/dev/null)
    [ "$previous" = "$*" ] && return 0
    printf '%s %s\n' "$(date +%s)" "$*" > "$RUNTIME/.keybox-feed.status.tmp" &&
        mv -f "$RUNTIME/.keybox-feed.status.tmp" "$RUNTIME/.keybox-feed.status"
    log_line "INFO keybox feed: $*"
}

feed_sha() {
    [ -f "$1" ] || return 1
    local hash
    hash=$(sha256sum "$1" 2>/dev/null) || return 1
    hash=${hash%% *}
    [ "${#hash}" = 64 ] || return 1
    case "$hash" in *[!0-9a-f]*) return 1 ;; esac
    printf '%s\n' "$hash"
}

# Never undo a concurrent user edit. Journal remains if recovery cannot finish.
feed_recover() {
    local pending live_sha old_sha
    [ -f "$RUNTIME/.keybox-feed.pending" ] || return 0
    pending=$(cat "$RUNTIME/.keybox-feed.pending")
    live_sha=$(feed_sha "$RUNTIME/keybox.xml") || return 1
    old_sha=$(feed_sha "$RUNTIME/.keybox-feed.backup") || return 1
    if [ "$live_sha" = "$pending" ]; then
        cp -p "$RUNTIME/.keybox-feed.backup" "$RUNTIME/.keybox-feed.restore" &&
            mv -f "$RUNTIME/.keybox-feed.restore" "$RUNTIME/keybox.xml" || return 1
    elif [ "$live_sha" != "$old_sha" ]; then
        feed_status user-edit-preserved
        rm -f "$RUNTIME/.keybox-feed.pending"
        return 0
    fi
    _mirror_keybox_unlocked || { feed_status rollback-mirror-failed; return 1; }
    if [ -f "$RUNTIME/.keybox-feed.owner-backup" ]; then
        cp -f "$RUNTIME/.keybox-feed.owner-backup" "$RUNTIME/.keybox_feed.installed" || return 1
    else
        rm -f "$RUNTIME/.keybox_feed.installed"
    fi
    rm -f "$RUNTIME/.keybox-feed.pending"
    feed_status files-restored-runtime-unconfirmed
}

mirror_keybox() (
    keybox_lock || return 1
    feed_recover || return 1
    _mirror_keybox_unlocked
)

# The validator emits formatted JSON. Require every entry to be valid, private-key
# matched and Google-rooted, not just any matching text in a failed report.
feed_validate() {
    local report="$1.report"
    timeout 30 "$ta" keybox validate "$1" > "$report" 2>/dev/null || return 1
    awk '
        /"ok"[[:space:]]*:/ { oks++; if ($0 !~ /:[[:space:]]*true[[:space:]]*,?[[:space:]]*$/) bad=1 }
        /"root_type"[[:space:]]*:/ { roots++; if ($0 !~ /:[[:space:]]*"google(_rkp)?"[[:space:]]*,?[[:space:]]*$/) bad=1 }
        /"key_match"[[:space:]]*:/ { matches++; if ($0 !~ /:[[:space:]]*"matched"[[:space:]]*,?[[:space:]]*$/) bad=1 }
        /"keybox_index"[[:space:]]*:/ { boxes++; if ($0 !~ /:[[:space:]]*1[[:space:]]*,?[[:space:]]*$/) bad=1 }
        /"leaf_days_left"[[:space:]]*:/ { days++; v=$0; sub(/^.*:[[:space:]]*/,"",v); sub(/,[[:space:]]*$/,"",v); if (v !~ /^[0-9]+$/ || v+0 < 1) bad=1 }
        END { exit !(!bad && days==1 && roots>0 && matches==roots && boxes==roots && oks==roots+1) }
    ' "$report"
}

# 允许的下载源：HTTPS 一律可以；明文 HTTP 只放行"我们自己的国内镜像"白名单主机
# （XEC_KEYBOX_HTTP_HOSTS，默认 42.193.123.248）。上游 GitHub 永远不走明文。
# 2026-11-29：用户确认没有可用的 HTTPS 源，而"当日换箱"是防过期最有效的一环，
# 所以对自有镜像放开 HTTP；接受的代价是能改包的中人最多塞进另一份**通过完整
# 校验**的箱子（链验签/全链有效期/私钥匹配/Google 根/未吊销/剩余 >= KEYBOX_FEED_MIN_DAYS），
# 且不会降级、不会覆盖用户自管箱子。要彻底关掉联网，把 XEC_KEYBOX_FEEDS 设为空。
_xec_url_allowed() {
    local _url="$1" _host
    case "$_url" in
        https://*) return 0 ;;
        http://*)
            _host=${_url#http://}
            _host=${_host%%/*}
            _host=${_host%%:*}
            case " ${XEC_KEYBOX_HTTP_HOSTS:-} " in
                *" $_host "*) return 0 ;;
            esac
            return 1
            ;;
    esac
    return 1
}

feed_download() {
    _xec_url_allowed "$1" || return 1
    local bb
    bb=$(_busybox_bin 2>/dev/null)
    if [ -n "$bb" ]; then
        "$bb" wget -q -T 30 -O "$2" "$1" 2>/dev/null && return 0
    fi
    command -v curl >/dev/null 2>&1 || return 1
    case "$1" in
        https://*)
            curl -fsSL --proto '=https' --proto-redir '=https' --connect-timeout 10 \
                --max-time 30 --max-filesize 1048576 -o "$2" "$1" 2>/dev/null
            ;;
        *)
            curl -fsSL --proto '=http,https' --proto-redir '=http,https' --connect-timeout 10 \
                --max-time 30 --max-filesize 1048576 -o "$2" "$1" 2>/dev/null
            ;;
    esac
}
refresh_keybox_if_stale() (
    keybox_lock || return 1
    feed_recover || return 1
    local live="$RUNTIME/keybox.xml" live_sha ship_sha own_sha health now stamp age ta url bb
    local raw xml work candidate saw_allowed=0 payload payload_sha pick pick_days= pick_root= pick_role=
    local live_days=0 live_ok=0 boxes=0 report_now
    # A user-owned box is never replaced, and every source must pass _xec_url_allowed.
    [ ! -f "$RUNTIME/.keybox-user-managed" ] || { feed_status custom-preserved; return 0; }
    for url in $XEC_KEYBOX_FEEDS; do _xec_url_allowed "$url" && saw_allowed=1; done
    [ "$saw_allowed" = 1 ] || { feed_status blocked-no-allowed-source; return 1; }
    live_sha=$(feed_sha "$live") || { feed_status hash-unavailable; return 1; }
    ship_sha=$(feed_sha "$MODPATH/keybox.xml")
    own_sha=$(cat "$RUNTIME/.keybox_feed.installed" 2>/dev/null)
    # Migrate legacy 16-digit ownership stamps only when they match the live hash.
    if [ "${#own_sha}" = 16 ] && [ "${live_sha%????????????????????????????????????????????????}" = "$own_sha" ]; then
        own_sha=$live_sha
    fi
    if [ "$live_sha" != "$ship_sha" ] && [ "$live_sha" != "$own_sha" ]; then
        feed_status custom-preserved
        return 0
    fi
    ta=$(_ta_enhanced_bin) || { feed_status validator-unavailable; return 1; }
    command -v timeout >/dev/null 2>&1 || { feed_status timeout-unavailable; return 1; }
    health=$(_keybox_health_line) || { feed_status health-unknown; return 1; }
    set -- $health
    case "${1:-}" in 0|1) : ;; *) feed_status health-unknown; return 1 ;; esac
    case "${2:-}" in ''|*[!0-9-]*) feed_status health-unknown; return 1 ;; esac
    live_ok=${1:-0}
    live_days=${2:--1}
    # $3 = health 报的根类型。2026-11-30 现场事故：随包池在主箱 <1 天时切到长期
    # 回退箱（google 传统根，非 RKP），但它剩余 1000+ 天，旧的"只剩 10 天才联网"
    # 判断会永远不再刷新——上游换新 RKP 箱后设备也拿不到，白白卡在旧箱上。
    # 所以：当前 live 不是 google_rkp 时，即便天数很多也要按小时轮询镜像找新 RKP 箱。
    live_root=${3:-unknown}
    # 现在的箱子还健康、且已经是 RKP 根时完全不联网：换箱会换 keybox identity，
    # 能不动就不动。
    [ "$live_ok" = 1 ] && [ "$live_days" -gt 10 ] && [ "$live_root" = "google_rkp" ] && return 0
    now=$(date +%s)
    stamp=$(cat "$RUNTIME/.keybox_feed.stamp" 2>/dev/null)
    case "$stamp" in ''|*[!0-9]*) stamp=0 ;; esac
    age=$((now - stamp))
    [ "$age" -lt 0 ] || [ "$age" -ge 3600 ] || return 0
    printf '%s\n' "$now" > "$RUNTIME/.keybox_feed.stamp"
    work=$(mktemp -d "$RUNTIME/.keybox-feed.XXXXXX") || return 1
    trap 'rm -rf "$work"' EXIT
    trap 'exit 1' HUP INT TERM
    raw="$work/raw"; xml="$work/keybox.xml"
    bb=$(_busybox_bin 2>/dev/null)
    for url in $XEC_KEYBOX_FEEDS; do
        _xec_url_allowed "$url" || continue
        rm -f "$raw" "$xml" "$work/sel.xml"
        feed_download "$url" "$raw" || continue
        [ -s "$raw" ] && [ "$(wc -c < "$raw")" -le 1048576 ] || continue
        if grep -q '<AndroidAttestation' "$raw"; then
            cp "$raw" "$xml" || continue
        else
            if [ -n "$bb" ]; then
                "$bb" base64 -d "$raw" > "$xml" 2>/dev/null || continue
            else
                base64 -d "$raw" > "$xml" 2>/dev/null || continue
            fi
        fi
        # 镜像给的是"池"（当期箱 + 长期回退箱）：先挑一份现在能用的单箱再校验，
        # 否则只要其中一份过期整份就被拒——这正是旧实现换不动箱的原因。
        # 单箱镜像也必须走同一个选择器：吊销名单（keybox-denylist.txt）只在
        # _xec_box_usable 里检查，绕过去就会把已吊销的单箱装进 live。
        # 选择器失败就**直接放弃这个源**，不能再退回"整份 feed_validate"——那条路径
        # 不查吊销名单，等于给已吊销的箱子开后门。
        payload="$xml"
        pick=
        pick_days=; pick_root=; pick_role=
        boxes=$(grep -c '<Keybox' "$xml" 2>/dev/null)
        case "$boxes" in ''|*[!0-9]*) boxes=0 ;; esac
        if [ "$boxes" -ge 1 ]; then
            pick=$(_xec_pick_box "$xml" "$work/sel.xml" "$work" 2>/dev/null) || pick=
            if [ -z "$pick" ]; then
                feed_status candidate-unusable
                continue
            fi
            payload="$work/sel.xml"
            set -- $pick
            pick_days=${1:--999}; pick_root=${2:-unknown}; pick_role=${3:-box}
            if ! { [ "$pick_days" -ge "$KEYBOX_FEED_MIN_DAYS" ] 2>/dev/null; }; then
                feed_status candidate-too-short
                continue
            fi
        fi
        cmp -s "$payload" "$live" && continue
        feed_validate "$payload" || continue
        candidate=$(feed_sha "$payload") || continue
        # 防降级：新箱的剩余天数必须明显更好，否则装上只会多一次 identity 变更。
        # 例外（2026-11-30）：候选是 RKP 根、当前 live 不是 RKP 时允许升级——新的
        # RKP 箱天数通常远少于长期回退箱，但它才是 3.0.0 TEE 检测认可的正规硬件链；
        # 旧回退箱只应作为上游断供时的临时状态，一旦有 RKP 箱必须换过去。
        if [ -n "$pick_days" ] && [ "$live_ok" = 1 ] && \
           [ "$pick_days" -le $((live_days + KEYBOX_IMPROVE_DAYS)) ] 2>/dev/null && \
           ! { [ "$pick_root" = "google_rkp" ] && [ "$live_root" != "google_rkp" ]; }; then
            feed_status no-better-candidate
            return 0
        fi
        candidate=$(feed_sha "$payload") || continue
        [ "$(feed_sha "$live")" = "$live_sha" ] || { feed_status concurrent-edit-preserved; return 1; }
        cp -p "$live" "$RUNTIME/.keybox-feed.backup" || return 1
        rm -f "$RUNTIME/.keybox-feed.owner-backup"
        if [ -f "$RUNTIME/.keybox_feed.installed" ]; then
            cp -p "$RUNTIME/.keybox_feed.installed" "$RUNTIME/.keybox-feed.owner-backup" || return 1
        fi
        printf '%s\n' "$candidate" > "$RUNTIME/.keybox-feed.pending" || return 1
        cp -f "$payload" "$work/live.new" && chmod 644 "$work/live.new" || { feed_recover; return 1; }
        mv -f "$work/live.new" "$live" || { feed_recover; return 1; }
        if ! _mirror_keybox_unlocked; then feed_recover; return 1; fi
        printf '%s\n' "$candidate" > "$RUNTIME/.keybox_feed.installed" || { feed_recover; return 1; }
        rm -f "$RUNTIME/.keybox-feed.pending"
        printf '%s\n' "$now" > "$RUNTIME/.keybox-feed.last-install"
        # 记录"现在生效的是哪份箱子"（健康度重算一次；离线、不联网）。
        report_now=$(_keybox_health_line) || report_now=
        if [ -n "$report_now" ]; then
            set -- $report_now
            _keybox_stamp_write "$candidate" "${2:--999}" "${3:-unknown}" "feed" "feed" "$(feed_sha "$MODPATH/keybox.xml")"
        else
            _keybox_stamp_write "$candidate" "${pick_days:--999}" "${pick_root:-unknown}" "feed" "feed" "$(feed_sha "$MODPATH/keybox.xml")"
        fi
        # Upstream exposes no identity-bound load acknowledgement. Do not claim ready.
        feed_status installed-runtime-unconfirmed
        return 0
    done
    # Community fallback (2026-12-01): every configured mirror source was
    # rejected, but public catalogs keep rotating short-lived RKP boxes. Only a
    # box that our own validator + denylist accepts is installed, and only when
    # the live copy is still what the caller observed (no concurrent edits).
    if [ -f "$MODPATH/keybox-community.sh" ]; then
        community="$work/community"
        rm -rf "$community"
        community_report=$(sh "$MODPATH/keybox-community.sh" "$community" 2>/dev/null) || community_report=
        if [ -n "$community_report" ] && [ -s "$community/keybox.xml" ]; then
            set -- $community_report
            pick_days=${2:--999}
            pick_root=${3:-unknown}
            pick_role=${4:-community}
            payload="$community/keybox.xml"
            if cmp -s "$payload" "$live"; then
                feed_status community-current
                return 0
            fi
            if feed_validate "$payload"; then
                candidate=$(feed_sha "$payload") || candidate=
                if [ -n "$candidate" ] && [ "$(feed_sha "$live")" = "$live_sha" ]; then
                    cp -p "$live" "$RUNTIME/.keybox-feed.backup" || return 1
                    rm -f "$RUNTIME/.keybox-feed.owner-backup"
                    if [ -f "$RUNTIME/.keybox_feed.installed" ]; then
                        cp -p "$RUNTIME/.keybox_feed.installed" "$RUNTIME/.keybox-feed.owner-backup" || return 1
                    fi
                    printf '%s\n' "$candidate" > "$RUNTIME/.keybox-feed.pending" || return 1
                    cp -f "$payload" "$work/live.new" && chmod 644 "$work/live.new" || { feed_recover; return 1; }
                    mv -f "$work/live.new" "$live" || { feed_recover; return 1; }
                    _mirror_keybox_unlocked || { feed_recover; return 1; }
                    printf '%s\n' "$candidate" > "$RUNTIME/.keybox_feed.installed" || { feed_recover; return 1; }
                    rm -f "$RUNTIME/.keybox-feed.pending"
                    printf '%s\n' "$now" > "$RUNTIME/.keybox-feed.last-install"
                    report_now=$(_keybox_health_line) || report_now=
                    if [ -n "$report_now" ]; then
                        set -- $report_now
                        _keybox_stamp_write "$candidate" "${2:--999}" "${3:-unknown}" "community" "community" "$(feed_sha "$MODPATH/keybox.xml")"
                    else
                        _keybox_stamp_write "$candidate" "$pick_days" "$pick_root" "community" "community" "$(feed_sha "$MODPATH/keybox.xml")"
                    fi
                    log_line "INFO keybox: installed community fallback ($pick_role $pick_days d root=$pick_root)"
                    feed_status installed-runtime-unconfirmed
                    return 0
                fi
            fi
        fi
    fi
    feed_status no-usable-candidate
    return 1
)

# ---------------------------------------------------------------------------
# 多箱选择 + 吊销名单（2026-11-29）
#
# 背景（31453 事故的下一层）：内置 keybox 的叶子只有 12~14 天寿命，上游一换代、
# 旧箱一过期，engineconf 的验机工具路由就判 off，检测工具改拿设备真实 TEE，
# Maple 的 TEE/启动状态矛盾项必红。修法不是"再赌一个箱子"，而是让载体同时持有
# 多份候选、每次开机与周期性巡检都选一份**现在就能用**的：
#
#   * 随包带的是一个池（$MODPATH/keybox.xml，可含多份 <Keybox>）：
#     第一份=当期上游箱（RKP，短命），最后一份=长期回退箱（长命、未被吊销）。
#   * 实时真源仍是单箱 $RUNTIME/keybox.xml：OMY 的解析器按正则取"最后出现的
#     EC/RSA 块"，混着多箱喂给它等于把选择权交给文档顺序；显式选成单箱才可控、
#     可记录、可回滚。
#   * 顺序还有一层保险：即使选择器一次都没跑成（TA 没 stage、脚本被中断），
#     OMY 的最后一块 = 池里最后一份箱子 = 我们放在末尾的长期回退箱——仍然可用，
#     不会拿到过期链。发布门禁（scripts/check_keybox_freshness.py）强制校验
#     "最后一份箱子可用"这个不变式。
#
# 判定用的是 ta-enhanced 的 `keybox validate`（链验签、全链有效期、私钥匹配、
# 根类型），和 manager 密钥池是同一套规则。额外两条硬约束来自检测器侧：
#   1. 叶子序列号命中 keybox-denylist.txt 的箱子一律不用：Maple 3.0.0 会在
#      att_a06_revocation / attestation_revocation / drm_level 里比对"随包+在线"
#      的 Google 吊销名单，我们此前当长期回退箱的 Yurikey54 正躺在名单里
#      （2026-11-29 实测，见该文件头部）。
#   2. 必须有可用 EC 键、且没有 mismatched/skipped 键：OMY 必须拿到 EC 条目才会
#      签名，缺 EC 会被判 missing EC key entry 并回退到它自带的测试模板。
#
# 日志只写序号/剩余天数/根类型/序列号短值，绝不打印私钥或证书正文。
# ---------------------------------------------------------------------------

KEYBOX_MIN_DAYS=${KEYBOX_MIN_DAYS:-1}            # 可用下限：剩不到 1 整天的箱子不再拿来签名
KEYBOX_IMPROVE_DAYS=${KEYBOX_IMPROVE_DAYS:-3}    # 换箱必须带来的剩余天数增量（防抖）
KEYBOX_FEED_MIN_DAYS=${KEYBOX_FEED_MIN_DAYS:-2}  # 镜像/社区候选下限；RKP 箱只活 12~14 天，7 天门槛会把可用新箱全部拒掉

# 已知被吊销的叶子序列号（小写十六进制，无前导零；与 ta 输出的 leaf_serial 同格式）。
_xec_denylist() {
    local _f="$MODPATH/keybox-denylist.txt" _line _sn
    [ -f "$_f" ] || return 0
    while IFS= read -r _line; do
        case "$_line" in ''|'#'*) continue ;; esac
        _sn=${_line%%[[:space:]]*}
        [ -n "$_sn" ] && printf '%s\n' "$_sn"
    done < "$_f"
}

# 把一份可能含多个 <Keybox> 的文档拆成单箱文件：$1=文档 $2=输出目录，打印箱数。
# 逐行扫描、同时处理"一行一箱"（合并工具的产物）与人工排版的多行文档；每个
# 拆出来的文件都补上单箱文档头尾，交给校验器时与真实单箱文件等价。
_xec_split_keyboxes() {
    local _doc="$1" _dir="$2" _n
    [ -f "$_doc" ] || return 1
    mkdir -p "$_dir" 2>/dev/null || return 1
    _n=$(awk -v dir="$_dir" '
        BEGIN { n = 0; inb = 0; f = "" }
        {
            rest = $0
            while (rest != "") {
                if (inb) {
                    q = index(rest, "</Keybox>")
                    if (q == 0) { print rest >> f; break }
                    print substr(rest, 1, q + 8) >> f
                    print "</AndroidAttestation>" >> f
                    close(f)
                    f = ""
                    inb = 0
                    rest = substr(rest, q + 9)
                } else {
                    p = index(rest, "<Keybox")
                    if (p == 0) break
                    rest = substr(rest, p)
                    n++
                    f = dir "/box." n ".xml"
                    print "<?xml version=\"1.0\"?>" > f
                    print "<AndroidAttestation>" > f
                    print "<NumberOfKeyboxes>1</NumberOfKeyboxes>" > f
                    inb = 1
                }
            }
        }
        END { if (f != "") close(f); print n }
    ' "$_doc" 2>/dev/null)
    case "$_n" in ''|*[!0-9]*) return 1 ;; esac
    [ "$_n" -ge 1 ] 2>/dev/null || return 1
    printf '%s\n' "$_n"
}

# 单箱判定：打印
#   "ok days root good bad matched mismatch skip revoked ec denied roots serial"
# 数据源是 ta-enhanced `keybox validate` 的 JSON。它在报告 ok=false 时也会先把
# JSON 打到 stdout 再返回非零，所以这里不看退出码、只看能否解析出必需字段。
_xec_box_verdict() {
    local _ta _json _deny
    _ta=$(_ta_enhanced_bin) || return 1
    if command -v timeout >/dev/null 2>&1; then
        _json=$(timeout 20 "$_ta" keybox validate "$1" 2>/dev/null)
    else
        _json=$("$_ta" keybox validate "$1" 2>/dev/null)
    fi
    [ -n "$_json" ] || return 1
    _deny=$(_xec_denylist | tr '\n' ' ')
    printf '%s\n' "$_json" | awk -v deny=" $_deny " '
        function val(line) { sub(/^[^:]*:[[:space:]]*/, "", line); return line }
        BEGIN {
            ok = ""; days = ""; root = ""; good = 0; bad = 0; matched = 0
            mismatch = 0; skip = 0; revoked = 0; ec = 0; denied = 0; roots = 0; serial = ""
        }
        ok == "" && /"ok"[[:space:]]*:/ { ok = ($0 ~ /:[[:space:]]*true/) ? 1 : 0; next }
        days == "" && /"leaf_days_left"[[:space:]]*:/ {
            v = val($0); sub(/[,[:space:]].*$/, "", v)
            days = (v ~ /^[0-9-]+$/) ? v : -999
            next
        }
        /"root_type"[[:space:]]*:/ {
            roots++
            v = val($0); gsub(/[",[:space:]]/, "", v)
            if (root == "") root = v
            if (v == "google" || v == "google_rkp") good++; else bad++
            next
        }
        /"key_match"[[:space:]]*:/ {
            if ($0 ~ /"matched"/) matched++
            else if ($0 ~ /"mismatched"/) mismatch++
            else skip++
            next
        }
        /"algorithm"[[:space:]]*:/ {
            if ($0 ~ /"ecdsa"/ || $0 ~ /"ec"/) ec = 1
            next
        }
        /"leaf_serial"[[:space:]]*:/ {
            v = val($0); gsub(/[",[:space:]]/, "", v)
            if (v != "" && v != "null") {
                if (serial == "") serial = tolower(v)
                if (index(deny, " " tolower(v) " ") > 0) denied++
            }
            next
        }
        /"revocation_reason"[[:space:]]*:/ {
            if ($0 !~ /:[[:space:]]*null/) revoked = 1
            next
        }
        END {
            if (ok == "" || days == "" || roots == 0) exit 1
            if (root == "") root = "unknown"
            if (serial == "") serial = "unknown"
            printf "%s %d %s %d %d %d %d %d %d %d %d %d %s\n", ok, days, root, good, bad, matched,
                mismatch, skip, revoked, ec, denied, roots, serial
        }
    '
}

# 判定行 -> 可用/不可用。$1=verdict 行，$2=最低剩余天数（默认 KEYBOX_MIN_DAYS）。
_xec_box_usable() {
    local _v="$1" _min="${2:-$KEYBOX_MIN_DAYS}"
    local _ok _days _root _good _bad _matched _mismatch _skip _revoked _ec _denied _roots _serial
    [ -n "$_v" ] || return 1
    set -- $_v
    _ok=${1:-0}; _days=${2:--999}; _root=${3:-unknown}; _good=${4:-0}; _bad=${5:-1}
    _matched=${6:-0}; _mismatch=${7:-1}; _skip=${8:-1}; _revoked=${9:-1}; _ec=${10:-0}
    _denied=${11:-1}; _roots=${12:-0}; _serial=${13:-unknown}
    case "$_days" in ''|*[!0-9-]*) return 1 ;; esac
    [ "$_ok" = 1 ] || return 1
    [ "$_days" -ge "$_min" ] 2>/dev/null || return 1
    [ "$_good" -gt 0 ] || return 1
    [ "$_roots" = "$_good" ] || return 1
    [ "$_bad" = 0 ] || return 1
    [ "$_mismatch" = 0 ] || return 1
    [ "$_skip" = 0 ] || return 1
    [ "$_revoked" = 0 ] || return 1
    [ "$_ec" = 1 ] || return 1
    [ "$_denied" = 0 ] || return 1
    return 0
}

# 从 `keybox validate` 的报告文件里取 "days root"（避免为了两个字段再跑一次校验器，
# 那可能又要等一次在线吊销查询）。没有报告或缺 leaf_days_left 时返回非零。
# 从池里挑一份箱子：$1=文档 $2=输出单箱文件 $3=工作目录。
# 打印 "days root serial role index"。选法：
#   1) 按顺序找到**第一份可用**箱子就立刻用它（=当期上游箱；顺序本身编码了优先级）。
#      不为了"天数最多"把后面的箱子也验一遍：ta 的 validate 会做在线吊销查询（最长
#      12s），开机路径每多验一份就多等一次，而第一份可用箱和"天数最多箱"在随包池的
#      布局下本来就是同一份（第一份可用即返回，与旧实现的 _primary_i 语义一致）。
#   2) 第一份不可用（过期/被吊销/未知根）就继续看下一份（=长期回退箱）。
#   3) 都不可用 -> 返回 1，调用方保持现状并记 ERROR。
# role 只用于日志/选择戳：池里的第一份=primary，后面的=fallback。
_xec_pick_box() {
    local _doc="$1" _out="$2" _dir="$3" _n _i=0 _v _days _role
    _n=$(_xec_split_keyboxes "$_doc" "$_dir") || return 1
    if [ "$_n" = 1 ]; then
        # 单箱文档不重新排版：与随包副本逐字节一致（换箱戳/门禁都比对 sha）。
        cp -f "$_doc" "$_out" 2>/dev/null || return 1
        _v=$(_xec_box_verdict "$_out") || { rm -f "$_out"; return 1; }
        _xec_box_usable "$_v" || { rm -f "$_out"; return 1; }
        set -- $_v
        printf '%s %s %s primary 1\n' "${2:--999}" "${3:-unknown}" "${13:-unknown}"
        return 0
    fi
    while [ "$_i" -lt "$_n" ]; do
        _i=$((_i + 1))
        _v=$(_xec_box_verdict "$_dir/box.$_i.xml") || continue
        _xec_box_usable "$_v" || continue
        set -- $_v
        _days=${2:--999}
        if [ "$_i" = 1 ]; then _role=primary; else _role=fallback; fi
        cp -f "$_dir/box.$_i.xml" "$_out" 2>/dev/null || return 1
        printf '%s %s %s %s %s\n' "$_days" "${3:-unknown}" "${13:-unknown}" "$_role" "$_i"
        return 0
    done
    return 1
}

# 选择戳：$RUNTIME/.keybox_selected = "sha days root role source pool_sha epoch"。
_keybox_stamp_read() {
    _KBS_SHA=
    _KBS_DAYS=-999
    _KBS_ROOT=unknown
    _KBS_ROLE=
    _KBS_SOURCE=
    _KBS_POOL=
    _KBS_EPOCH=0
    [ -f "$RUNTIME/.keybox_selected" ] || return 0
    read -r _KBS_SHA _KBS_DAYS _KBS_ROOT _KBS_ROLE _KBS_SOURCE _KBS_POOL _KBS_EPOCH \
        < "$RUNTIME/.keybox_selected" 2>/dev/null
    case "$_KBS_SHA" in *[!0-9a-f]*) _KBS_SHA= ;; esac
    case "$_KBS_DAYS" in ''|*[!0-9-]*) _KBS_DAYS=-999 ;; esac
}

_keybox_stamp_write() {
    local _tmp="$RUNTIME/.keybox_selected.tmp.$$"
    printf '%s %s %s %s %s %s %s\n' "$1" "$2" "$3" "$4" "$5" "$6" "$(date +%s 2>/dev/null || echo 0)" \
        > "$_tmp" 2>/dev/null || { rm -f "$_tmp"; return 1; }
    chmod 644 "$_tmp" 2>/dev/null
    mv -f "$_tmp" "$RUNTIME/.keybox_selected" 2>/dev/null || { rm -f "$_tmp"; return 1; }
    return 0
}

# 人读的"现在到底用哪份箱子"（只写短 sha/天数/根/角色，不写密钥材料）。
log_keybox_selection() {
    local _short
    _keybox_stamp_read
    if [ -z "$_KBS_SHA" ]; then
        log_line "INFO keybox: no selection stamp yet (bundled pool still live)"
        return 0
    fi
    _short=$(printf '%s' "$_KBS_SHA" | cut -c1-12)
    log_line "INFO keybox: active box sha=$_short role=${_KBS_ROLE:-unknown} source=${_KBS_SOURCE:-unknown} days=${_KBS_DAYS} root=${_KBS_ROOT:-unknown}"
}

# 只接管"我们自己的"实时箱子：用户自管（.keybox-user-managed），或内容既不是
# 随包副本、也不是我们上次选/装的那份，一律不碰。
# $3 是 .keybox_shipped 里的 **16 位短 sha**（service.sh 的升级判定要用短值），
# 所以这里按前缀比，不能要求与 64 位 live sha 全等。
_xec_live_owned() {
    local _live_sha="$1" _our_sha="$2" _ship_sha="$3" _pool_sha="$4"
    [ -f "$RUNTIME/.keybox-user-managed" ] && return 1
    [ -z "$_live_sha" ] && return 0
    case "$_live_sha" in
        "$_our_sha"|"$_pool_sha") return 0 ;;
    esac
    [ -n "$_ship_sha" ] && [ "${_live_sha#"$_ship_sha"}" != "$_live_sha" ] && return 0
    return 1
}

# 把"池里的可用箱子"落到实时真源（单箱）。service.sh 在 mirror 之前与巡检里调用。
# 返回 0 = 现场可用（无需改动或已换箱）；非 0 = 池里没有可用箱子（保持现状）。
select_keybox_from_pool() (
    keybox_lock || return 1
    feed_recover || return 1
    local live="$RUNTIME/keybox.xml" pool="$MODPATH/keybox.xml"
    local pool_sha live_sha our_sha ship_sha health live_v pick
    local pick_days pick_root pick_serial pick_role pick_index live_want=0
    local work _sha _short
    [ -f "$pool" ] || { feed_status pool-missing; return 1; }
    [ ! -f "$RUNTIME/.keybox-user-managed" ] || { feed_status custom-preserved; return 0; }
    pool_sha=$(feed_sha "$pool") || { feed_status pool-hash-unavailable; return 1; }
    live_sha=$(feed_sha "$live" 2>/dev/null)
    our_sha=$(cat "$RUNTIME/.keybox_feed.installed" 2>/dev/null)
    ship_sha=$(cat "$RUNTIME/.keybox_shipped" 2>/dev/null)
    _keybox_stamp_read

    if ! _xec_live_owned "$live_sha" "$_KBS_SHA" "$ship_sha" "$pool_sha"; then
        feed_status custom-preserved
        log_line "INFO keybox: live copy is user-managed or unowned; selection skipped"
        return 0
    fi

    # 快路径：现在这份就是我们选的、池子没换过、健康度还 >= KEYBOX_MIN_DAYS。
    # 这里**不能**用 >=7 之类的"健康"阈值：随包的当期箱本来就可能只剩几天，按 7 天
    # 判会让巡检每一轮都重跑一遍校验器（在线吊销查询最长 12s × 每份箱），把开机/巡检
    # 拖慢；只要箱子今天还能签（>=1 天）且没有更好的候选，就没有换的必要。
    # 不跑校验器（它可能等一次在线吊销查询），开机路径必须便宜。
    if [ -n "$live_sha" ] && [ "$live_sha" = "$_KBS_SHA" ] && [ "$pool_sha" = "$_KBS_POOL" ]; then
        health=$(_keybox_health_line) || health=
        if [ -n "$health" ]; then
            set -- $health
            case "${2:--1}" in
                ''|*[!0-9-]*) : ;;
                *)
                    if [ "${1:-0}" = 1 ] && [ "$2" -ge "$KEYBOX_MIN_DAYS" ] 2>/dev/null; then
                        return 0
                    fi
                    ;;
            esac
        fi
    fi

    work=$(mktemp -d "$RUNTIME/.keybox-pick.XXXXXX" 2>/dev/null) || work="$RUNTIME/.keybox-pick.$$"
    mkdir -p "$work" 2>/dev/null || return 1
    trap 'rm -rf "$work"' EXIT
    # 校验器不在（首启 TA 还没 stage）和"池里真没有可用箱"是两件事，分开报，
    # 免得日志把"暂时没有校验器"误报成"箱子全过期"。
    _ta_enhanced_bin >/dev/null 2>&1 || { feed_status validator-unavailable; return 1; }
    if ! pick=$(_xec_pick_box "$pool" "$work/candidate.xml" "$work" 2>/dev/null); then
        feed_status pool-has-no-usable-box
        log_line "ERROR keybox: no usable box in the bundled pool (expired/revoked/unknown root); detector routing follows the live box health"
        return 1
    fi
    set -- $pick
    pick_days=${1:--999}
    pick_root=${2:-unknown}
    pick_serial=${3:-unknown}
    pick_role=${4:-primary}
    pick_index=${5:-0}

    # 现行 live 是否还用得住（只在需要比较时才算一次）。
    live_v=
    if [ "$live_sha" = "$pool_sha" ]; then
        # live 还是随包池本身（一次都没选过）：落成单箱，"优先当期箱"的意图才真正生效；
        # OMY 自己的"最后一块"规则会让它一直用回退箱。这里也不用再验一遍 live。
        live_want=1
    else
        [ -f "$live" ] && live_v=$(_xec_box_verdict "$live" 2>/dev/null)
        if [ -z "$live_v" ] || ! _xec_box_usable "$live_v"; then
            live_want=1
        else
            set -- $live_v
            # 2026-11-30：live 不是 RKP 根（=上游断供时用的长期回退箱），而池里
            # 出现了仍在有效期内的 RKP 箱时，必须换过去——RKP 才是 3.0.0 TEE
            # 检测认可的正规硬件链；回退箱只应作为临时态。天数更少也换。
            if [ "$pick_root" = "google_rkp" ] && [ "${3:-unknown}" != "google_rkp" ]; then
                live_want=1
            # 只有在"剩余天数明显更好"时才换：池子换代（sha 变了）本身不是换箱理由——
            # 否则一次重新排版就会把已经稳定的长期箱换回只剩几天的当期箱。
            elif [ "$pick_days" -gt $((${2:--999} + KEYBOX_IMPROVE_DAYS)) ] 2>/dev/null; then
                live_want=1
            fi
        fi
    fi

    if [ "$live_want" = 0 ]; then
        # live 还能用、池子也没带来更好的选择：保留现场，只补戳让快路径下次生效。
        if [ "$live_sha" != "$_KBS_SHA" ] || [ "$pool_sha" != "$_KBS_POOL" ]; then
            set -- $live_v
            _keybox_stamp_write "$live_sha" "${2:--999}" "${3:-unknown}" "kept" "live" "$pool_sha"
        fi
        return 0
    fi

    _sha=$(feed_sha "$work/candidate.xml") || return 1
    _short=$(printf '%s' "$_sha" | cut -c1-12)
    if cmp -s "$work/candidate.xml" "$live" 2>/dev/null; then
        _keybox_stamp_write "$_sha" "$pick_days" "$pick_root" "$pick_role" "pool" "$pool_sha"
        log_line "INFO keybox: bundled box #$pick_index already live (sha=$_short role=$pick_role days=$pick_days root=$pick_root serial=$pick_serial)"
        return 0
    fi
    cp -f "$work/candidate.xml" "$work/keybox.new" 2>/dev/null || return 1
    chmod 644 "$work/keybox.new" 2>/dev/null
    if ! mv -f "$work/keybox.new" "$live" 2>/dev/null; then
        log_line "ERROR keybox: failed to install selected box #$pick_index"
        return 1
    fi
    chmod 644 "$live" 2>/dev/null
    _keybox_stamp_write "$_sha" "$pick_days" "$pick_root" "$pick_role" "pool" "$pool_sha"
    printf '%s\n' "$_sha" > "$RUNTIME/.keybox_feed.installed" 2>/dev/null
    log_line "INFO keybox: selected bundled box #$pick_index (sha=$_short role=$pick_role days=$pick_days root=$pick_root serial=$pick_serial)"
    if command -v _mirror_keybox_unlocked >/dev/null 2>&1; then
        _mirror_keybox_unlocked || log_line "WARN keybox: selected box is live but the engine mirror did not update; retrying on the next tick"
    fi
    return 0
)

# 选箱器不可用（首启 TA 还没 stage / 校验器失败）时的兜底：把随包池的**最后一份**
# <Keybox> 落成单箱 live。
#
# 为什么需要：随包池的第一份是当期上游箱、最后一份是长期回退箱；ta-enhanced 的
# `keybox health` 对整份文档取 min(leaf_days_left)，主箱进入 <1 天窗口后池子的
# health 就是 0 天 → 40s 后的首轮路由会判 off → 检测工具拿真 TEE，正是现场
# 「证明与启动命令行不符 / TEE 启动状态侧信道」的成因。把 live 先收敛成最后一份
# 箱子后，health 看到的是长期箱（1000+ 天），路由保持 on；等选箱器可用了再按
# 正常逻辑升级到新的 RKP 单箱。OMY 的"按算法取最后一块"本来就用最后一份签名，
# 所以这个兜底与引擎实际行为一致，不改变身份一致性。
#
# 只接管随包池/上一版随包池内容（live == 随包池 sha，或以 .keybox_shipped 前 16
# 位开头）；用户自管箱子一律不碰。
install_last_box_from_pool() (
    keybox_lock || return 1
    feed_recover || return 1
    local live="$RUNTIME/keybox.xml" pool="$MODPATH/keybox.xml"
    local live_sha pool_sha ship_sha boxes tmp now
    [ ! -f "$RUNTIME/.keybox-user-managed" ] || return 0
    [ -f "$live" ] || return 1
    boxes=$(grep -c '<Keybox' "$live" 2>/dev/null)
    case "$boxes" in ''|*[!0-9]*) return 1 ;; esac
    [ "$boxes" -ge 2 ] || return 0
    live_sha=$(feed_sha "$live") || return 1
    pool_sha=$(feed_sha "$pool" 2>/dev/null)
    ship_sha=$(cut -c1-16 "$RUNTIME/.keybox_shipped" 2>/dev/null)
    if [ -n "$live_sha" ] && [ "$live_sha" != "$pool_sha" ]; then
        case "$live_sha" in
            "${ship_sha}"*) : ;;
            *) return 0 ;;
        esac
    fi
    tmp="$RUNTIME/.keybox-last.$$.xml"
    awk '
        /^[[:space:]]*<Keybox/ { inbox = 1; block = $0 "\n"; next }
        inbox {
            block = block $0 "\n"
            if ($0 ~ /<\/Keybox>/) { last = block; inbox = 0 }
            next
        }
        END {
            if (last == "") exit 1
            print "<?xml version=\"1.0\"?>"
            print "<AndroidAttestation>"
            print "<NumberOfKeyboxes>1</NumberOfKeyboxes>"
            printf "%s", last
            print "</AndroidAttestation>"
        }
    ' "$live" > "$tmp" 2>/dev/null || { rm -f "$tmp"; log_line "WARN keybox: could not split the last box from the live pool"; return 1; }
    chmod 644 "$tmp" 2>/dev/null
    mv -f "$tmp" "$live" 2>/dev/null || { rm -f "$tmp"; return 1; }
    now=$(feed_sha "$live") || return 1
    printf '%s\n' "$now" > "$RUNTIME/.keybox_feed.installed" 2>/dev/null
    _keybox_stamp_write "$now" -1 unknown fallback "pool-last" "${pool_sha:-unknown}" 2>/dev/null
    log_line "INFO keybox: validator unavailable; installed the last pool box as a single live box (sha=$(printf '%s' "$now" | cut -c1-12))"
    _mirror_keybox_unlocked || log_line "WARN keybox: single last box is live but the engine mirror did not update; retrying on the next tick"
    return 0
)
