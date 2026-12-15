package me.weishu.kernelsu.ui.util

import me.weishu.kernelsu.ui.screen.settings.TeeDiagnostics

/** Probe evidence, not a guarantee that a KeyMint request has succeeded. */
internal object TeeEngineHealth {
    enum class Status { Ready, Broken, Unknown }

    const val injectionProbe =
        "sh /data/adb/ksu/builtin/tricky_store/injection-status.sh 2>/dev/null; " +
            "S=\$?; case \$S in 0) I=1;; 1) I=0;; *) I=unknown;; esac; "

    fun parseInjection(value: String?): Boolean? = when (value) {
        "1" -> true
        "0" -> false
        else -> null
    }

    fun assess(treePresent: Boolean?, keymintPid: Int?, injected: Boolean?): Status = when {
        treePresent == false || keymintPid == 0 || injected == false -> Status.Broken
        treePresent == true && keymintPid != null && keymintPid > 0 && injected == true -> Status.Ready
        else -> Status.Unknown
    }

    /**
     * 产品级“TEE 是否真的可用”结论：只看到 keystore2 maps 里有 `.so` 不够。
     *
     * 必须同时满足：引擎开关开着、内置树存在、keymint 进程存活、keystore2 已注入、
     * keybox 通过校验且未过期、检测器路由为 `on`（否则检测工具看到的是真实 TEE，
     * 与伪装成 locked 的 bootstate/cmdline 自相矛盾）。任一不满足都返回 false 与
     * 具体原因，供首页/分数/诊断 UI 展示，不再误报 15/15。
     */
    data class Assessment(val ok: Boolean, val reasons: List<String>)

    fun assessFull(
        engineEnabled: Boolean,
        engineDir: String?,
        keymintPid: Int,
        injected: Boolean?,
        keyboxOk: Boolean?,
        keyboxDaysLeft: Long?,
        detectorRoute: String?,
    ): Assessment {
        val reasons = ArrayList<String>()
        if (!engineEnabled) reasons += "引擎开关已关闭"
        if (engineDir == null) reasons += "内置引擎树未释放"
        if (keymintPid <= 0) reasons += "keymint 进程未运行"
        when (injected) {
            true -> {}
            false -> reasons += "keystore2 未注入引擎"
            null -> reasons += "keystore2 注入状态未知"
        }
        when {
            keyboxOk == null -> reasons += "keybox 校验不可用"
            !keyboxOk -> reasons += "keybox 校验未通过"
            keyboxDaysLeft != null && keyboxDaysLeft < 1 -> reasons += "keybox 已过期"
        }
        val route = detectorRoute?.trim().orEmpty()
        if (!route.startsWith("on")) {
            reasons += if (route.isEmpty()) "检测器路由未写入" else "检测器路由关闭（${route.take(48)}）"
        }
        return Assessment(reasons.isEmpty(), reasons)
    }

    fun assess(snapshot: TeeDiagnostics.Snapshot): Assessment = assessFull(
        engineEnabled = snapshot.engineEnabled,
        engineDir = snapshot.engineDir,
        keymintPid = snapshot.enginePid,
        injected = snapshot.engineInjected,
        keyboxOk = snapshot.keybox?.ok,
        keyboxDaysLeft = snapshot.keyboxDaysLeft,
        detectorRoute = snapshot.detectorRoute,
    )
}
