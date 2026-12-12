package me.weishu.kernelsu.ui.util

import androidx.annotation.StringRes
import com.topjohnwu.superuser.ShellUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.R

/**
 * 写 keybox 前的三道闸，和内核侧 `engine-gate.sh` 同一口径。
 *
 * 用户定的规则：命中任一条就**不写箱子、不启动引擎**——
 *   1. 没有 root（预览包 / 未授权）——直接跳过，不让调用方在 shell 上干等；
 *   2. bootloader 对外报「已锁 + green」（免解锁 / 伪回锁）——写箱子只会暴露手法；
 *   3. 已有别的 TEE 伪装（按 pid 解析真实可执行路径，非本引擎目录的 keymint）。
 *
 * 读属性必须走**宿主进程视角**（[android.os.SystemProperties]），不能走 root shell：
 * root 域拿到的是未伪装的真值，会把「伪回锁」误判成「真解锁」而放行。
 */
object KeyboxGate {

    enum class Skip(@param:StringRes val label: Int) {
        NONE(0),
        NO_ROOT(R.string.keybox_web_gate_no_root),
        BOOT_LOCKED(R.string.keybox_web_gate_boot),
        FOREIGN_TEE(R.string.keybox_web_gate_foreign),
    }

    suspend fun check(): Skip = checkInternal(ignoreBootLocked = false)

    /**
     * 手动签发的口径：用户已经明确点了「签发」——只拦「没有 root」和「别的 TEE 正在跑」，
     * bootloader 属性报 locked/green 不再拦（我们的 bootstate 伪装本来就会把它改成 locked/green，
     * 自动路径继续按原规则拦）。
     */
    suspend fun checkManual(): Skip = checkInternal(ignoreBootLocked = true)

    private suspend fun checkInternal(ignoreBootLocked: Boolean): Skip = withContext(Dispatchers.IO) {
        val shell = awaitRootShell()
        val probe = runCatching { ShellUtils.fastCmd(shell, "id") }.getOrDefault("")
        if (!probe.contains("uid=0")) return@withContext Skip.NO_ROOT

        val locked = sysProp("ro.boot.flash.locked")
        val vbState = sysProp("ro.boot.verifiedbootstate")
        if (!ignoreBootLocked && locked == "1" && vbState == "green") {
            return@withContext Skip.BOOT_LOCKED
        }

        val pids = runCatching { ShellUtils.fastCmd(shell, "pidof keymint || true") }
            .getOrDefault("").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val foreign = pids.any { pid ->
            val exe = runCatching {
                ShellUtils.fastCmd(shell, "readlink /proc/$pid/exe")
            }.getOrDefault("").trim()
            exe.isNotEmpty() && !exe.contains("/tricky_store/engine/")
        }
        if (foreign) return@withContext Skip.FOREIGN_TEE
        Skip.NONE
    }

    /** 读系统属性（不经过 root shell，拿到的是当前进程视角的对外口径）。 */
    private fun sysProp(key: String): String = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        cls.getMethod("get", String::class.java).invoke(null, key) as String
    }.getOrDefault("").trim()
}
