#!/system/bin/sh
# 修改版（GPL-3.0 §5(a)）：本文件由 XECKernel Pro 新增；改动清单与日期见同目录
# NOTICE.md「本地修改」。上游：Enginex0/TEESimulator-RS（GPL-3.0）。
#
# target.txt 覆盖合并 + 配置与"管理器副本"对账，由 service.sh 在启动引擎前 source。
#
# 为什么单独成文件：这段状态机决定"引擎到底拦不拦某个包"，是本次"刷入后依然
# 报密钥不可信 / bootloader 解锁"的直接修复点，必须在设备之外也能验证。抽成纯
# 函数（只依赖 $RUNTIME / $DATA / $MODPATH / log_line 四个外部量）后，可以在任意
# 机器上用 _scratch/test_target_sync.sh 跑全部分支。
#
# 背景（详见 target.baseline.txt 顶部）：引擎的白名单是**穷举**的，不在
# /data/adb/tricky_store/target.txt 里的 UID 会被完全跳过、原样拿到真实 TEE 证明；
# 而管理器 / WebUI 写的却是另一个路径（$DATA）。两边从未对账，于是"刷了新版本、
# 验机工具依旧报未知认证根证书 / 无效的信任根状态"。

# 短 sha（16 位十六进制）；没有 sha256sum 时退化为长度指纹。
_conf_sha() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" 2>/dev/null | cut -c1-16
    else
        printf 'size-%s' "$(wc -c < "$1" 2>/dev/null | tr -d ' ')"
    fi
}

# 只增不删地把 baseline 里的包追加进列表；已存在（含带 !/? 后缀的写法）不重复追加。
# 追加前显式写 [keybox.xml] 分组头：这些条目要用默认箱子，而不是用户最后一个
# [xxx.xml] 分组里的那份。
merge_baseline() {
    local file="$1" baseline="$2" pending="${2}.pending.$$" added=0 line
    [ -f "$file" ] || return 0
    [ -f "$baseline" ] || return 0
    rm -f "$pending"
    while IFS= read -r line; do
        case "$line" in ''|'#'*) continue ;; esac
        if grep -qxF -e "$line" "$file" 2>/dev/null; then continue; fi
        if grep -qxF -e "${line}!" "$file" 2>/dev/null; then continue; fi
        if grep -qxF -e "${line}?" "$file" 2>/dev/null; then continue; fi
        printf '%s\n' "$line" >> "$pending"
        added=$((added + 1))
    done < "$baseline"
    if [ "$added" -gt 0 ]; then
        {
            printf '\n# --- XEC baseline coverage (auto-added) ---\n'
            printf '[keybox.xml]\n'
            cat "$pending"
        } >> "$file" 2>/dev/null
        chmod 644 "$file" 2>/dev/null
        log_line "INFO target.txt: baseline added $added entr(y/ies)"
    fi
    rm -f "$pending"
    return 0
}

# 双向对账。stamp 记录"上一次我们推给引擎的内容"，用来区分"用户改了"与"引擎侧
# 被别人改了"这两种同名不同源的情况。写入一律走 tmp + mv：引擎的 ConfigObserver
# 只对 CLOSE_WRITE / MOVED_TO 可靠（原地写常丢 IN_CLOSE_WRITE），mv 一定触发重载。
sync_conf() {
    local name="$1" live="$RUNTIME/$1" data="$DATA/$1" stamp="$DATA/.engine_${1}.sha"
    local live_sha data_sha stamp_sha tmp
    [ -e "$live" ] || [ -e "$data" ] || return 0
    live_sha=$([ -f "$live" ] && _conf_sha "$live")
    data_sha=$([ -f "$data" ] && _conf_sha "$data")
    stamp_sha=$(cat "$stamp" 2>/dev/null)

    if [ -z "$live_sha" ] && [ -n "$data_sha" ]; then
        if cp -f "$data" "$live" 2>/dev/null; then
            chmod 644 "$live" 2>/dev/null
            printf '%s\n' "$data_sha" > "$stamp" 2>/dev/null
            log_line "INFO $name: engine copy was missing, seeded from manager copy"
        fi
        return 0
    fi
    if [ -n "$live_sha" ] && [ -z "$data_sha" ]; then
        if cp -f "$live" "$data" 2>/dev/null; then
            chmod 644 "$data" 2>/dev/null
            printf '%s\n' "$live_sha" > "$stamp" 2>/dev/null
            log_line "INFO $name: manager copy was missing, seeded from engine copy"
        fi
        return 0
    fi
    if [ "$live_sha" = "$data_sha" ]; then
        printf '%s\n' "$data_sha" > "$stamp" 2>/dev/null
        return 0
    fi

    if [ "$live_sha" = "$stamp_sha" ]; then
        # 引擎侧没动过 -> 是用户在管理器/WebUI 改了，推给引擎立即生效。
        tmp="${live}.tmp.$$"
        if cp -f "$data" "$tmp" 2>/dev/null && chmod 644 "$tmp" 2>/dev/null && mv -f "$tmp" "$live" 2>/dev/null; then
            printf '%s\n' "$data_sha" > "$stamp" 2>/dev/null
            log_line "INFO $name: pushed manager copy to engine (user edit applied live)"
        else
            rm -f "$tmp"
            log_line "ERROR $name: failed to push manager copy to engine"
        fi
    elif [ "$data_sha" = "$stamp_sha" ]; then
        # 用户在管理器侧没动过 -> 是引擎侧被（本模块/守护）改了，回读给管理器。
        if cp -f "$live" "$data" 2>/dev/null; then
            chmod 644 "$data" 2>/dev/null
            printf '%s\n' "$live_sha" > "$stamp" 2>/dev/null
            log_line "INFO $name: mirrored engine copy back to manager"
        fi
    else
        # 两边都动过：以管理器侧（用户意图）为准，并留下 WARN 供排查。
        tmp="${live}.tmp.$$"
        if cp -f "$data" "$tmp" 2>/dev/null && chmod 644 "$tmp" 2>/dev/null && mv -f "$tmp" "$live" 2>/dev/null; then
            printf '%s\n' "$data_sha" > "$stamp" 2>/dev/null
            log_line "WARN $name: both copies changed; manager copy wins and was pushed to the engine"
        else
            rm -f "$tmp"
            log_line "ERROR $name: both copies changed and the push failed"
        fi
    fi

    # target.txt 特例：任何一次"管理器侧 -> 引擎侧"的推送之后，重新保证基线覆盖。
    # WebUI 保存时会整份重写 target.txt（它并不知道本模块的基线），推完不管的话，
    # 用户在 WebUI 里改一次拦截列表就会把内置验机工具等条目挤掉——那正是本次要修
    # 的故障形态。这里多跑一次 merge，代价是下一轮对账会把带基线的版本回读给管理器
    # （两轮内收敛，且 WebUI 里也能看到这些条目，属于期望行为）。
    if [ "$name" = "target.txt" ] && [ -f "$MODPATH/target.baseline.txt" ]; then
        merge_baseline "$live" "$MODPATH/target.baseline.txt"
    fi
    return 0
}

# 有效条目数（去掉注释与空行）。
_target_count() {
    grep -cvE '^[[:space:]]*(#|$)' "$RUNTIME/target.txt" 2>/dev/null
}

# 覆盖取证：条目数 + 常见验机工具是否在表内。这两项是"引擎到底会不会拦"的直接答案。
# 匹配要容忍模式后缀（`包名!` / `包名?`）与行尾空白：名单里写着 `wu.keyChain.test!`
# 时，逐字比较会误报"未覆盖"，而它其实已经被拦住了。
_target_covers() {
    grep -qE "^[[:space:]]*$1[!?]?[[:space:]]*$" "$RUNTIME/target.txt" 2>/dev/null
}

log_target_coverage() {
    local covered=no vvb=no route=unknown box=none
    _target_covers 'wu\.keyChain\.test' && covered=yes
    _target_covers 'io\.github\.vvb2060\.keyattestation' && vvb=yes
    [ -f "$RUNTIME/.detector_route" ] && route=$(cat "$RUNTIME/.detector_route" 2>/dev/null)
    # 现在生效的是哪份箱子（多箱选择的产物）：只写短 sha/角色/天数，不含密钥材料。
    if [ -f "$RUNTIME/.keybox_selected" ]; then
        read -r _kb_sha _kb_days _kb_root _kb_role _kb_src _kb_pool _kb_epoch \
            < "$RUNTIME/.keybox_selected" 2>/dev/null
        [ -n "$_kb_sha" ] && box="$(printf '%s' "$_kb_sha" | cut -c1-12)/${_kb_role:-?}/${_kb_days:-?}d/${_kb_root:-?}"
    fi
    log_line "INFO target.txt: $(_target_count) entr(y/ies), bundled checker covered=$covered, vvb2060 keyattestation covered=$vvb, verifier route=${route:-unknown}, keybox=$box"
}

# ---------------------------------------------------------------------------
# 验机工具路由（2026-11-10）
#
# 背景：本轮把 OhMyKeymint 1.3.0 的源码读完之后，可以确定它让春秋/鸭子闭嘴的机制
# 不是"更强的伪造"，而是把验机工具的 keystore 调用整体改投到一套能自证的实现上；
# 它自己的 FAQ 也写明——keybox 过期/被吊销时，工具看到的是"证书已过期"，这比让
# 工具看到"bootloader 已解锁"更糟。
#
# 旧策略（2026-11-08）是一刀切把检测工具从注入名单里摘掉，理由是真机实测：链不可信
# 时注入会递出"被篡改的 attestation key + 未知根证书"。那份证据是对的，但结论过宽：
# 真正决定成败的是**链能不能自证**。所以这里改成按 keybox 健康度决定：
#   * keybox 通过完整校验（链签名、全链有效期、私钥匹配、吊销列表）
#   * 根是 Google / Google-RKP（硬件形态；AOSP 软件根意味着 Software 安全级，
#     与引擎声称的 TrustedEnvironment 自相矛盾，本身就是检测点）
#   * 叶子剩余 >= 7 天，给上游轮换和自动拉取留出窗口
# 满足时条目带 `!` 写入（强制 GENERATE，才会用 keybox 现签一条 Google 根的链）；
# 不满足时全部剥掉，让它们走真实 TEE。手动关闭：
#   touch /data/adb/.xudc_secure/verifier_forge_off
DETECTOR_PKGS='com.eltavine.duckdetector
com.studio.duckdetector
com.chunqiunativecheck
chunqiu.safe.detector
com.maple.detect
io.github.vvb2060.keyattestation
io.github.vvb2060.mahoshojo
io.github.qwq233.keyattestation
com.reveny.nativecheck
com.zhenxi.hunter
io.liankong.riskdetector
luna.safe.luna
icu.nullptr.nativetest
com.android.nativetest'

_detector_re() {
    printf '%s\n' $DETECTOR_PKGS | tr '\n' '|' | sed -e 's/|$//' -e 's/\./\\./g'
}

# 定位 ta-enhanced 可执行文件。2026-11-18 修：原来只有 module 根下 `bin/ta-enhanced`
# 一条路径，而 CI 产物是 `bin/<ABI>/ta-enhanced`（见 .github/scripts/build-builtin-modules.sh
# 的 `cp -f "$ta_bin" "$BUILTIN/TA_enhanced/bin/$ABI/ta-enhanced"`），TA 的 service.sh 又会把它
# stage 到 /data/adb/.xudc_secure 与 /data/adb/tricky_store/ta-enhanced/bin。路径对不上 =
# 健康度永远取不到 = 检测工具被整批剥出 target.txt = 春秋/鸭子拿到真实 TEE（必爆 TEE）。
# 用 TA_ENHANCED_BIN 可覆盖（离线单测 / 非标准安装路径都用它）。
_ta_enhanced_bin() {
    local _bin
    for _bin in "${TA_ENHANCED_BIN:-}" \
        /data/adb/.xudc_secure/ta-enhanced/bin/ta-enhanced \
        /data/adb/ksu/builtin/TA_enhanced/bin/arm64-v8a/ta-enhanced \
        /data/adb/ksu/builtin/TA_enhanced/bin/ta-enhanced \
        /data/adb/modules/TA_enhanced/bin/arm64-v8a/ta-enhanced \
        /data/adb/modules/TA_enhanced/bin/ta-enhanced \
        /data/adb/tricky_store/ta-enhanced/bin/ta-enhanced; do
        [ -n "$_bin" ] || continue
        [ -x "$_bin" ] || continue
        printf '%s\n' "$_bin"
        return 0
    done
    return 1
}

# 打印 `ok days_left root_type`；找不到 TA 引擎（或它还没就绪）时返回非零，调用方按
# "没有健康度信息"处理。必须用输出为空来区分"没找到"，不能找到一个可执行文件就 return 0
# ——原来那样会返回一行空串，_route_decision 直接判 off，首启阶段检测工具被永久剥离。
_keybox_health_line() {
    local _bin _line
    _bin=$(_ta_enhanced_bin) || return 1
    if command -v timeout >/dev/null 2>&1; then
        _line=$(timeout 10 "$_bin" keybox health 2>/dev/null | head -n 1)
    else
        _line=$("$_bin" keybox health 2>/dev/null | head -n 1)
    fi
    [ -n "$_line" ] || return 1
    printf '%s\n' "$_line"
    return 0
}

_route_decision() {
    local _line _ok _days _root _pool_n _live_pool=0
    # 2026-11-30 现场事故兜底：live 若还是"多箱池"（选箱器未就绪/失败），
    # ta 的 health 取整份文档的 min(leaf_days_left)，主箱进入 <1 天窗口时
    # 会把整个池误判成 expired/invalid → 检测工具被剥掉 → 拿到真实 TEE，
    # 正是「证明与启动命令行不符 / TEE 启动状态侧信道」的现场成因。
    # 随包副本是单箱（不是多箱池）；多箱池只来自外部 feed 或用户导入。
    # 多箱池的契约是"最后一份=长期可用箱"，而 OMY 的按算法取最后一块也用它
    # 签名，所以多箱池在场时路由保持 on 与引擎实际行为一致。
    _pool_n=$(grep -c '<Keybox' "$RUNTIME/keybox.xml" 2>/dev/null)
    case "$_pool_n" in ''|*[!0-9]*) _pool_n=0 ;; esac
    [ "$_pool_n" -ge 2 ] && _live_pool=1
    if ! _line=$(_keybox_health_line) || [ -z "$_line" ]; then
        # 2026-11-18 修：健康度取不到时**不再剥离检测工具**。
        # 之前这里输出 `off no-engine`，后果是春秋/鸭子被剔出 target.txt → 不进 OMY 的
        # scoop → 拿到设备真实 TEE（真解锁），TEE 卡必红。取不到健康度的原因通常是
        # ta-enhanced 还没 stage（首启时序），此时我们的内置箱子仍是出厂那份，
        # 注入的链至少是"我们的链"；两害相权，注入远好于裸奔。
        if [ -f "$RUNTIME/keybox.xml" ]; then
            printf 'on no-health (inject; health probe not ready)\n'
        else
            printf 'off no-health+no-keybox\n'
        fi
        return 0
    fi
    set -- $_line
    _ok=${1:-0}
    _days=${2:--1}
    _root=${3:-unknown}
    if [ "$_ok" != "1" ]; then
        printf 'off keybox-invalid\n'
        return 0
    fi
    case "$_root" in
        google|google_rkp) : ;;
        *)
            printf 'off root=%s\n' "$_root"
            return 0
            ;;
    esac
    case "$_days" in
        ''|*[!0-9-]*)
            # ok=1 但 days 解析不出来：箱子能验过，按可用处理，别再把检测工具剥掉。
            printf 'on days=unknown root=%s\n' "$_root"
            return 0
            ;;
    esac
    if [ "$_days" -lt 1 ]; then
        # 叶子已经过期/今天到期：注入只会递出过期证书，比裸奔更糟，维持剥离。
        # 2026-11-29 补充：随包副本是单箱（当前 Yurikey58），不是"当期箱 + 长期回退箱"
        # 的两箱池；多箱池只在外部 feed/导入时出现，select_keybox_from_pool 会在主箱
        # 剩不到 1 整天时自动切到后面的可用箱。真走到这里说明**live 里已经没有可用
        # 箱子**（或用户自管的箱子过期了），此时"off"才是诚实的结论，日志/门禁会同时
        # 给出 ERROR。
        # 2026-11-30：但 live 仍是多箱池时，health 取的是 min(天数)，0 天只是主箱的
        # 状态，最后一份长期箱仍可用——不能因此剥掉检测工具。
        if [ "$_live_pool" = 1 ]; then
            printf 'on pool-fallback days=%s root=%s\n' "$_days" "$_root"
            return 0
        fi
        printf 'off days=%s-expired\n' "$_days"
        return 0
    fi
    if [ "$_days" -lt 7 ]; then
        # 2026-11-18 修：门槛从 7 天降到 1 天。keybox 的叶子只有 14 天有效期
        # （Yurikey70: 2026-11-11..2026-11-25），按 ≥7 天判就等于每两周有一半时间
        # 把检测工具剥掉——用户这次报的"引擎都开着还爆 TEE"就是这个窗口。
        printf 'on days=%s-expiring root=%s\n' "$_days" "$_root"
        return 0
    fi
    printf 'on days=%s root=%s\n' "$_days" "$_root"
}

apply_detector_routing() {
    local _want _reason _tgt _tmp _pkg _prev _re _rc
    if [ -f "$DATA/verifier_forge_off" ]; then
        _want=off
        _reason=opt-out
    else
        set -- $(_route_decision)
        _want=${1:-off}
        shift 2>/dev/null || true
        _reason="${*:-unknown}"
    fi
    _re=$(_detector_re)
    for _tgt in "$RUNTIME/target.txt" "$DATA/target.txt"; do
        [ -f "$_tgt" ] || continue
        _tmp="${_tgt}.route.$$"
        # 先用同一份正则把检测工具的三种写法（裸名=AUTO / `!` / `?`）全部剥掉：
        # 旧版 baseline 用的是裸名，AUTO 在 TEE 可用时等于 PATCH——检测工具拿到的是
        # 厂商根签的真实链，界面照样报"未知认证根证书"。剥完再按需重加，逻辑幂等。
        grep -v -E "^[[:space:]]*(${_re})([!?])?[[:space:]]*$" "$_tgt" > "$_tmp" 2>/dev/null
        _rc=$?
        if [ "$_rc" -gt 1 ]; then
            rm -f "$_tmp"
            continue
        fi
        if [ "$_want" = "on" ]; then
            # 必须带 `!`：强制 GENERATE，才会用 keybox 现签一条 Google 根的链；
            # 裸名（AUTO）在 TEE 可用时走 PATCH，链还是厂商根，检测工具不认。
            for _pkg in $DETECTOR_PKGS; do
                printf '%s!\n' "$_pkg" >> "$_tmp"
            done
        fi
        if ! cmp -s "$_tmp" "$_tgt" 2>/dev/null; then
            mv -f "$_tmp" "$_tgt" 2>/dev/null || rm -f "$_tmp"
        else
            rm -f "$_tmp"
        fi
        chmod 644 "$_tgt" 2>/dev/null
    done
    _prev=$(cat "$RUNTIME/.detector_route" 2>/dev/null)
    if [ "$_want $_reason" != "$_prev" ]; then
        printf '%s %s\n' "$_want" "$_reason" > "$RUNTIME/.detector_route" 2>/dev/null
        log_line "INFO target.txt: verifier routing $_want ($_reason)"
    fi
}

# ---------------------------------------------------------------------------
# 作用域导出：target.txt -> OMY 的 injector.toml scoop（2026-11-13）
#
# 引擎换成 Oh My Keymint 之后，作用域不再由引擎读 target.txt，而是读
# /data/misc/keystore/omk/injector.toml 的 `scoop` 数组；两边对不上就是
# 「写进 target.txt 但没生效」的老毛病。这里让 target.txt 继续当唯一真源：
#
#   * pkg / pkg! / pkg? / pkg [box.xml] 一律归一到包名 —— OMY 按包名决定整条 UID
#     走不走软件 KeyMint，没有 PATCH 这一档，模式后缀在这里没有语义；
#   * !/? 仍留在 target.txt 里，供我们自己的路由与日志使用，不丢信息；
#   * [filter]/[intercept] 沿用上游默认（改错会让请求被跳过，不做成开关）；
#   * 原子写 tmp + mv：OMY 的 ConfigObserver 只认 MOVED_TO / CLOSE_WRITE；
#   * 属主 1017:1017 0600：读它的是 keystore2 域里的 keymint。
# 内容没变就不落盘，避免每 15s 触发一次热加载。
OMK_DIR=${OMK_DIR:-/data/misc/keystore/omk}

sync_scoop() {
    local _src="$RUNTIME/target.txt" _dst="$OMK_DIR/injector.toml"
    local _tmp _pkgs _count
    [ -f "$_src" ] || return 0
    mkdir -p "$OMK_DIR" 2>/dev/null

    _pkgs=$(sed -e 's/#.*//' "$_src" 2>/dev/null \
        | sed -e 's/[[:space:]]*$//' -e 's/^[[:space:]]*//' \
        | awk 'NF { print $1 }' \
        | sed -e 's/!$//' -e 's/?$//' \
        | grep -E '^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+$' \
        | sort -u)

    _tmp="$OMK_DIR/.injector.toml.tmp.$$"
    {
        printf '# Generated by XECKernel Pro from %s\n' "$_src"
        printf '# Do not edit: overwritten by the engine carrier every 15s.\n'
        printf 'version = 1\n\nscoop = [\n'
        for _p in $_pkgs; do
            printf '  "%s",\n' "$_p"
        done
        printf ']\n\n[main]\nenabled = true\nlog_level = "debug"\n\n'
        printf '[filter]\nenabled = true\ndeny_packages = []\nblock_android_package = true\nallow_unknown_package = false\n\n'
        printf '[intercept]\nget_security_level = true\nget_key_entry = true\nupdate_subcomponent = true\n'
        printf 'list_entries = true\ndelete_key = true\ngrant = true\nungrant = true\n'
        printf 'get_number_of_entries = true\nlist_entries_batched = true\n'
        printf 'get_supplementary_attestation_info = true\n'
    } > "$_tmp" 2>/dev/null || { rm -f "$_tmp"; return 1; }

    if [ -f "$_dst" ] && cmp -s "$_tmp" "$_dst" 2>/dev/null; then
        # 内容一致就不落盘（OMY 的热加载只看文件事件）；属主不对只补一次 chown，
        # 免得在 chown 不可用的设备上每 15s 触发一次热重载。
        if [ "$(stat -c %u "$_dst" 2>/dev/null)" != "1017" ]; then
            chown 1017:1017 "$_dst" 2>/dev/null
        fi
        rm -f "$_tmp"
        return 0
    fi

    _count=$(printf '%s\n' "$_pkgs" | grep -c . 2>/dev/null)
    chown 1017:1017 "$_tmp" 2>/dev/null
    chmod 0600 "$_tmp" 2>/dev/null
    if mv -f "$_tmp" "$_dst" 2>/dev/null; then
        log_line "INFO scoop: ${_count:-0} package(s) routed to the software KeyMint"
    else
        rm -f "$_tmp" 2>/dev/null
        log_line "ERROR scoop: failed to publish $_dst"
        return 1
    fi
    return 0
}

# ---------------------------------------------------------------------------
# keybox 自动换箱（2026-11-29：打开自有国内镜像 + 多箱选择）
#
# 背景：内置 Yurikey 箱子叶子只有 12~14 天有效期（Yurikey72: 2026-11-19..12-01）。
# 叶子一过期，本文件的验机工具路由就会判 off，检测工具被剥出 target.txt →
# 拿到真实 TEE → Maple 的 TEE/启动状态矛盾项必红；而 APK 内置副本用户自己没法更新。
#
# 2026-11-29 起的策略（与 keybox-feed.sh 的多箱选择配套）：
#   1. 随包副本是**单个可用箱**（keybox.xml 只有 1 个 <Keybox>，当前 Yurikey58，
#      EC+RSA 双 Key），不是"当期箱 + 长期回退箱"的两箱池；多箱池只在外部 feed
#      或用户导入时出现（keybox-feed.sh 的选择器仍完整支持多箱文档：第一份优先，
#      后续作为回退）。选择器每次开机/巡检按 ta-enhanced 的完整校验挑一份能用的
#      单箱落到 live；随包单箱可用时直接用它，多箱池里主箱将过期时切到后面的可用
#      箱——路由不再因为单个箱子到期就整批剥掉检测工具。
#   2. 允许的源：https:// 一律可以；明文 HTTP **只**放行自有国内镜像白名单
#      （XEC_KEYBOX_HTTP_HOSTS）。上游 GitHub 不走明文，也不在任何默认源里。
#   3. 候选必须通过 ta-enhanced 完整校验（全部 ok / Google 根 / key_match /
#      叶子剩余 >= KEYBOX_FEED_MIN_DAYS），叶子序列号不在 keybox-denylist.txt，
#      且剩余天数明显优于在用箱子（防降级）；用户自管箱子一律不动。
#   4. 替换是事务化的：flock 串行 + 备份 + pending 日志，失败可回滚；
#      镜像同步失败不会破坏 live 文件。
#
# 2026-12-16（R-09 第二版审计）：**默认不再联网**。随包单箱 + 从 live 派生的
# OMK 副本足以离线工作；HTTP 源没有签名/清单信任根，默认启用等于给中间人留
# "换一份有效但不同身份/降级箱子"的口子。现在：
#   * XEC_KEYBOX_FEEDS 默认为空；XEC_KEYBOX_HTTP_HOSTS 默认为空；
#   * HTTPS 源：用户显式设置 XEC_KEYBOX_FEEDS=https://... 即可用；
#   * HTTP 源（实验性、仅内网/自有镜像）：必须**同时**显式设置 XEC_KEYBOX_FEEDS
#     和 XEC_KEYBOX_HTTP_HOSTS，且 URL 的 scheme/authority 通过 keybox-feed.sh
#     的严格解析（拒绝 userinfo `@`、畸形端口、空白/反斜杠；主机必须与白名单
#     精确匹配，可带 `host:port`；HTTPS 也要求合法 authority）。
# 选择器（select_keybox_from_pool）本身不联网，默认空 feed 下仍照常工作。
# 要彻底关掉联网换箱：保持 XEC_KEYBOX_FEEDS 为空/未设置即可（默认即关闭）。
# 注意这里用 `-` 而不是 `:-`：空字符串是"明确关闭"，不能被默认值顶掉。
XEC_KEYBOX_FEEDS=${XEC_KEYBOX_FEEDS-${XEC_KEYBOX_FEED-}}
XEC_KEYBOX_HTTP_HOSTS=${XEC_KEYBOX_HTTP_HOSTS:-}

_busybox_bin() {
    local c
    for c in /data/adb/ksu/bin/busybox /data/adb/xudc/bin/busybox; do
        [ -x "$c" ] && { printf '%s\n' "$c"; return 0; }
    done
    c=$(command -v busybox 2>/dev/null)
    [ -n "$c" ] || return 1
    printf '%s\n' "$c"
}

# xudc 可执行文件候选：`xudc keybox omk` 是 OMK 派生助手。设备上的真实布局：
#   /data/adb/xudc             —— 内核态守护进程本体（xudc install 写入，defs::DAEMON_PATH）
#   /data/adb/ksu/bin/xudc     —— 同上的 /data/adb/ksu/bin 别名（defs::DAEMON_LINK_PATH）
#   /data/adb/xudc/bin/xudc    —— 部分历史/备用布局（TeeDiagnostics 也探测此路径）
#   /data/adb/ksu/bin/ksud     —— KernelSU 兼容别名（同一 daemon；/data/adb/ksud 是外部官方实现时会在其前）
#   /data/adb/xecpro/bin/xudc  —— 挂载态工具目录（XECPRO_BIN_DIR）
#   PATH 中的 xudc             —— 模块脚本的 PATH 由 xudc 注入，含 binary dir
# 顺序与 manager TeeDiagnostics 的 XUDC_CANDIDATES 对齐（APK 内 libxeccli.so 只在
# 管理器进程内可用，脚本侧从磁盘布局找）；XUDC_BIN 可覆盖（离线单测 / 非标准安装）。
# 旧版 xudc 不认识 `keybox omk`：`_keybox_derive_omk` 会识别为 unsupported 并让调用方
# 回退到 runtime/随包 OMK，不会误判成 live 不可派生。
_xudc_bin() {
    local _bin
    for _bin in "${XUDC_BIN:-}" \
        /data/adb/xudc \
        /data/adb/ksu/bin/xudc \
        /data/adb/xudc/bin/xudc \
        /data/adb/ksu/bin/ksud \
        /data/adb/xecpro/bin/xudc; do
        [ -n "$_bin" ] || continue
        [ -x "$_bin" ] || continue
        printf '%s\n' "$_bin"
        return 0
    done
    _bin=$(command -v xudc 2>/dev/null) || return 1
    [ -n "$_bin" ] && [ -x "$_bin" ] || return 1
    printf '%s\n' "$_bin"
    return 0
}

# 从 live 单箱派生 EC-only SEC1 OMK：$1=源 XML，$2=输出临时文件。
# 返回 0 仅当助手成功运行且产物非空；多箱池/缺 EC 键/助手缺失/失败一律返回非 0，
# 由调用方回退到随包/运行期 keybox-omk.xml 并记 WARN（绝不把半成品当 OMK）。
# 失败时把助手状态写到 _KB_HELPER_STATE（调用方当前 shell 可读）：
#   ok         派生成功
#   capable    助手支持 `keybox omk`，但这份 live 不可派生（多箱池/缺 EC 键/坏 DER）
#   unsupported 旧版 xudc（没有 keybox 子命令）——此时管理器写的 runtime OMK 可能更新
#   missing    找不到可执行 xudc
_KB_HELPER_STATE=missing
_keybox_derive_omk() {
    local _src="$1" _dst="$2" _bin
    _KB_HELPER_STATE=missing
    [ -f "$_src" ] || return 1
    rm -f "$_dst" 2>/dev/null
    _bin=$(_xudc_bin) || return 1
    if "$_bin" keybox omk "$_src" "$_dst" >/dev/null 2>&1 && [ -s "$_dst" ]; then
        _KB_HELPER_STATE=ok
        return 0
    fi
    rm -f "$_dst" 2>/dev/null
    # 只有确认二进制支持该子命令，才把失败归因于 live 内容；旧版 xudc 会把
    # 未知子命令也报成非零，不能据此把管理器刚写的 runtime OMK 判成陈旧。
    if "$_bin" keybox omk --help >/dev/null 2>&1; then
        _KB_HELPER_STATE=capable
    else
        _KB_HELPER_STATE=unsupported
    fi
    return 1
}

. "$MODPATH/keybox-feed.sh"

# 只读诊断：把「证明里会写什么」与「运行时属性实际是什么」并排写进 .engine.log，
# 供真机排查 2.3.0「检测到TEE伪装模块」的子项（补丁级别 / vbmeta 摘要 / 应用身份）。
# 不写任何配置文件——OMY 的 config.toml 是它自己的真源，改坏了 keymint 会起不来。
log_attest_trust_state() {
    local cfg="$OMK_DIR/config.toml" trust sp vp bp
    sp=$(getprop ro.build.version.security_patch 2>/dev/null)
    vp=$(getprop ro.vendor.build.security_patch 2>/dev/null)
    bp=$(getprop ro.boot.boot_patch_level 2>/dev/null)
    trust=$(sed -n '/^\[trust\]/,/^\[/p' "$cfg" 2>/dev/null \
        | grep -E 'security_patch|os_patchlevel|vendor_patchlevel|boot_patchlevel|verified_boot_state|device_locked' \
        | tr '\n' ' ')
    log_line "INFO trust: prop[security_patch]=${sp:-none} prop[vendor_patch]=${vp:-none} prop[boot_patch]=${bp:-none} vbmeta_digest=$([ -n "$(getprop ro.boot.vbmeta.digest 2>/dev/null)" ] && echo set || echo missing) omk=${trust:-no-config}"
}

# ---------------------------------------------------------------------------
# 只读环境取证（Maple 五/附录 B）：把"命中列表里会出现的路径"逐条记进 .engine.log。
# 只记录、不删除：这些文件多数属于用户自己的工具/其他模块，产品无权替人清空；
# 记录下来的具体路径就是下一轮排查的直接输入。
scan_env_residue() {
    local p found=0
    for p in /data/local/tmp/mount_mask /data/local/tmp/mount_mark /data/local/tmp/resetprop \
             /data/local/tmp/HyperCeiler /data/local/tmp/simpleHook /data/local/tmp/luckys \
             /data/local/stryker /data/DNA /data/system/AppRetention /data/gpu_freq_table.conf \
             /data/swap_config.conf /system/bin/adb /system/bin/fastboot /storage/emulated/0/MT2; do
        if [ -e "$p" ]; then
            log_line "INFO residue: exists $p"
            found=$((found + 1))
        fi
    done
    log_line "INFO residue: /data/local/tmp $(stat -c '%a %u:%g' /data/local/tmp 2>/dev/null), checked=$found; prop pihook/pixelprops/spoof.gms=$(getprop 2>/dev/null | grep -cE 'pihook|pixelprops|spoof.gms'), chunqiu.path_hide=$(getprop persist.chunqiu.path_hide 2>/dev/null), vold_isolation=$(getprop persist.sys.vold_app_data_isolation_enabled 2>/dev/null)"
}

# ---------------------------------------------------------------------------
# 启动态三方一致性取证（Maple 六：「8项设备属性双源核对 / 启动参数原始值交叉验证」）
#
# 属性区与 /proc/cmdline 是两条独立读取路径：属性说 locked/green、cmdline 还带
# androidboot.verifiedbootstate=orange 就是典型的三方矛盾，检测器把它当成"属性被改过"。
# ksud 的 bootstate 会对 cmdline/bootconfig 做 overlay；这里只做**校验与取证**，
# 不一致时打 WARN 并留下两侧原值，不在这里改（改错会连启动都受影响）。
log_boot_consistency() {
    local prop_vbs prop_locked prop_dev prop_verity cmd_vbs cmd_locked cmd_dev
    prop_vbs=$(getprop ro.boot.verifiedbootstate 2>/dev/null)
    prop_locked=$(getprop ro.boot.flash.locked 2>/dev/null)
    prop_dev=$(getprop ro.boot.vbmeta.device_state 2>/dev/null)
    prop_verity=$(getprop ro.boot.veritymode 2>/dev/null)
    cmd_vbs=$(tr ' ' '\n' < /proc/cmdline 2>/dev/null | sed -n 's/^androidboot\.verifiedbootstate=//p' | head -n 1)
    cmd_locked=$(tr ' ' '\n' < /proc/cmdline 2>/dev/null | sed -n 's/^androidboot\.flash\.locked=//p' | head -n 1)
    cmd_dev=$(tr ' ' '\n' < /proc/cmdline 2>/dev/null | sed -n 's/^androidboot\.vbmeta\.device_state=//p' | head -n 1)
    log_line "INFO bootconsistency: prop[vbs=${prop_vbs:-none} locked=${prop_locked:-none} device_state=${prop_dev:-none} verity=${prop_verity:-none}] cmdline[vbs=${cmd_vbs:-absent} locked=${cmd_locked:-absent} device_state=${cmd_dev:-absent}]"
    case "$cmd_vbs" in
        ''|green) : ;;
        *) log_line "WARN bootconsistency: /proc/cmdline 仍为 verifiedbootstate=$cmd_vbs（属性侧是 ${prop_vbs:-none}）——属性与启动参数矛盾，检查 cmdline/bootconfig overlay 是否生效（SUSFS/ksud bootstate）" ;;
    esac
    case "$cmd_locked" in
        ''|1) : ;;
        *) log_line "WARN bootconsistency: /proc/cmdline 仍为 flash.locked=$cmd_locked（属性侧是 ${prop_locked:-none}）" ;;
    esac
    case "$cmd_dev" in
        ''|locked) : ;;
        *) log_line "WARN bootconsistency: /proc/cmdline 仍为 vbmeta.device_state=$cmd_dev（属性侧是 ${prop_dev:-none}）" ;;
    esac
}

# 清理我们自己的瞬时残留（不动用户文件）：feed 临时文件、半截 tmp。
cleanup_stale_artifacts() {
    local f
    for f in "$RUNTIME/.keybox_feed.raw" "$RUNTIME/.keybox_feed.xml"; do
        if [ -f "$f" ]; then
            rm -f "$f" 2>/dev/null && log_line "INFO cleanup: removed stale $(basename "$f")"
        fi
    done
    # 半截 tmp 超过 1 天才算残留（避免删掉另一个 worker 正在写的文件）
    for f in "$RUNTIME"/*.tmp.* "$RUNTIME"/.engine.*.tmp; do
        [ -e "$f" ] || continue
        [ -n "$(find "$f" -maxdepth 0 -mtime +1 2>/dev/null)" ] && {
            rm -rf "$f" 2>/dev/null && log_line "INFO cleanup: removed stale $(basename "$f")"
        }
    done
}
