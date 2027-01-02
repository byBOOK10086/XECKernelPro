#!/system/bin/sh
# ---------------------------------------------------------------------------
# 引擎闸门：决定"这一次到底要不要启动 TEE 引擎、要不要写 keybox"。
#
# 用户定的两类情况一律**不启动、也不写入**（返回非 0，理由写到 stdout）：
#
#   1) 免解锁：bootloader 真的还锁着（临时 root / 免解锁方案）。
#      真锁的设备一旦被注入软件 TEE，重启后 keystore 绑定关系会错乱，
#      而且本来也不需要伪装——所以直接跳过。
#   2) 伪回锁：真的解锁了，但通过改分区把"已锁"的假象做出来了。
#      这种状态下真实可信根已经不是 Google，写进去的箱子只会更不匹配。
# 返回：0 = 可以启动；1 = 跳过（理由已 print）。
# 设计原则：宁可不动，也不要在这些状态下留下半套状态。
# ---------------------------------------------------------------------------

_gate_prop() { getprop "$1" 2>/dev/null | tr -d '\r'; }

# 内核侧 boot_gate 在 bootstate 伪装之前抓到的是**真实**启动值，并把裁定
# （unlocked=1 + 本次 boot_id）落到 /data/adb/ksu/.boot_gate。后面的
# bootstate 会把 ro.boot.* 全部改写成 locked/green，如果这里只看 getprop，
# 我们自己的回锁伪装就会被当成"伪回锁"而永远跳过引擎——31462 真机冷启动
# 就是这样把 keymint 停掉的。先信 boot_gate，再退回属性判断。
_gate_boot_gate_verdict() {
    local file boot_id_path gate_boot unlocked boot_id
    file=${XEC_BOOT_GATE_FILE:-/data/adb/ksu/.boot_gate}
    boot_id_path=${XEC_BOOT_ID_FILE:-/proc/sys/kernel/random/boot_id}
    [ -f "$file" ] || return 1
    gate_boot=$(sed -n 's/^boot_id=//p' "$file" 2>/dev/null | head -n 1 | tr -d '\r')
    unlocked=$(sed -n 's/^unlocked=//p' "$file" 2>/dev/null | head -n 1 | tr -d '\r')
    boot_id=$(cat "$boot_id_path" 2>/dev/null | tr -d '\r\n')
    [ -n "$boot_id" ] && [ "$gate_boot" = "$boot_id" ] || return 1
    case "$unlocked" in
        0) printf 'locked\n'; return 0 ;;
        1) printf 'unlocked\n'; return 0 ;;
        *) return 1 ;;
    esac
}

_gate_properties_allow_unlocked() {
    local flash verified vbmeta
    flash=$(_gate_prop ro.boot.flash.locked | tr -d '[:space:]')
    verified=$(_gate_prop ro.boot.verifiedbootstate | tr '[:upper:]' '[:lower:]' | tr -d '[:space:]')
    vbmeta=$(_gate_prop ro.boot.vbmeta.device_state | tr '[:upper:]' '[:lower:]' | tr -d '[:space:]')
    [ "$flash" = "0" ] || return 1
    case "$verified" in
        orange|red) ;;
        *) return 1 ;;
    esac
    [ -z "$vbmeta" ] || [ "$vbmeta" = "unlocked" ]
}

# --- 1+2) 报"已锁"的一律跳过 ----------------------------------------------
# 从系统内部**无法**区分"真锁"和"解锁后伪装回锁"：我们的内核伪装会同时改写
# 三项事实来源（resetprop 属性、/proc/bootconfig、/proc/cmdline 里的 androidboot.*），
# 三者都读得到 locked/green。所以这里不去猜是哪一种，只要对外口径是"已锁"，就跳过：
#   真锁（免解锁 / 临时 root）→ 本来不该注入软件 TEE；
#   伪回锁（真解锁但伪装成锁）→ 可信根已不是 Google，写箱子只会更不匹配。
_gate_reports_locked() {
    local verdict
    if verdict=$(_gate_boot_gate_verdict); then
        [ "$verdict" = "locked" ]
        return $?
    fi
    ! _gate_properties_allow_unlocked
}

# 主判定：成功返回 0（可以启动），跳过返回 1 并打印理由
engine_gate_check() {
    if _gate_reports_locked; then
        echo "skip: bootloader reports locked (genuine lock or spoofed relock)"; return 1
    fi
    return 0
}
