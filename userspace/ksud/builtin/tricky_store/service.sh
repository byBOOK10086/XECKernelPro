#!/system/bin/sh
# 修改版（GPL-3.0 §5(a)）：本文件由 XECKernel Pro 重写，改动清单与日期见同目录
# NOTICE.md「本地修改」。运行期引擎为 Oh My Keymint 1.3.0-7742865
# （third_party/OhMyKeymint/UPSTREAM.md，GLA v4，非 GPL）。
#
# 本模块是引擎“载体”：模块身份、生命周期、keybox 真源、作用域（target.txt）与
# 管理器状态都归我们；软件 KeyMint 本体与 keystore2 注入载荷是 OMY 的二进制，
# 由它自己的 daemon / daemon-injector 看护脚本拉起。
#
# 与旧版（TEESimulator）最大的三点不同：
#   1) 没有 supervisor / classes.dex：引擎是原生二进制，进程名 keymint；
#   2) keybox 与作用域必须落到 /data/misc/keystore/omk（属主 1017），不是引擎目录；
#   3) 注入器会按需 kill 并重启 keystore2，所以“重启引擎”不能顺带重启别的服务。
MODPATH=${0%/*}
RUNTIME=/data/adb/tricky_store
ENGINE="$RUNTIME/engine"
COMPAT_DIR=/data/adb/ksu/builtin/tricky_store
LOG_FILE="$RUNTIME/.engine.log"
OMK=/data/misc/keystore/omk
OMK_STATE=/data/adb/omk
ENGINE_ID=omk-1.3.0-7742865

log_line() {
    printf '%s %s\n' "$(date '+%F %T')" "$*" >> "$LOG_FILE" 2>/dev/null
}

# Kernel locks are released automatically when a worker exits or is stopped.
worker_lock() {
    exec 8>"$RUNTIME/.worker-$1.lock" || return 1
    if command -v flock >/dev/null 2>&1; then
        flock -n 8
    else
        local bb
        for bb in /data/adb/ksu/bin/busybox /data/adb/xecpro/bin/busybox /data/adb/magisk/busybox; do
            [ -x "$bb" ] && { "$bb" flock -n 8; return $?; }
        done
        return 1
    fi
}

stage_file() {
    local source="$1" target="$2" mode="$3" tmp="${target}.tmp.$$"
    local parent="${target%/*}"
    mkdir -p "$parent" 2>/dev/null || return 1
    rm -f "$tmp"
    cp -f "$source" "$tmp" 2>/dev/null || {
        log_line "ERROR failed to copy $source"
        rm -f "$tmp"
        return 1
    }
    chmod "$mode" "$tmp" 2>/dev/null || {
        log_line "ERROR failed to chmod $tmp"
        rm -f "$tmp"
        return 1
    }
    mv -f "$tmp" "$target" 2>/dev/null || {
        log_line "ERROR failed to install $target"
        rm -f "$tmp"
        return 1
    }
}

label_data_path() {
    local path="$1"
    if command -v chcon >/dev/null 2>&1 && chcon --reference=/data/adb "$path" 2>/dev/null; then
        return 0
    fi
    if command -v busybox >/dev/null 2>&1 && busybox chcon --reference=/data/adb "$path" 2>/dev/null; then
        return 0
    fi
    return 0
}

# 模块自述归一化：老设备上 /data/adb/tricky_store/module.prop 可能还是把上游引擎名
# 写进 name 的旧副本，检测器能按名字直接命中。只在确实带旧名时改写。
_normalize_module_prop() {
    local mp="$RUNTIME/module.prop"
    [ -f "$mp" ] || return 0
    grep -qE 'TEESimulator|Oh My Keymint' "$mp" 2>/dev/null || return 0
    sed -i 's/^name=.*/name=系统密钥组件/' "$mp" 2>/dev/null
    sed -i '/^updateJson=/d' "$mp" 2>/dev/null
    log_line "INFO module.prop normalized (no upstream engine name in the UI)"
}

# 内置引擎位于 /data/adb/ksu/builtin/tricky_store。判定“外部模块占位”时必须
# 排除 $MODPATH，否则内置树会把自己当作外部 TrickyStore 并停止启动。
SELF_DIR="${MODPATH%/}"
BUILTIN_DIR=/data/adb/ksu/builtin/tricky_store

# 管理器内置引擎持有注入面。无论 TEE 总开关开或关，外部 TrickyStore/OMK 都保持
# suppressed；让位由 ksud 的 `yield_external_engines()` 统一完成（写 disable 与
# `.xudc_suppressed_by_builtin`），避免两套脚本同时 stand down。
active_module_dir() {
    local dir="$1"
    [ "$dir" = "$SELF_DIR" ] && return 1
    [ -f "$dir/module.prop" ] || return 1
    [ -f "$dir/disable" ] && return 1
    [ -f "$dir/remove" ] && return 1
    return 0
}

external_engine_active() {
    local dir
    if [ "$SELF_DIR" = "$BUILTIN_DIR" ]; then
        return 1
    fi
    [ -f "$BUILTIN_DIR/module.prop" ] && return 0
    for dir in /data/adb/modules/tricky_store \
               /data/adb/modules/.tricky_store \
               /data/adb/modules/oh_my_keymint \
               /data/adb/modules/ohmykeymint; do
        active_module_dir "$dir" && return 0
    done
    return 1
}

mkdir -p "$RUNTIME" || exit 1
chmod 755 "$RUNTIME" 2>/dev/null
touch "$LOG_FILE" 2>/dev/null || exit 1
label_data_path "$RUNTIME"
_normalize_module_prop

if external_engine_active; then
    log_line "INFO builtin engine stand down: external engine module is present"
    exit 0
fi

# ---------------------------------------------------------------------------
# 引擎落盘（整目录原子替换）
# ---------------------------------------------------------------------------
# 引擎文件 10MB（keymint 7.75MB + inject 2.34MB），逐文件 stage 会留下半套状态；
# 这里先铺到 .engine.<pid>.tmp，再整目录换。版本戳最后写，中断即下次重试。
VER=$(sed -n 's/^versionCode=//p' "$MODPATH/module.prop" 2>/dev/null)
[ -n "$VER" ] || VER=0
CUR=$(cat "$RUNTIME/.engine_version" 2>/dev/null)
need_stage=0
[ "$CUR" = "$VER $ENGINE_ID" ] || need_stage=1
for f in daemon daemon-injector libs/arm64-v8a/keymint libs/arm64-v8a/inject LICENSE.1 LICENSE.2 AOSP.Apache-license-2.0.txt README.md; do
    [ -f "$ENGINE/$f" ] || { need_stage=1; break; }
    if command -v cmp >/dev/null 2>&1; then
        cmp -s "$MODPATH/engine/$f" "$ENGINE/$f" || { need_stage=1; break; }
    else
        [ "$(wc -c < "$MODPATH/engine/$f")" = "$(wc -c < "$ENGINE/$f")" ] || { need_stage=1; break; }
    fi
done

if [ "$need_stage" = 1 ]; then
    log_line "INFO engine: staging $ENGINE_ID (versionCode=$VER)"
    STAGE_DIR="$RUNTIME/.engine.$$.tmp"
    rm -rf "$STAGE_DIR"
    mkdir -p "$STAGE_DIR/libs/arm64-v8a" || exit 1
    for f in daemon daemon-injector; do
        stage_file "$MODPATH/engine/$f" "$STAGE_DIR/$f" 755 || { rm -rf "$STAGE_DIR"; exit 1; }
    done
    for f in keymint inject; do
        stage_file "$MODPATH/engine/libs/arm64-v8a/$f" "$STAGE_DIR/libs/arm64-v8a/$f" 755 || {
            rm -rf "$STAGE_DIR"; exit 1
        }
    done
    for f in LICENSE.1 LICENSE.2 AOSP.Apache-license-2.0.txt README.md; do
        stage_file "$MODPATH/engine/$f" "$STAGE_DIR/$f" 644 || { rm -rf "$STAGE_DIR"; exit 1; }
    done
    rm -rf "$ENGINE"
    mv -f "$STAGE_DIR" "$ENGINE" || { rm -rf "$STAGE_DIR"; exit 1; }
    printf '%s\n' "$VER $ENGINE_ID" > "$RUNTIME/.engine_version.probe" 2>/dev/null
    mv -f "$RUNTIME/.engine_version.probe" "$RUNTIME/.engine_version" 2>/dev/null
    label_data_path "$ENGINE"
    label_data_path "$ENGINE/libs/arm64-v8a/keymint"
    label_data_path "$ENGINE/libs/arm64-v8a/inject"
    sync
fi

# Compatibility directory：TA_enhanced 的旧脚本仍会找 /data/adb/ksu/builtin/tricky_store。
mkdir -p "$COMPAT_DIR" || exit 1
printf 'xecpro compatibility directory\n' > "$COMPAT_DIR/.xecpro_compat" 2>/dev/null
chmod 600 "$COMPAT_DIR/.xecpro_compat" 2>/dev/null
label_data_path "$COMPAT_DIR"

# ---------------------------------------------------------------------------
# omk 工作目录（post-fs-data 已建；这里兜底，属主错就纠正）
# ---------------------------------------------------------------------------
mkdir -p "$OMK/logs" "$OMK_STATE" 2>/dev/null
chmod 0770 "$OMK" "$OMK/logs" 2>/dev/null
_omk_uid=$(stat -c %u "$OMK" 2>/dev/null)
if [ "$_omk_uid" != "1017" ]; then
    chown 1017:1017 "$OMK" "$OMK/logs" 2>/dev/null || \
        log_line "WARN omk: chown 1017 failed (owner=$_omk_uid); engine may not read keybox"
fi

# Upstream wrappers prefer these global override files. Preserve them before
# selecting our pinned payload; never silently execute a stale external build.
for f in keymint inject; do
    if [ -e "$OMK_STATE/$f" ] || [ -L "$OMK_STATE/$f" ]; then
        backup="$OMK_STATE/$f.pre-xec"
        if [ -e "$backup" ] || [ -L "$backup" ]; then
            log_line "ERROR existing override backup at $backup; refusing to overwrite"
            exit 1
        fi
        mv "$OMK_STATE/$f" "$backup" || exit 1
        log_line "INFO preserved upstream binary override at $backup"
    fi
done

# ---------------------------------------------------------------------------
# keybox：真源 $RUNTIME/keybox.xml，镜像到 omk（OMY 读的那份）
# ---------------------------------------------------------------------------
_kb_sha() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" 2>/dev/null | cut -c1-16
    elif command -v md5sum >/dev/null 2>&1; then
        md5sum "$1" 2>/dev/null | cut -c1-16
    else
        printf 'size-%s' "$(wc -c < "$1" 2>/dev/null | tr -d ' ')"
    fi
}

_kb_device_id() {
    sed -n 's/.*DeviceID="\([^"]*\)".*/\1/p' "$1" 2>/dev/null | head -n 1
}

# 随包副本是"池"（可含多份 <Keybox>）：这里只数个数，具体用哪份由下面的
# select_keybox_from_pool 决定（它按校验结果选，日志也只写序号/天数/短 sha）。
_kb_box_count() {
    grep -c '<Keybox' "$1" 2>/dev/null | head -n 1
}

_kb_looks_valid() {
    grep -q '<AndroidAttestation' "$1" 2>/dev/null || return 1
    grep -q '<Keybox' "$1" 2>/dev/null || return 1
    [ "$(grep -c 'BEGIN CERTIFICATE' "$1" 2>/dev/null)" -ge 2 ] || return 1
    return 0
}

_KB_LIVE="$RUNTIME/keybox.xml"
_KB_SHIPPED="$MODPATH/keybox.xml"
_KB_STAMP="$RUNTIME/.keybox_shipped"
_KB_OMK="$OMK/keybox.xml"

if [ ! -f "$_KB_LIVE" ]; then
    if stage_file "$_KB_SHIPPED" "$_KB_LIVE" 644; then
        log_line "INFO keybox: seeded from bundled pool ($(_kb_box_count "$_KB_LIVE") box(es), first DeviceID=$(_kb_device_id "$_KB_LIVE") sha=$(_kb_sha "$_KB_LIVE"))"
    else
        log_line "ERROR keybox: failed to seed from bundled copy"
    fi
fi
_kb_ship_sha=$(_kb_sha "$_KB_SHIPPED")
_kb_prev_ship=$(cat "$_KB_STAMP" 2>/dev/null)
_kb_live_sha=$(_kb_sha "$_KB_LIVE")
# 只升级仍是上一版随包内容的 live；用户或引擎拉来的箱子不动。live 通常是
# 从池里选出的单箱，因此只有 sha 仍等于上一版随包副本时才会被这里替换。
if [ -n "$_kb_ship_sha" ] && [ "$_kb_live_sha" = "$_kb_prev_ship" ] && [ "$_kb_live_sha" != "$_kb_ship_sha" ]; then
    if stage_file "$_KB_SHIPPED" "$_KB_LIVE" 644; then
        log_line "INFO keybox: upgraded to this build's bundled pool ($(_kb_box_count "$_KB_LIVE") box(es), sha $_kb_live_sha -> $(_kb_sha "$_KB_LIVE"))"
        _kb_live_sha=$(_kb_sha "$_KB_LIVE")
    else
        log_line "ERROR keybox: upgrade to bundled copy failed"
    fi
fi
if [ -n "$_kb_ship_sha" ]; then
    printf '%s\n' "$_kb_ship_sha" > "$_KB_STAMP" 2>/dev/null
fi
chmod 644 "$_KB_LIVE" 2>/dev/null

# 镜像到 omk：OMY 在 keystore2 进程里以 uid=keystore 读它，所以 1017:1017 0600。
# 原子写（tmp + mv）：OMY 的 ConfigObserver 认 MOVED_TO / CLOSE_WRITE。
#
# OMK 真源从当前 live 单箱派生（EC-only + SEC1 + named-curve 参数），调用方
# 必须持有 keybox_lock。只有 live 是多箱池、助手不可用或派生失败时，才回退到
# 随包/运行期 keybox-omk.xml 并记录 WARN，同时对齐 runtime 副本。
_KB_CARRIER_OMK="$RUNTIME/keybox-omk.xml"

# 把派生/回退得到的 OMK 原子写入 carrier 副本（644）；内容与权限已一致时不写。
_kb_write_carrier_omk() {
    local src="$1" dst="$_KB_CARRIER_OMK" tmp="$RUNTIME/.keybox-omk.xml.tmp.$$"
    if [ -f "$dst" ] && cmp -s "$src" "$dst" 2>/dev/null && \
       [ "$(stat -c %a "$dst" 2>/dev/null)" = "644" ]; then
        return 0
    fi
    cp -f "$src" "$tmp" 2>/dev/null || { rm -f "$tmp"; return 1; }
    chmod 644 "$tmp" 2>/dev/null || { rm -f "$tmp"; return 1; }
    mv -f "$tmp" "$dst" 2>/dev/null || { rm -f "$tmp"; return 1; }
    return 0
}

# 原子写引擎实际读取的 /data/misc/keystore/omk/keybox.xml（1017:1017 0600）。
_kb_mirror_omk_target() {
    local src="$1" tmp="$OMK/.keybox.xml.tmp.$$"
    if [ -f "$_KB_OMK" ] && cmp -s "$src" "$_KB_OMK" 2>/dev/null && \
       [ "$(stat -c %u "$_KB_OMK" 2>/dev/null)" = "1017" ] && \
       [ "$(stat -c %a "$_KB_OMK" 2>/dev/null)" = "600" ]; then
        return 0
    fi
    cp -f "$src" "$tmp" 2>/dev/null || return 1
    chown 1017:1017 "$tmp" 2>/dev/null && chmod 0600 "$tmp" 2>/dev/null || { rm -f "$tmp"; return 1; }
    mv -f "$tmp" "$_KB_OMK" 2>/dev/null || { rm -f "$tmp"; return 1; }
    log_line "INFO keybox: mirrored to $OMK (DeviceID=$(_kb_device_id "$_KB_OMK") sha=$(_kb_sha "$_KB_OMK"))"
    return 0
}

_mirror_keybox_unlocked() {
    local live="$RUNTIME/keybox.xml" tmp="$RUNTIME/.keybox-omk.derive.$$.xml"
    local boxes=0 omksrc="" helper=missing
    # 闸门拒绝（免解锁 / 伪回锁）时不写任何 keybox/OMK。ENGINE_ALLOWED 由 service.sh
    # 在 source 之后设置；未设置的直接调用/单测默认放行。
    if [ "${ENGINE_ALLOWED:-1}" = "0" ]; then
        return 0
    fi
    [ -f "$live" ] || return 0
    rm -f "$tmp" 2>/dev/null
    if _keybox_derive_omk "$live" "$tmp"; then
        helper=ok
        if ! _kb_write_carrier_omk "$tmp"; then
            rm -f "$tmp" 2>/dev/null
            log_line "ERROR keybox: failed to update $RUNTIME/keybox-omk.xml from live"
            return 1
        fi
        rm -f "$tmp" 2>/dev/null
        omksrc="$_KB_CARRIER_OMK"
    else
        rm -f "$tmp" 2>/dev/null
        helper=$_KB_HELPER_STATE
        boxes=$(grep -c '<Keybox' "$live" 2>/dev/null | head -n 1)
        case "$boxes" in ''|*[!0-9]*) boxes=0 ;; esac
        log_line "WARN keybox: live OMK derivation failed (boxes=$boxes helper=$helper); falling back to a packaged OMK copy"
        # Multi-box pool / missing live: the packaged OMK matches the pool's last
        # box. A capable helper failing on a single-box live means the live
        # document itself is not derivable (e.g. no EC key), so trust the
        # release-gated packaged copy over a possibly stale runtime copy. Only
        # when the helper is missing or too old to know `keybox omk` is the
        # manager-written runtime copy the freshest available source.
        if [ "$boxes" -ge 2 ] || [ "$helper" = ok ] || [ "$helper" = capable ]; then
            omksrc="$MODPATH/keybox-omk.xml"
            [ -f "$omksrc" ] || omksrc="$_KB_CARRIER_OMK"
        else
            omksrc="$_KB_CARRIER_OMK"
            [ -f "$omksrc" ] || omksrc="$MODPATH/keybox-omk.xml"
        fi
        [ -f "$omksrc" ] || { log_line "WARN keybox: no OMK fallback copy available"; return 1; }
        # Align the carrier copy with the fallback so a stale runtime OMK cannot
        # shadow the live box later; `_kb_write_carrier_omk` is a no-op when equal.
        if ! _kb_write_carrier_omk "$omksrc"; then
            log_line "ERROR keybox: failed to align $RUNTIME/keybox-omk.xml with fallback"
            return 1
        fi
        omksrc="$_KB_CARRIER_OMK"
    fi
    _kb_mirror_omk_target "$omksrc"
}

if [ -f "$_KB_LIVE" ] && ! _kb_looks_valid "$_KB_LIVE"; then
    log_line "WARN keybox: live copy failed structural check (sha=$(_kb_sha "$_KB_LIVE")) — engine will report an expired/unknown root until a fresh keybox lands"
fi

# ---------------------------------------------------------------------------
# 作用域：target.txt（我们） -> injector.toml 的 scoop（OMY）
# ---------------------------------------------------------------------------
DATA=/data/adb/.xudc_secure
mkdir -p "$DATA" 2>/dev/null
chmod 755 "$DATA" 2>/dev/null

. "$MODPATH/engineconf.sh"
. "$MODPATH/engine-gate.sh"
# 用户定的两类状态（免解锁 / 伪回锁）一律不启动、也不写 keybox。
ENGINE_ALLOWED=1
if ! GATE_REASON=$(engine_gate_check 2>&1); then
    ENGINE_ALLOWED=0
    log_line "INFO gate: $GATE_REASON - engine not started, keybox not written"
fi
# 多箱选择：把池里"现在就能用"的那份落到 live（单箱），再镜像给引擎。
# 失败不致命：live 仍是随包池，OMY 会取池里最后一份箱子，而发布门禁保证
# "最后一份箱子可用"，所以这个失败路径也不会拿到过期链。
# 选箱器尚未就绪时先把池的最后一份长期箱落成单箱；否则 health 对整池取
# min(天数)，主箱临近过期会让首轮路由误判为 off。
# 闸门拒绝时不选择、不写 live/OMK（"不启动、也不写 keybox"）。
if [ "$ENGINE_ALLOWED" = "1" ]; then
    select_keybox_from_pool || install_last_box_from_pool || \
        log_line "WARN keybox: pool selection failed; keeping the bundled pool as the live copy"
    log_keybox_selection
    mirror_keybox
fi

if [ ! -f "$RUNTIME/target.txt" ]; then
    stage_file "$MODPATH/target.txt" "$RUNTIME/target.txt" 644 || exit 1
fi
if [ ! -f "$RUNTIME/security_patch.txt" ]; then
    printf 'system=prop\n' > "$RUNTIME/security_patch.txt" || exit 1
fi
if [ ! -f "$DATA/target.txt" ]; then
    stage_file "$MODPATH/target.txt" "$DATA/target.txt" 644 || exit 1
fi
if [ ! -f "$DATA/security_patch.txt" ]; then
    printf 'system=prop\n' > "$DATA/security_patch.txt" || exit 1
fi

merge_baseline "$RUNTIME/target.txt" "$MODPATH/target.baseline.txt"
merge_baseline "$DATA/target.txt" "$MODPATH/target.baseline.txt"
apply_detector_routing
sync_conf target.txt
sync_conf security_patch.txt
chmod 644 "$RUNTIME/target.txt" "$RUNTIME/security_patch.txt" 2>/dev/null
chmod 644 "$DATA/target.txt" "$DATA/security_patch.txt" 2>/dev/null
log_target_coverage
sync_scoop

label_data_path "$DATA"

# ---------------------------------------------------------------------------
# /data/local/tmp 归位（Maple 五：「临时目录权限检测 / 归属检测 / 时间戳检测」）
#
# 普通应用默认就能 stat/lstat 这个目录：模块或隐藏工具把它改成 777、把属主从
# shell:shell 改掉、或者留下改过时间戳的残留，都会成为命中的直接证据。这里只在
# 权限/属主偏离 Android 默认态时归位一次（幂等），不删内容、不回写时间戳——回写
# mtime/ctime 本身会造出新的「状态变更晚于修改」差异，正是文档里点名不要做的。
# ---------------------------------------------------------------------------
normalize_local_tmp() {
    local d=/data/local/tmp _mode _uid _gid
    [ -d "$d" ] || return 0
    _mode=$(stat -c %a "$d" 2>/dev/null)
    _uid=$(stat -c %u "$d" 2>/dev/null)
    _gid=$(stat -c %g "$d" 2>/dev/null)
    if [ -n "$_mode" ] && [ "$_mode" != "771" ]; then
        chmod 771 "$d" 2>/dev/null && log_line "INFO tmpdir: /data/local/tmp mode $_mode -> 771"
    fi
    # shell = uid/gid 2000
    if [ -n "$_uid" ] && { [ "$_uid" != "2000" ] || [ "$_gid" != "2000" ]; }; then
        chown 2000:2000 "$d" 2>/dev/null && log_line "INFO tmpdir: /data/local/tmp owner $_uid:$_gid -> 2000:2000"
    fi
}
normalize_local_tmp

# ---------------------------------------------------------------------------
# 启动两个守护进程（OMY 自己的看护脚本，内部会自动重启子进程）
# ---------------------------------------------------------------------------
# 幂等启动：管理器/TA 都可能再跑一次 service.sh，重复拉起会得到两份看护循环，
# 每份都在自己的循环里重启 keymint，最后 keystore2 被反复注入。
_daemon_alive() {
    local pidfile="$1" marker="$2" pid
    pid=$(cat "$pidfile" 2>/dev/null)
    case "$pid" in ''|*[!0-9]*) return 1 ;; esac
    [ "$pid" -gt 1 ] || return 1
    kill -0 "$pid" 2>/dev/null || return 1
    tr '\0' '\n' < "/proc/$pid/cmdline" 2>/dev/null | grep -qxF "$marker" || return 1
    return 0
}

_start_engine() (
    local which="$1"
    worker_lock "start-$which" || return 0
    if [ "$which" = "injector" ]; then
        if _daemon_alive "$OMK_STATE/injector-daemon.pid" "$ENGINE/daemon-injector"; then
            log_line "INFO engine: injector daemon already running, not starting a second one"
            return 0
        fi
        cd "$ENGINE" || return 1
        sh "$ENGINE/daemon-injector" >> "$LOG_FILE" 2>&1 8>&- &
        printf '%s\n' "$!" > "$OMK_STATE/injector-daemon.pid" 2>/dev/null
    else
        if _daemon_alive "$OMK_STATE/keymint-daemon.pid" "$ENGINE/daemon"; then
            log_line "INFO engine: keymint daemon already running, not starting a second one"
            return 0
        fi
        cd "$ENGINE" || return 1
        sh "$ENGINE/daemon" >> "$LOG_FILE" 2>&1 8>&- &
        printf '%s\n' "$!" > "$OMK_STATE/keymint-daemon.pid" 2>/dev/null
    fi
    return 0
)

_engine_pid() {
    pidof keymint 2>/dev/null | awk '{print $1}'
}

_keystore_pid() {
    pidof keystore2 2>/dev/null | awk '{print $1}'
}

# 注入是否生效：keystore2 的 maps 里有没有我们的 inject 载荷。
_engine_injected() {
    sh "$MODPATH/injection-status.sh"
}

if [ "$ENGINE_ALLOWED" = "1" ]; then
    _start_engine keymint
    _start_engine injector
fi
log_line "INFO engine $ENGINE_ID launched (keymint pid=$(_engine_pid), injector armed)"

capture_engine_state() {
    local pid injected logtail
    pid=$(_engine_pid)
    if [ -n "$pid" ]; then
        log_line "INFO engine: keymint alive (pid=$pid)"
    else
        log_line "WARN engine: keymint NOT running — keystore2 is not intercepted, attestation stays the real TEE one"
    fi
    if _engine_injected; then
        log_line "INFO engine: keystore2 injected (pid=$(_keystore_pid))"
    else
        log_line "WARN engine: keystore2 NOT injected yet — injector may still be waiting for keystore2"
    fi
    logtail=$(tail -n 6 "$OMK/logs/keymint.log" 2>/dev/null)
    [ -z "$logtail" ] && logtail=$(tail -n 6 "$OMK/logs/injector.log" 2>/dev/null)
    if [ -n "$logtail" ]; then
        printf 'INFO engine omk log:\n%s\n' "$logtail" >> "$LOG_FILE" 2>/dev/null
    fi
    # 45s 复算：首启时 ta-enhanced 可能还没 stage，engineconf 的验机工具路由会先按
    # "no-health" 注入；这里等 TA 就绪后再按真实 keybox 健康度收敛一次。
    # 必须先换箱、选箱并镜像，再计算路由；相反顺序会用旧主箱生成一段最长
    # 5 分钟的过期路由。换箱失败不中断开机，闸门拒绝时不写 keybox。
    if [ "${ENGINE_ALLOWED:-0}" = "1" ]; then
        refresh_keybox_if_stale
        select_keybox_from_pool || install_last_box_from_pool
        mirror_keybox
        log_keybox_selection
    fi
    apply_detector_routing
    sync_scoop
    log_attest_trust_state
    scan_env_residue
    log_boot_consistency
    cleanup_stale_artifacts
    log_target_coverage
}

( worker_lock capture || exit 0; sleep 45; capture_engine_state ) >/dev/null 2>&1 &

# 看护：keymint 或 injector 的看护进程都没了才重拉；子进程崩了由 OMY 自己循环重启。
engine_watchdog() {
    local _pid _attempts=0 _now _last_try=0 _injection
    while :; do
        sleep 300
        _pid=$(_engine_pid)
        _engine_injected
        _injection=$?
        if [ -n "$_pid" ]; then
            if [ "$_injection" = 0 ]; then _attempts=0; continue; fi
            if [ "$_injection" != 1 ]; then
                log_line "INFO engine: injection observation unavailable; no restart requested"
                continue
            fi
        fi
        _now=$(date +%s 2>/dev/null || echo 0)
        if [ "$_attempts" -ge 3 ] && [ "$_last_try" != "0" ] && \
           [ $(( _now - _last_try )) -lt 3600 ]; then
            continue
        fi
        _attempts=$((_attempts + 1))
        _last_try=$_now
        log_line "ERROR engine: keymint=$(_engine_pid) injected=$(_engine_injected && echo yes || echo no) — restarting engine (attempt $_attempts)"
        log_target_coverage
        # Existing wrappers can be alive while their child or injection is stale.
        # Use the upstream per-daemon requests; merely calling _start_engine
        # returns early for those wrappers and performs no recovery.
        : > "$OMK_STATE/restart.keymint"
        : > "$OMK_STATE/restart.injector"
        _start_engine keymint
        _start_engine injector
        sleep 30
        if [ -n "$(_engine_pid)" ] && _engine_injected; then
            log_line "INFO engine: restarted and injected (pid=$(_engine_pid))"
            _attempts=0
        else
            log_line "ERROR engine: recovery incomplete (keymint or injection missing)"
        fi
    done
}
( worker_lock watchdog || exit 0; sleep 90; engine_watchdog ) >/dev/null 2>&1 &

# 15s 对账：target/security_patch 双向同步 + scoop 重算 + keybox 镜像。
# scoop 变化由 OMY 的 watcher 热加载，不需要重启 keymint。
#
# 每轮先采样输入的大小、mtime、属主和权限；采样不变就只 sleep，避免固定
# 启动 sha/cmp/sed/awk 子进程制造可测的时延噪声。输入变化后才对账，最长生效
# 延迟仍为 15 秒。
_sync_input_stamp() {
    # 一次 stat 取全部输入；缺失的文件少一行，采样值同样会变，于是
    # "镜像/副本被删"也会触发一轮对账把它们放回去。
    stat -c '%n %s %y %u %a' \
        "$RUNTIME/target.txt" "$DATA/target.txt" \
        "$RUNTIME/security_patch.txt" "$DATA/security_patch.txt" \
        "$RUNTIME/keybox.xml" "$OMK/keybox.xml" "$OMK/injector.toml" 2>/dev/null
}

( worker_lock sync || exit 0; _n=0; _stamp=""; while :; do
    sleep 15
    _n=$((_n + 1))
    _now=$(_sync_input_stamp)
    # stat 不可用/全部路径都读不到时 _now 为空：退回旧的"每轮都跑"，宁可多
    # 一点噪声也不能让 target/keybox 的改动永远不生效。
    if [ -z "$_now" ] || [ "$_now" != "$_stamp" ]; then
        sync_conf target.txt
        sync_conf security_patch.txt
        sync_scoop
        [ "${ENGINE_ALLOWED:-0}" = "1" ] && mirror_keybox
        # 对账自己会写 live/镜像/injector.toml，重新采样，免得下一轮把
        # "自己刚写的"当成外部改动再空跑一遍。
        _stamp=$(_sync_input_stamp)
    fi
    # keybox 先行：换箱/选箱/镜像都排在路由之前（换箱失败不影响后面的步骤）。
    # 首启 10 分钟每 1 分钟一轮，稳定后也是 1 分钟一轮；选择器有自己的快路径，
    # 健康时只跑一次离线 health，不会重复跑校验器。闸门拒绝时不联网/不选箱。
    if [ $((_n % 4)) -eq 0 ]; then
        if [ "${ENGINE_ALLOWED:-0}" = "1" ]; then
            _kb_prev=$(feed_sha "$RUNTIME/keybox.xml" 2>/dev/null)
            refresh_keybox_if_stale
            select_keybox_from_pool || install_last_box_from_pool
            mirror_keybox
            _kb_now=$(feed_sha "$RUNTIME/keybox.xml" 2>/dev/null)
            # 真换了箱子就立刻重算路由，不等 5 分钟的常规节奏——否则"主箱今天到期、
            # 选择器刚切到回退箱"之后，路由还会按旧箱的健康度再判一次 off。
            [ "$_kb_prev" != "$_kb_now" ] && apply_detector_routing
        fi
    fi
    # 验机工具路由：首启 10 分钟每 1 分钟重算一次（ta-enhanced 可能还没 stage），
    # 稳定后降到 5 分钟一次。
    if [ "$_n" -le 40 ]; then
        [ $((_n % 4)) -eq 0 ] && apply_detector_routing
    else
        [ $((_n % 20)) -eq 0 ] && apply_detector_routing
    fi
  done ) >/dev/null 2>&1 &

exit 0
