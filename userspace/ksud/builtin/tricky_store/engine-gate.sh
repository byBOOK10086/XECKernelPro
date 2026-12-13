#!/system/bin/sh
# ---------------------------------------------------------------------------
# 引擎闸门：决定"这一次到底要不要启动 TEE 引擎、要不要写 keybox"。
#
# 用户定的三类情况一律**不启动、也不写入**（返回非 0，理由写到 stdout）：
#
#   1) 免解锁：bootloader 真的还锁着（临时 root / 免解锁方案）。
#      真锁的设备一旦被注入软件 TEE，重启后 keystore 绑定关系会错乱，
#      而且本来也不需要伪装——所以直接跳过。
#   2) 伪回锁：真的解锁了，但通过改分区把"已锁"的假象做出来了。
#      这种状态下真实可信根已经不是 Google，写进去的箱子只会更不匹配。
#   3) 已解锁但已经有别的模块在伪装 TEE 状态。
#      两套注入抢同一个 keystore2，必然互相踩；让先来的那套继续用。
#
# 返回：0 = 可以启动；1 = 跳过（理由已 print）。
# 设计原则：宁可不动，也不要在这些状态下留下半套状态。
# ---------------------------------------------------------------------------

_gate_prop() { getprop "$1" 2>/dev/null | tr -d '\r'; }

# 内核侧 boot_gate 在 bootstate 伪装之前抓到的是**真实**启动值，并把裁定
# （unlocked=1 + 本次 boot_id）落到 /data/adb/ksu/.boot_gate。后面的
# bootstate 会把 ro.boot.* 全部改写成 locked/green，如果这里只看 getprop，
# 我们自己的回锁伪装就会被当成"伪回锁"而永远跳过引擎——31462 真机冷启动
# 就是这样把 keymint 停掉的。先信 boot_gate，再退回属性判断。
_gate_boot_gate_unlocked() {
    local file=/data/adb/ksu/.boot_gate boot_id gate_boot unlocked
    [ -f "$file" ] || return 1
    gate_boot=$(sed -n 's/^boot_id=//p' "$file" 2>/dev/null | head -n 1)
    unlocked=$(sed -n 's/^unlocked=//p' "$file" 2>/dev/null | head -n 1)
    boot_id=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null | tr -d '\r')
    [ -n "$boot_id" ] && [ "$gate_boot" = "$boot_id" ] && [ "$unlocked" = "1" ]
}

# --- 1+2) 报"已锁"的一律跳过 ----------------------------------------------
# 从系统内部**无法**区分"真锁"和"解锁后伪装回锁"：我们的内核伪装会同时改写
# 三项事实来源（resetprop 属性、/proc/bootconfig、/proc/cmdline 里的 androidboot.*），
# 三者都读得到 locked/green。所以这里不去猜是哪一种，只要对外口径是"已锁"，就跳过：
#   真锁（免解锁 / 临时 root）→ 本来不该注入软件 TEE；
#   伪回锁（真解锁但伪装成锁）→ 可信根已不是 Google，写箱子只会更不匹配。
_gate_reports_locked() {
    # 本次 boot 的 boot_gate 已证明真实启动三件套是 unlocked：说明 locked/green
    # 只可能是我们自己的 bootstate 伪装，放行。
    _gate_boot_gate_unlocked && return 1
    [ "$(_gate_prop ro.boot.flash.locked)" = "1" ] || return 1
    [ "$(_gate_prop ro.boot.verifiedbootstate)" = "green" ] || return 1
    return 0
}

# --- 3) 已有别的 TEE 伪装 --------------------------------------------------
# 判据：已经有一个"不是我们引擎目录"的 keymint/注入在跑，或者装了别的 TEE 模块。
_gate_foreign_tee() {
    # 3a) 已经在跑的 keymint，其可执行文件不在我们的引擎目录下
    for p in $(ps -A 2>/dev/null | grep -i keymint | grep -v beanpod | awk '{print $2}'); do
        exe=$(readlink /proc/$p/exe 2>/dev/null)
        case "$exe" in
            ""|*"/tricky_store/engine/"*) : ;;
            *) echo "foreign tee engine running: $exe"; return 0 ;;
        esac
    done
    # 3b) 装了别的 TEE/伪装模块（名字里带 tee/keybox/keymint 且不是我们）
    for d in /data/adb/modules/*; do
        [ -d "$d" ] || continue
        # 停用的模块不会被 Zygisk/init 拉起，不能当成"正在伪装 TEE"。
        [ -f "$d/disable" ] && continue
        [ -f "$d/remove" ] && continue
        id=$(basename "$d")
        case "$id" in
            tricky_store|oh_my_keymint) continue ;;
        esac
        # 子串匹配会把 HMA-OSS 的 entrypoint `...ZygoteEntry` 之类误判成 tee；
        # 只认独立单词（前后不是字母）。
        if [ -f "$d/keybox.xml" ] || [ -f "$d/tee" ] ||
           grep -qsiE '(^|[^a-z])(tee|keybox|keymint)([^a-z]|$)' "$d/module.prop" 2>/dev/null; then
            echo "foreign tee module installed: $id"; return 0
        fi
    done
    return 1
}

# 主判定：成功返回 0（可以启动），跳过返回 1 并打印理由
engine_gate_check() {
    if _gate_reports_locked; then
        echo "skip: bootloader reports locked (genuine lock or spoofed relock)"; return 1
    fi
    if reason=$(_gate_foreign_tee); then
        echo "skip: $reason"; return 1
    fi
    return 0
}

# 供脚本直接调用：需要"跳过"时调用它（会写日志并返回 0，表示调用方应当 return）
engine_gate_block_or_pass() {
    out=$(engine_gate_check 2>&1)
    if [ $? -ne 0 ]; then
        command -v log_line >/dev/null 2>&1 && log_line "INFO gate: $out (engine not started, keybox not written)"
        echo "$out"
        return 1
    fi
    return 0
}
