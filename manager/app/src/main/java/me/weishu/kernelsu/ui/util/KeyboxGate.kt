package me.weishu.kernelsu.ui.util

import androidx.annotation.StringRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.R

/**
 * 写 keybox 前的真实 bootloader 闸门（R-06）。
 *
 * 用户定的规则：命中任一条就**不写箱子、不启动引擎**——
 *   1. 没有 root（预览包 / 未授权）；
 *   2. 本次启动的真实 bootloader 状态不是「完整解锁三元组」——真锁、免解锁（伪回锁）、
 *      环境隐藏 TEE 或未形成完整三元组的临时解锁。
 *
 * 旧实现通过宿主 `SystemProperties` 读 `ro.boot.flash.locked` / `ro.boot.verifiedbootstate`：
 * 但本项目在健康设备上本来就会用 resetprop 把这些属性改成 locked/green（TEE 伪装），
 * 于是「正常伪装」会被误判成「伪回锁」而跳过自动签发（审计 R-06）。
 *
 * 现在只认 ksud 在 bootstate 伪装**之前**写入 `/data/adb/ksu/.boot_gate` 的原始裁定：
 * `unlocked=1|0`、`boot_id=<capture 时的 boot_id>`，以及原始 `flash/verified/vbmeta` 三元组
 * （见 `userspace/ksud/src/boot_gate.rs`）。gate 只对捕获它的那次启动有效，所以必须拿
 * `/proc/sys/kernel/random/boot_id` 校验 boot_id；缺失、陈旧、解析失败或自相矛盾一律
 * 失败关闭（不写）。
 *
 * 自动与手动路径同口径：审计 R-06/R-07 明确指出 `checkManual=true` 绕过 boot 锁会让
 * 伪回锁/真锁状态也能写箱子，因此 [checkManual] 不再覆盖 boot 闸门，只有 gate 明确
 * [Verdict.ALLOWED] 才放行；保留该入口是为了让调用方把「手动」语义写出来并展示同一套
 * 跳过原因，而不是提供一条绕过路径。
 *
 * 引擎侧的开机镜像/自动换箱写入由 shell 的 `engine_gate_check` 把关
 * （`userspace/ksud/builtin/tricky_store/engine-gate.sh`），不在本对象范围内；管理器侧
 * 的自动更新、手动签发、WebUI 与密钥池应用全部经由本对象与写入事务内的复核。
 */
object KeyboxGate {
    internal const val GATE_PATH = "/data/adb/ksu/.boot_gate"
    internal const val BOOT_ID_PATH = "/proc/sys/kernel/random/boot_id"

    enum class Verdict {
        /** bootstate 伪装前捕获的完整解锁三元组，且 boot_id 属于本次启动。 */
        ALLOWED,

        /** gate 对本次启动明确判 locked：真锁 / 免解锁 / 伪回锁 / 三元组不完整。 */
        BLOCKED_TRUE_LOCKED,

        /** gate 宣称 unlocked，但 boot_id 不属于本次启动，或原始三元组自相矛盾（陈旧/伪造）。 */
        BLOCKED_SPOOF,

        /** 读不到 gate / 当前 boot_id / 解析失败 / 没有 root；按失败关闭处理。 */
        UNKNOWN,
    }

    enum class Skip(@param:StringRes val label: Int) {
        NONE(0),
        NO_ROOT(R.string.keybox_web_gate_no_root),
        BOOT_LOCKED(R.string.keybox_web_gate_boot),
        BOOT_SPOOF(R.string.keybox_web_gate_spoof),
        GATE_UNKNOWN(R.string.keybox_web_gate_unknown),
    }

    /** `.boot_gate` 的解析结果；原始三元组可为空（旧文件/截断），由 [evaluateGate] 判定。 */
    data class GateFile(
        val unlocked: Boolean,
        val bootId: String,
        val flashLocked: String? = null,
        val verifiedBoot: String? = null,
        val vbmetaState: String? = null,
    )

    /** 一次真实闸门裁定。`detail` 只放固定诊断词，不含任何密钥材料。 */
    data class Evaluation(
        val verdict: Verdict,
        val noRoot: Boolean = false,
        val detail: String? = null,
    ) {
        val allowed: Boolean get() = verdict == Verdict.ALLOWED

        val skip: Skip
            get() = when {
                allowed -> Skip.NONE
                noRoot -> Skip.NO_ROOT
                verdict == Verdict.BLOCKED_TRUE_LOCKED -> Skip.BOOT_LOCKED
                verdict == Verdict.BLOCKED_SPOOF -> Skip.BOOT_SPOOF
                else -> Skip.GATE_UNKNOWN
            }

        /**
         * 固定失败码（`gate:...`），供 [me.weishu.kernelsu.ui.screen.tools.KeyboxPoolRepository]
         * 的写入事务返回并在上层映射回 [Skip]。
         */
        val failureCode: String
            get() = when {
                allowed -> ""
                noRoot -> "gate:no-root"
                verdict == Verdict.BLOCKED_TRUE_LOCKED -> "gate:locked"
                verdict == Verdict.BLOCKED_SPOOF -> "gate:spoof"
                else -> "gate:unknown"
            }
    }

    /**
     * 纯解析：`key=value` 逐行，必须含 `unlocked=0|1` 与非空 `boot_id`。
     * 非空但不是 `key=value` 的行、未知的 `unlocked` 取值都按解析失败返回 null（失败关闭）。
     * 未知键容忍，便于 gate 文件以后追加字段；原始三元组缺失不在这里拒绝。
     */
    fun parseGate(text: String): GateFile? {
        var unlockedRaw: String? = null
        var bootId: String? = null
        var flash: String? = null
        var verified: String? = null
        var vbmeta: String? = null
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val eq = line.indexOf('=')
            if (eq <= 0) return null
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim()
            when (key) {
                "unlocked" -> unlockedRaw = value
                "boot_id" -> bootId = value
                "flash" -> flash = value
                "verified" -> verified = value
                "vbmeta" -> vbmeta = value
            }
        }
        val unlocked = when (unlockedRaw) {
            "1" -> true
            "0" -> false
            else -> return null
        }
        if (bootId.isNullOrEmpty()) return null
        return GateFile(unlocked, bootId, flash, verified, vbmeta)
    }

    /**
     * 纯判定（可单测）。只依赖 gate 文件内容与当前 boot_id，**不读任何 `ro.boot.*`**：
     * 那些属性在健康设备上会被 bootstate 改写成 locked/green，不能代表真实锁态。
     *
     * 失败关闭顺序：gate 缺失/解析失败 -> UNKNOWN；当前 boot_id 读不到 -> UNKNOWN；
     * boot_id 不匹配 -> BLOCKED_SPOOF（陈旧或伪造）；unlocked=0 -> BLOCKED_TRUE_LOCKED；
     * unlocked=1 但原始三元组缺失 -> UNKNOWN，三元组矛盾 -> BLOCKED_SPOOF；否则 ALLOWED。
     */
    fun evaluateGate(gate: GateFile?, currentBootId: String?): Evaluation {
        if (gate == null) {
            return Evaluation(Verdict.UNKNOWN, detail = "gate missing/malformed")
        }
        val current = currentBootId?.trim().orEmpty()
        if (current.isEmpty()) {
            return Evaluation(Verdict.UNKNOWN, detail = "current boot_id unavailable")
        }
        if (gate.bootId != current) {
            return Evaluation(Verdict.BLOCKED_SPOOF, detail = "boot_id mismatch")
        }
        if (!gate.unlocked) {
            return Evaluation(Verdict.BLOCKED_TRUE_LOCKED, detail = "gate reports locked")
        }
        val flash = gate.flashLocked
        val verified = gate.verifiedBoot
        val vbmeta = gate.vbmetaState
        if (flash == null || verified == null || vbmeta == null) {
            return Evaluation(Verdict.UNKNOWN, detail = "raw boot triple missing")
        }
        // 与 boot_gate.rs 的 capture() 同口径：flash.locked=0 + verifiedbootstate=orange|red
        // 是硬条件；`vbmeta` 允许为空（部分 ROM 不发布 ro.boot.vbmeta.device_state，
        // 2026-12-18 bugreport），显式 locked 仍然否决。
        val coherent = flash == "0" &&
            (verified == "orange" || verified == "red") &&
            (vbmeta.isEmpty() || vbmeta.equals("unlocked", ignoreCase = true))
        if (!coherent) {
            return Evaluation(Verdict.BLOCKED_SPOOF, detail = "raw boot triple incoherent")
        }
        return Evaluation(Verdict.ALLOWED)
    }

    /**
     * 读真实 gate 并裁定：从 root shell 取 `.boot_gate` 与当前 boot_id，再交给
     * [evaluateGate]。任何 IO/解析/root 异常都落到 [Verdict.UNKNOWN] 并标记 `noRoot`
     * （如适用），调用方必须把非 ALLOWED 视为不写。
     */
    suspend fun evaluate(): Evaluation = withContext(Dispatchers.IO) {
        val shell = runCatching { awaitRootShell() }.getOrNull()
            ?: return@withContext Evaluation(Verdict.UNKNOWN, noRoot = true, detail = "root shell unavailable")
        if (!shell.isRoot) {
            return@withContext Evaluation(Verdict.UNKNOWN, noRoot = true, detail = "no root")
        }
        val script = buildString {
            append("echo \"UID=\$(id -u 2>/dev/null)\"; ")
            append("echo \"BOOT_ID=\$(cat '$BOOT_ID_PATH' 2>/dev/null)\"; ")
            append("if [ -r '$GATE_PATH' ]; then echo 'GATE_BEGIN'; cat '$GATE_PATH' 2>/dev/null; echo 'GATE_END'; ")
            append("else echo 'GATE_MISSING=1'; fi")
        }
        val result = runCatching {
            shell.newJob().add(script).to(ArrayList<String>(), ArrayList<String>()).exec()
        }.getOrNull() ?: return@withContext Evaluation(Verdict.UNKNOWN, detail = "gate probe failed")

        var uid: String? = null
        var bootId: String? = null
        var gateMissing = false
        var inGate = false
        var sawGateEnd = false
        val gateLines = ArrayList<String>()
        for (raw in result.out) {
            val line = raw.trimEnd('\r')
            if (inGate) {
                if (line.trim() == "GATE_END") {
                    inGate = false
                    sawGateEnd = true
                } else {
                    gateLines += line
                }
                continue
            }
            when {
                line.startsWith("UID=") -> uid = line.removePrefix("UID=").trim()
                line.startsWith("BOOT_ID=") -> bootId = line.removePrefix("BOOT_ID=").trim()
                line.trim() == "GATE_BEGIN" -> inGate = true
                line.trim() == "GATE_MISSING=1" -> gateMissing = true
            }
        }
        if (uid != "0") {
            return@withContext Evaluation(
                Verdict.UNKNOWN,
                noRoot = true,
                detail = "root shell uid=${uid?.takeIf { it.isNotEmpty() } ?: "unknown"}",
            )
        }
        if (gateMissing || !sawGateEnd) {
            return@withContext Evaluation(
                Verdict.UNKNOWN,
                detail = if (gateMissing) "gate file missing" else "gate output truncated",
            )
        }
        evaluateGate(parseGate(gateLines.joinToString("\n")), bootId)
    }

    /**
     * 自动写路径：仅当真实 boot gate 明确 [Verdict.ALLOWED] 时返回 [Skip.NONE]。
     */
    suspend fun check(): Skip = evaluate().skip

    /**
     * 显式手动写路径。与 [check] 同一口径：**不再绕过 boot 锁**。
     * 审计 R-06/R-07 指出旧的 `checkManual=true` 会让伪回锁/真锁设备也能写箱子；
     * 现在只有真实 gate 明确放行才允许，跳过原因由 [Skip] 交给 UI 展示。
     */
    suspend fun checkManual(): Skip = evaluate().skip

    /** 把写入事务返回的 `gate:...` 固定失败码映射回 [Skip]；非 gate 失败返回 null。 */
    internal fun skipForFailureCode(code: String?): Skip? = when (code) {
        "gate:no-root" -> Skip.NO_ROOT
        "gate:locked" -> Skip.BOOT_LOCKED
        "gate:spoof" -> Skip.BOOT_SPOOF
        "gate:unknown", "gate:error" -> Skip.GATE_UNKNOWN
        else -> null
    }
}
