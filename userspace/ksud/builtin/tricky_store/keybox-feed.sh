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

# 换箱后镜像失败时的回滚：恢复旧 live、旧 ownership/stamp 文件，再从旧 live
# 重新派生并镜像 OMK。$1=live，$2=旧 live 备份（可能不存在），$3=旧 installed
# 备份（可能不存在），$4=旧 .keybox_selected 备份（可能不存在）。
_xec_rollback_live() {
    local live="$1" prev="$2" installed_prev="$3" selected_prev="$4" restore="$RUNTIME/.keybox.restore.$$"
    if [ -f "$prev" ]; then
        cp -f "$prev" "$restore" 2>/dev/null && chmod 644 "$restore" 2>/dev/null && \
            mv -f "$restore" "$live" 2>/dev/null || rm -f "$restore" 2>/dev/null
    else
        rm -f "$live" 2>/dev/null
    fi
    if [ -f "$installed_prev" ]; then
        cp -f "$installed_prev" "$RUNTIME/.keybox_feed.installed" 2>/dev/null
    else
        rm -f "$RUNTIME/.keybox_feed.installed" 2>/dev/null
    fi
    if [ -f "$selected_prev" ]; then
        cp -f "$selected_prev" "$RUNTIME/.keybox_selected" 2>/dev/null
    else
        rm -f "$RUNTIME/.keybox_selected" 2>/dev/null
    fi
    if command -v _mirror_keybox_unlocked >/dev/null 2>&1; then
        _mirror_keybox_unlocked >/dev/null 2>&1 || \
            log_line "WARN keybox: rollback mirror also failed; the next tick will retry"
    fi
    return 0
}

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

# 允许的下载源：
#   * 默认不联网：XEC_KEYBOX_FEEDS / XEC_KEYBOX_HTTP_HOSTS 都为空（engineconf.sh）。
#   * HTTPS/HTTP 都必须先通过严格 URL 解析：仅 http/https scheme；authority 不含
#     userinfo（`@`）、空白/控制字符/反斜杠；端口必须是 1..65535 的十进制数字；
#     不允许畸形主机、`host:port@evil`、`host.evil` 之类。
#   * HTTPS 源在用户显式设置 XEC_KEYBOX_FEEDS 后放行（任意合法主机）。
#   * 明文 HTTP 仅当用户**同时**显式设置了 XEC_KEYBOX_FEEDS 和
#     XEC_KEYBOX_HTTP_HOSTS，且 URL 主机与白名单精确匹配（大小写不敏感；
#     白名单项可写 `host`（允许任意合法端口）或 `host:port`（端口必须一致））。
# URL 按 authority 完整解析，不能用前缀截断判断主机。明文下载没有签名或清单
# 信任根，只能作为显式 opt-in；保持默认配置即可完全关闭联网。
_xec_parse_url() {
    _XEC_URL_SCHEME=
    _XEC_URL_HOST=
    _XEC_URL_PORT=
    local _url="$1" _rest _auth _host _port _tail _inside _pnum _bracketed=0
    [ -n "$_url" ] || return 1
    # 只允许可打印 ASCII；空格、控制字符、非 ASCII、反斜杠一律拒绝。
    # 两个字符类都写：`[!\ -~]` 在 C locale 是精确 ASCII 范围，`[![:print:]]`
    # 在部分 locale/壳下语义更稳定；任一命中即拒，避免非 ASCII 主机名混入。
    case "$_url" in
        *[!\ -~]*|*[![:print:]]*|*' '*|*\\*) return 1 ;;
    esac
    case "$_url" in
        [Hh][Tt][Tt][Pp][Ss]://*) _XEC_URL_SCHEME=https ;;
        [Hh][Tt][Tt][Pp]://*) _XEC_URL_SCHEME=http ;;
        *) return 1 ;;
    esac
    _rest=${_url#*://}
    _auth=${_rest%%[/?#]*}
    [ -n "$_auth" ] || return 1
    # userinfo 一律拒绝：`user@host`、`host:port@evil` 都会走到这里。
    case "$_auth" in
        *@*) return 1 ;;
    esac
    case "$_auth" in
        \[*)
            _bracketed=1
            _inside=${_auth#\[}
            [ "${_inside#*"]"}" != "$_inside" ] || return 1
            _host=${_inside%%"]"*}
            _tail=${_inside#*"]"}
            [ -n "$_host" ] || return 1
            case "$_host" in
                *[!0-9A-Fa-f:.]*) return 1 ;;
            esac
            case "$_host" in
                *:*) : ;;
                *) return 1 ;;
            esac
            case "$_tail" in
                '') _port= ;;
                :*) _port=${_tail#:}; [ -n "$_port" ] || return 1 ;;
                *) return 1 ;;
            esac
            ;;
        *"["*|*"]"*) return 1 ;;
        *:*)
            _host=${_auth%%:*}
            _port=${_auth#*:}
            [ -n "$_port" ] || return 1
            case "$_port" in
                *:*) return 1 ;;
            esac
            ;;
        *)
            _host=$_auth
            _port=
            ;;
    esac
    [ -n "$_host" ] || return 1
    if [ "$_bracketed" = 0 ]; then
        case "$_host" in
            *[!A-Za-z0-9._-]*|.*|*.|-*|*-|*..*|*:*) return 1 ;;
        esac
    fi
    _XEC_URL_HOST=$_host
    _XEC_URL_PORT=
    if [ -n "$_port" ]; then
        case "$_port" in
            *[!0-9]*) return 1 ;;
        esac
        _pnum=${_port#"${_port%%[!0]*}"}
        [ -n "$_pnum" ] || return 1
        [ "${#_pnum}" -le 5 ] || return 1
        [ "$_pnum" -ge 1 ] && [ "$_pnum" -le 65535 ] || return 1
        _XEC_URL_PORT=$_pnum
    fi
    return 0
}

_xec_url_allowed() {
    local _url="$1"
    _xec_parse_url "$_url" || return 1
    [ "$_XEC_URL_SCHEME" = "https" ] && return 0
    [ -n "${XEC_KEYBOX_HTTP_HOSTS:-}" ] || return 1
    # 子 shell + `set -f`：白名单按空白分词，但绝不让 `*`/`?` 在宿主机目录里
    # 做 pathname 展开（否则 `XEC_KEYBOX_HTTP_HOSTS='*'` 之类配置可能意外命中）。
    (
        set -f
        local _entry _ehost _eport _einside _etail _ep _host_lc _ehost_lc
        _host_lc=$(printf '%s' "$_XEC_URL_HOST" | tr 'A-Z' 'a-z')
        for _entry in ${XEC_KEYBOX_HTTP_HOSTS:-}; do
            _ehost=; _eport=
            case "$_entry" in
                \[*)
                    _einside=${_entry#\[}
                    [ "${_einside#*"]"}" != "$_einside" ] || continue
                    _ehost=${_einside%%"]"*}
                    _etail=${_einside#*"]"}
                    case "$_etail" in
                        '') _eport= ;;
                        :*) _eport=${_etail#:} ;;
                        *) continue ;;
                    esac
                    ;;
                *"["*|*"]"*|*@*) continue ;;
                *:*)
                    _ehost=${_entry%%:*}
                    _eport=${_entry#*:}
                    case "$_eport" in *:*) continue ;; esac
                    ;;
                *)
                    _ehost=$_entry
                    ;;
            esac
            [ -n "$_ehost" ] || continue
            _ehost_lc=$(printf '%s' "$_ehost" | tr 'A-Z' 'a-z')
            [ "$_host_lc" = "$_ehost_lc" ] || continue
            if [ -n "$_eport" ]; then
                case "$_eport" in *[!0-9]*) continue ;; esac
                _ep=${_eport#"${_eport%%[!0]*}"}
                [ -n "$_ep" ] || continue
                [ "${#_ep}" -le 5 ] || continue
                [ "$_ep" -ge 1 ] && [ "$_ep" -le 65535 ] || continue
                [ "$_XEC_URL_PORT" = "$_ep" ] || continue
            fi
            return 0
        done
        return 1
    )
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
        [Hh][Tt][Tt][Pp][Ss]://*)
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
    local live="$RUNTIME/keybox.xml" live_sha ship_sha own_sha health health_rc now stamp age ta url bb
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
    if health=$(_keybox_health_line); then
        :
    else
        health_rc=$?
        case "$health_rc" in
            1) feed_status validator-unavailable ;;
            2) feed_status health-probe-timeout ;;
            *) feed_status health-probe-failed ;;
        esac
        return 1
    fi
    set -- $health
    case "${1:-}" in 0|1) : ;; *) feed_status health-unknown; return 1 ;; esac
    case "${2:-}" in ''|*[!0-9-]*) feed_status health-unknown; return 1 ;; esac
    live_ok=${1:-0}
    live_days=${2:--1}
    # $3 = health 报的根类型。2026-11-30 现场事故：多箱池（外部 feed/导入；随包
    # 副本是单箱，不是池）在主箱 <1 天时切到长期回退箱（google 传统根，非 RKP），
    # 但它剩余 1000+ 天，旧的"只剩 10 天才联网"判断会永远不再刷新——上游换新
    # RKP 箱后设备也拿不到，白白卡在旧箱上。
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
        # 外部 feed 可能给多箱池（如当期箱 + 长期回退箱）；随包副本是单箱。
        # 无论来源，都先挑一份现在能用的单箱再校验，否则只要其中一份过期
        # 整份就被拒——这正是旧实现换不动箱的原因。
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
        # RKP 箱天数通常远少于多箱池里的长期回退箱，但它才是 3.0.0 TEE 检测认可的
        # 正规硬件链；长期回退箱只应作为上游断供时的临时状态，一旦有 RKP 箱必须换过去。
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
    feed_status no-usable-candidate
    return 1
)

# ---------------------------------------------------------------------------
# 多箱选择 + 吊销名单（2026-11-29；2026-12-17 修正文案：随包是单箱）
#
# 背景（31453 事故的下一层）：内置 keybox 的叶子只有 12~14 天寿命，上游一换代、
# 旧箱一过期，engineconf 的验机工具路由就判 off，检测工具改拿设备真实 TEE，
# Maple 的 TEE/启动状态矛盾项必红。修法不是"再赌一个箱子"，而是让载体同时持有
# 多份候选、每次开机与周期性巡检都选一份**现在就能用**的：
#
#   * 随包副本是**单个可用箱**（$MODPATH/keybox.xml 只有 1 个 <Keybox>，当前
#     Yurikey58，EC+RSA 双 Key），不是"当期箱 + 长期回退箱"的两箱池。
#   * 多箱池仅在**外部 feed 或用户导入**时出现（keybox-feed.sh 的解析/选择器
#     完整保留多箱支持：第一份优先，后续作为回退；最后一份仍需可用）。
#   * 实时真源仍是单箱 $RUNTIME/keybox.xml：OMY 的解析器按正则取"最后出现的
#     EC/RSA 块"，混着多箱喂给它等于把选择权交给文档顺序；显式选成单箱才可控、
#     可记录、可回滚。
#   * 顺序还有一层保险：即使选择器一次都没跑成（TA 没 stage、脚本被中断），
#     OMY 的最后一块 = 文档最后一份箱子；多箱池由发布门禁
#     （scripts/check_keybox_freshness.py）强制校验"最后一份箱子可用"，
#     随包单箱则必须这唯一一份可用。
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
KEYBOX_FEED_MIN_DAYS=${KEYBOX_FEED_MIN_DAYS:-7}  # 从镜像拉到的新箱至少要剩这么多天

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
# 从文档里挑一份箱子（随包单箱，或外部 feed/导入的多箱池）：
# $1=文档 $2=输出单箱文件 $3=工作目录。
# 打印 "days root serial role index"。选法：
#   1) 按顺序找到**第一份可用**箱子就立刻用它（=文档第一份；顺序本身编码了优先级）。
#      不为了"天数最多"把后面的箱子也验一遍：ta 的 validate 会做在线吊销查询（最长
#      12s），开机路径每多验一份就多等一次；随包单箱时只有这一份，第一份可用即返回。
#   2) 第一份不可用（过期/被吊销/未知根）就继续看下一份（多箱池里的回退箱）。
#   3) 都不可用 -> 返回 1，调用方保持现状并记 ERROR。
# role 只用于日志/选择戳：第一份=primary，后面的=fallback。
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
        log_line "INFO keybox: no selection stamp yet (bundled single box still live)"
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

# 从 live 文档（随包单箱，或外部 feed/导入的多箱池）挑一份可用箱子落到实时真源（单箱）。
# service.sh 在 mirror 之前与巡检里调用。
# 返回 0 = 现场可用（无需改动或已换箱）；非 0 = 文档里没有可用箱子（保持现状）。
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

    # 快路径：现在这份就是我们选的、文档没换过、健康度还 >= KEYBOX_MIN_DAYS。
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
    # 校验器不在（首启 TA 还没 stage）和"文档里真没有可用箱"是两件事，分开报，
    # 免得日志把"暂时没有校验器"误报成"箱子全过期"。
    _ta_enhanced_bin >/dev/null 2>&1 || { feed_status validator-unavailable; return 1; }
    if ! pick=$(_xec_pick_box "$pool" "$work/candidate.xml" "$work" 2>/dev/null); then
        feed_status pool-has-no-usable-box
        log_line "ERROR keybox: no usable box in the bundled single box or fetched pool (expired/revoked/unknown root); detector routing follows the live box health"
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
        # live 还是随包文档本身（一次都没选过；随包单箱时即同一份）：落成单箱，
        # 多箱池时"优先第一份"的意图才真正生效；OMY 自己的"最后一块"规则会让它
        # 一直用最后一份。这里也不用再验一遍 live。
        live_want=1
    else
        [ -f "$live" ] && live_v=$(_xec_box_verdict "$live" 2>/dev/null)
        if [ -z "$live_v" ] || ! _xec_box_usable "$live_v"; then
            live_want=1
        else
            set -- $live_v
            # 2026-11-30：live 不是 RKP 根（=多箱池里上游断供时用的长期回退箱），
            # 而文档里出现了仍在有效期内的 RKP 箱时，必须换过去——RKP 才是
            # 3.0.0 TEE 检测认可的正规硬件链；回退箱只应作为临时态。天数更少也换。
            if [ "$pick_root" = "google_rkp" ] && [ "${3:-unknown}" != "google_rkp" ]; then
                live_want=1
            # 只有在"剩余天数明显更好"时才换：文档换代（sha 变了）本身不是换箱理由——
            # 否则一次重新排版就会把已经稳定的长期箱换回只剩几天的当期箱。
            elif [ "$pick_days" -gt $((${2:--999} + KEYBOX_IMPROVE_DAYS)) ] 2>/dev/null; then
                live_want=1
            fi
        fi
    fi

    if [ "$live_want" = 0 ]; then
        # live 还能用、文档也没带来更好的选择：保留现场，只补戳让快路径下次生效。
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
        # 现场已是目标箱子：仍要确保 OMK 副本跟 live 一致（陈旧 runtime OMK 可能
        # 是上一轮失败留下的）；在锁内重跑一次派生/镜像，代价是一次读+比较。
        if command -v _mirror_keybox_unlocked >/dev/null 2>&1; then
            _mirror_keybox_unlocked || log_line "WARN keybox: selected box is live but the engine mirror did not update; retrying on the next tick"
        fi
        return 0
    fi
    cp -p "$live" "$work/keybox.prev" 2>/dev/null
    [ -f "$RUNTIME/.keybox_feed.installed" ] && cp -p "$RUNTIME/.keybox_feed.installed" "$work/installed.prev" 2>/dev/null
    [ -f "$RUNTIME/.keybox_selected" ] && cp -p "$RUNTIME/.keybox_selected" "$work/selected.prev" 2>/dev/null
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
        if ! _mirror_keybox_unlocked; then
            log_line "ERROR keybox: selected box mirror failed; restoring the previous live box"
            _xec_rollback_live "$live" "$work/keybox.prev" "$work/installed.prev" "$work/selected.prev"
            return 1
        fi
    fi
    return 0
)

# 选箱器不可用（首启 TA 还没 stage / 校验器失败）时的兜底：把 live 文档的**最后一份**
# <Keybox> 落成单箱 live。
#
# 为什么需要：这是给多箱池（外部 feed/导入；随包副本目前是单箱，不含回退箱）
# 准备的兜底。ta-enhanced 的 `keybox health` 对整份文档取 min(leaf_days_left)，
# 多箱池的主箱进入 <1 天窗口后 health 就是 0 天 → 40s 后的首轮路由会判 off →
# 检测工具拿真 TEE，正是现场「证明与启动命令行不符 / TEE 启动状态侧信道」的成因。
# 把 live 先收敛成最后一份箱子后，health 看到的是最后一份（长期）箱，路由保持 on；
# 等选箱器可用了再按正常逻辑升级到新的 RKP 单箱。OMY 的"按算法取最后一块"本来
# 就用最后一份签名，所以这个兜底与引擎实际行为一致，不改变身份一致性。
#
# 只接管随包/上一版随包内容（live == 随包 sha，或以 .keybox_shipped 前 16 位
# 开头；随包单箱时 boxes<2 直接返回）；用户自管箱子一律不碰。
install_last_box_from_pool() (
    keybox_lock || return 1
    feed_recover || return 1
    local live="$RUNTIME/keybox.xml" pool="$MODPATH/keybox.xml"
    local live_sha pool_sha ship_sha boxes tmp now work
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
    work=$(mktemp -d "$RUNTIME/.keybox-last.XXXXXX" 2>/dev/null) || work="$RUNTIME/.keybox-last.$$"
    mkdir -p "$work" 2>/dev/null || return 1
    trap 'rm -rf "$work"' EXIT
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
    ' "$live" > "$tmp" 2>/dev/null || { rm -f "$tmp"; log_line "WARN keybox: could not split the last box from the live keybox document"; return 1; }
    chmod 644 "$tmp" 2>/dev/null
    cp -p "$live" "$work/keybox.prev" 2>/dev/null
    [ -f "$RUNTIME/.keybox_feed.installed" ] && cp -p "$RUNTIME/.keybox_feed.installed" "$work/installed.prev" 2>/dev/null
    [ -f "$RUNTIME/.keybox_selected" ] && cp -p "$RUNTIME/.keybox_selected" "$work/selected.prev" 2>/dev/null
    mv -f "$tmp" "$live" 2>/dev/null || { rm -f "$tmp"; return 1; }
    now=$(feed_sha "$live") || return 1
    printf '%s\n' "$now" > "$RUNTIME/.keybox_feed.installed" 2>/dev/null
    _keybox_stamp_write "$now" -1 unknown fallback "pool-last" "${pool_sha:-unknown}" 2>/dev/null
    log_line "INFO keybox: validator unavailable; installed the last box of the live keybox document as a single live box (sha=$(printf '%s' "$now" | cut -c1-12))"
    if command -v _mirror_keybox_unlocked >/dev/null 2>&1; then
        if ! _mirror_keybox_unlocked; then
            log_line "ERROR keybox: last-box mirror failed; restoring the previous live keybox"
            _xec_rollback_live "$live" "$work/keybox.prev" "$work/installed.prev" "$work/selected.prev"
            return 1
        fi
    fi
    return 0
)
