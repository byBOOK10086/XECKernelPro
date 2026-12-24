#!/system/bin/sh
# 修改版（GPL-3.0 §5(a)）：本文件由 XECKernel Pro 新增，上游 Oh My Keymint 没有对应
# 的可用形态（它的 post-fs-data.sh 只处理自己的模块目录）。改动清单见 NOTICE.md。
#
# 为什么需要这一阶段：
#   OMY 的 keybox/config 落在 /data/misc/keystore/omk，属主必须是 1017 (keystore)。
#   keystore2 在开机很早就会启动并读取该目录；如果等到 service 阶段才建，第一次开机
#   的前若干次证明请求会拿到真实 TEE 的结论（未锁/未知根）。所以这里的活必须在
#   keystore2 起来之前干完——这就是 builtin.rs 里 tricky_store 也要跑 post-fs-data 的原因。
MODPATH=${0%/*}
RUNTIME=/data/adb/tricky_store
LOG_FILE="$RUNTIME/.engine.log"
OMK=/data/misc/keystore/omk
OMK_STATE=/data/adb/omk

mkdir -p "$RUNTIME" 2>/dev/null
chmod 755 "$RUNTIME" 2>/dev/null
log_line() {
    printf '%s %s\n' "$(date '+%F %T')" "$*" >> "$LOG_FILE" 2>/dev/null
}

# 外部同名模块存在时让路（与 service.sh 的判定保持一致）。
# 2026-12-25：内置树自己永远不让位；上游 Oh My Keymint 模块由 ksud 的
# `yield_external_engines()` 在安装/启动时压制（disable + 标记文件）。
BUILTIN_DIR=/data/adb/ksu/builtin/tricky_store
external_engine_active() {
    local dir self
    self="${MODPATH%/}"
    [ "$self" = "$BUILTIN_DIR" ] && return 1
    for dir in /data/adb/modules/oh_my_keymint \
               /data/adb/modules/ohmykeymint; do
        [ "$dir" = "$self" ] && continue
        [ -f "$dir/module.prop" ] || continue
        [ -f "$dir/disable" ] && continue
        [ -f "$dir/remove" ] && continue
        return 0
    done
    return 1
}
if external_engine_active; then
    log_line "INFO post-fs-data: external engine module present, stand down"
    exit 0
fi

# 1) omk 工作目录：keystore2 可以进入，其他人不行。
mkdir -p "$OMK/logs" 2>/dev/null
chmod 0770 "$OMK" "$OMK/logs" 2>/dev/null
if ! chown 1017:1017 "$OMK" "$OMK/logs" 2>/dev/null; then
    log_line "WARN post-fs-data: chown 1017:1017 on $OMK failed (engine may not read its config)"
fi

# 2) Preserve live wrapper identities across Android stop/start. On a cold
# boot /proc no longer contains the recorded owner, so only stale pidfiles go.
mkdir -p "$OMK_STATE" 2>/dev/null
for wrapper in keymint-daemon injector-daemon; do
    pid=$(cat "$OMK_STATE/$wrapper.pid" 2>/dev/null)
    case "$pid" in ''|*[!0-9]*) pid= ;; esac
    expected="$RUNTIME/engine/daemon"
    [ "$wrapper" = injector-daemon ] && expected="$RUNTIME/engine/daemon-injector"
    if [ -z "$pid" ] || [ "$pid" -le 1 ] || ! kill -0 "$pid" 2>/dev/null || \
       ! tr '\0' '\n' < "/proc/$pid/cmdline" 2>/dev/null | grep -qxF "$expected"; then
        rm -f "$OMK_STATE/$wrapper.pid" 2>/dev/null
    fi
done

# OMK 派生助手（_xudc_bin / _keybox_derive_omk）与 feed 配置定义在 engineconf.sh；
# 这里只需要函数定义，不会联网或写文件。缺失时仍可回退随包 keybox-omk.xml。
if [ -f "$MODPATH/engineconf.sh" ]; then
    . "$MODPATH/engineconf.sh"
fi

# 3) keybox 播种：只补缺失，不覆盖用户/引擎自己拉来的副本。
#    实时真源是 $RUNTIME/keybox.xml（管理器、TA 自检都读它），这里把它镜像给 OMY。
#
#    R-04：OMK 1.3.0 只接受 EC-only + 带 `[0]` named-curve 参数的 SEC1 私钥，含 RSA
#    的整份文档会被它判无效并退回模板。所以优先由 live 单箱派生 OMK（同一份
#    `xudc keybox omk`，与 service.sh 的 mirror 完全一致），并同步更新 runtime
#    carrier 副本 `$RUNTIME/keybox-omk.xml`，不让陈旧的 runtime/随包 keybox-omk.xml
#    顶掉可派生的 live 箱。只有 live 是多箱池、缺失或派生助手不可用/失败时才回退
#    到随包/运行期 keybox-omk.xml（记 WARN）。
#    闸门不过（免解锁 / 伪回锁）一律不写。
seed_keybox() {
    local live="$RUNTIME/keybox.xml" dst="$OMK/keybox.xml" tmp="$OMK/.keybox.xml.tmp.$$"
    local omk="$RUNTIME/keybox-omk.xml" derive_tmp="$RUNTIME/.keybox-omk.derive.$$.xml"
    local omk_tmp="$RUNTIME/.keybox-omk.xml.tmp.$$" src="" boxes=0 helper=missing
    # 闸门不过就不写（免解锁 / 伪回锁）。
    if [ -f "$MODPATH/engine-gate.sh" ]; then
        . "$MODPATH/engine-gate.sh"
        engine_gate_check >/dev/null 2>&1 || { log_line "INFO gate: keybox not mirrored"; return 0; }
    fi
    mkdir -p "$RUNTIME" "$OMK" 2>/dev/null
    rm -f "$derive_tmp" 2>/dev/null
    if [ -f "$live" ] && _keybox_derive_omk "$live" "$derive_tmp" 2>/dev/null; then
        helper=ok
        if ! cmp -s "$derive_tmp" "$omk" 2>/dev/null || \
           [ "$(stat -c %a "$omk" 2>/dev/null)" != "644" ]; then
            cp -f "$derive_tmp" "$omk_tmp" 2>/dev/null && \
                chmod 644 "$omk_tmp" 2>/dev/null && \
                mv -f "$omk_tmp" "$omk" 2>/dev/null || {
                    rm -f "$omk_tmp" "$derive_tmp" 2>/dev/null
                    log_line "ERROR post-fs-data: failed to update $omk from live"
                    return 1
                }
        fi
        rm -f "$derive_tmp" 2>/dev/null
        src="$omk"
    else
        rm -f "$derive_tmp" 2>/dev/null
        helper=$_KB_HELPER_STATE
        boxes=$(grep -c '<Keybox' "$live" 2>/dev/null | head -n 1)
        case "$boxes" in ''|*[!0-9]*) boxes=0 ;; esac
        if [ -f "$live" ]; then
            log_line "WARN post-fs-data: live OMK derivation failed (boxes=$boxes helper=$helper); falling back to a packaged OMK copy"
        fi
        # 多箱池/无 live -> 随包 OMK（对应池最后一份）；助手确认支持 `keybox omk`
        # 却在单箱 live 上失败，说明 live 本身不可派生（如无 EC 键），信发布门禁
        # 的随包副本；只有助手缺失或过旧（不认识该子命令）时，管理器写的 runtime
        # 副本才可能是最新真源。
        if [ "$boxes" -ge 2 ] || [ ! -f "$live" ] || [ "$helper" = ok ] || [ "$helper" = capable ]; then
            src="$MODPATH/keybox-omk.xml"
            [ -f "$src" ] || src="$omk"
        else
            src="$omk"
            [ -f "$src" ] || src="$MODPATH/keybox-omk.xml"
        fi
        [ -f "$src" ] || { log_line "WARN post-fs-data: no OMK fallback copy available"; return 0; }
        # Keep the carrier copy aligned with the fallback as well; a stale runtime
        # keybox-omk.xml must not survive here only to be trusted later.
        if cmp -s "$src" "$omk" 2>/dev/null && \
           [ "$(stat -c %a "$omk" 2>/dev/null)" = "644" ]; then
            src="$omk"
        elif cp -f "$src" "$omk_tmp" 2>/dev/null && \
             chmod 644 "$omk_tmp" 2>/dev/null && \
             mv -f "$omk_tmp" "$omk" 2>/dev/null; then
            src="$omk"
        else
            rm -f "$omk_tmp" 2>/dev/null
            log_line "WARN post-fs-data: failed to align $omk with fallback; mirroring fallback directly"
        fi
    fi
    [ -f "$src" ] || return 0
    if [ -f "$dst" ] && cmp -s "$src" "$dst" 2>/dev/null && \
       [ "$(stat -c %u "$dst" 2>/dev/null)" = "1017" ] && \
       [ "$(stat -c %a "$dst" 2>/dev/null)" = "600" ]; then
        return 0
    fi
    cp -f "$src" "$tmp" 2>/dev/null || return 1
    chown 1017:1017 "$tmp" 2>/dev/null
    chmod 0600 "$tmp" 2>/dev/null
    mv -f "$tmp" "$dst" 2>/dev/null || { rm -f "$tmp"; return 1; }
    log_line "INFO post-fs-data: keybox mirrored to $dst"
    return 0
}
seed_keybox

# 4) injector.toml：service.sh 里由 engineconf.sh 的 sync_scoop 全量生成；
#    这里只在完全缺失时给一份空作用域的保底文件，避免 OMY 自己生成默认值后
#    被我们覆盖时触发一次 keymint 重启。
if [ ! -f "$OMK/injector.toml" ]; then
    tmp="$OMK/.injector.toml.tmp.$$"
    cat > "$tmp" <<'EOF'
version = 1

scoop = []

[main]
enabled = true
log_level = "debug"

[filter]
enabled = true
deny_packages = []
block_android_package = true
allow_unknown_package = false

[intercept]
get_security_level = true
get_key_entry = true
update_subcomponent = true
list_entries = true
delete_key = true
grant = true
ungrant = true
get_number_of_entries = true
list_entries_batched = true
get_supplementary_attestation_info = true
EOF
    if [ -s "$tmp" ]; then
        chown 1017:1017 "$tmp" 2>/dev/null
        chmod 0600 "$tmp" 2>/dev/null
        mv -f "$tmp" "$OMK/injector.toml" 2>/dev/null && \
            log_line "INFO post-fs-data: seeded empty injector.toml"
    fi
    rm -f "$tmp" 2>/dev/null
fi

# 5) config.toml：故意不生成。OMY 首启会自己写（含 [crypto] 随机密钥与 [device]
#    自动探测）；我们代写就会变成两份真源，换机/换名都对不上。
exit 0
