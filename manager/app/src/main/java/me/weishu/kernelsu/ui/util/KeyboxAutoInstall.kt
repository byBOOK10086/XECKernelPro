package me.weishu.kernelsu.ui.util

import android.content.Context
import com.topjohnwu.superuser.ShellUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File

/**
 * 刷入 KMI / 内核补丁成功后的 keybox 自动安装，以及面板里的自助签发/导入。
 *
 * 顺序严格按用户要求：**先过三道墙，再过则写入**。
 *
 * 1. 免解锁 / 伪回锁：系统内部无法区分（我们的伪装会同时改属性、bootconfig、cmdline），
 *    只要对外口径是「已锁」就跳过；
 * 2. 已有别的 TEE 伪装：按 pid 解析真实可执行路径，非本引擎目录的 keymint 视为外来；
 * 3. 没 root（预览包、未授权）直接返回 NO_ROOT，不让调用方无限等。
 *
 * 写两个位置：`keybox.xml`（真源）与 `keybox-omk.xml`（EC-only，给引擎镜像用）。
 * 不直接写 /data/misc/keystore/omk：那是引擎私有目录，交给模块脚本镜像。
 */
object KeyboxAutoInstall {

    private const val RUNTIME_DIR = "/data/adb/tricky_store"
    private const val LIVE = "$RUNTIME_DIR/keybox.xml"
    private const val OMK_COPY = "$RUNTIME_DIR/keybox-omk.xml"

    enum class Skip { NONE, NO_ROOT, BOOT_LOCKED, FOREIGN_TEE }

    data class Result(val installed: Boolean, val skip: Skip, val detail: String)

    /** 本地签发（自签）并写入。 */
    suspend fun run(context: Context, days: Int = 1825): Result =
        guarded {
            val xml = KeyboxIssuer.issueSelfSigned(days = days)
            writeBoth(context, xml, "self-signed")
        }

    /**
     * 导入用户自己的 keybox（别人签发的真箱子）。
     *
     * 只接受 **EC-only**：OMK 1.3.0 的 RSA 解析路径是坏的，带 RSA 的箱子写进去会被
     * 引擎判无效并退回 AOSP 模板，等于白装。所以这里明确拒绝 `algorithm="rsa"`。
     */
    suspend fun importKeybox(context: Context, xml: String): Result =
        guarded {
            if (!xml.contains("AndroidAttestation") || !xml.contains("algorithm=\"ecdsa\"")) {
                return@guarded Result(false, Skip.NONE, "不是有效的 keybox XML")
            }
            if (xml.contains("algorithm=\"rsa\"")) {
                return@guarded Result(
                    false,
                    Skip.NONE,
                    "含 RSA 块：当前引擎解析不了，会退回 AOSP 模板；请用 EC-only 箱子",
                )
            }
            writeBoth(context, xml, "imported")
        }

    private suspend fun guarded(block: suspend () -> Result): Result = withContext(Dispatchers.IO) {
        runCatching { withTimeout(15_000L) { gateThen(block) } }
            .getOrElse { Result(false, Skip.NONE, "error: ${it.message ?: it.javaClass.simpleName}") }
    }

    private suspend fun gateThen(block: suspend () -> Result): Result {
        val skip = checkGates()
        if (skip != Skip.NONE) return Result(false, skip, "gate=$skip")
        return block()
    }

    private suspend fun writeBoth(context: Context, xml: String, tag: String): Result =
        withContext(Dispatchers.IO) {
            val cache = File(context.cacheDir, "kb-$tag.xml")
            val ok = runCatching {
                cache.writeText(xml)
                ShellUtils.fastCmd(
                    getRootShell(),
                    "mkdir -p $RUNTIME_DIR && cat '${cache.absolutePath}' > $LIVE && " +
                        "cat '${cache.absolutePath}' > $OMK_COPY && chmod 644 $LIVE $OMK_COPY && echo KB_OK",
                ).contains("KB_OK")
            }.getOrDefault(false)
            cache.delete()
            Result(ok, Skip.NONE, if (ok) "$tag keybox written" else "write failed")
        }

    /** 读系统属性（不经过 root shell，拿到的是当前进程视角的对外口径）。 */
    private fun sysProp(key: String): String = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        cls.getMethod("get", String::class.java).invoke(null, key) as String
    }.getOrDefault("").trim()

    /** 三道墙：与 `engine-gate.sh` 同一口径。 */
    private suspend fun checkGates(): Skip = withContext(Dispatchers.IO) {
        // 没 root 就别往下走：预览包/未授权时这里明确返回，避免调用方在 shell 上干等。
        val probe = runCatching { ShellUtils.fastCmd(getRootShell(), "id") }.getOrDefault("")
        if (!probe.contains("uid=0")) return@withContext Skip.NO_ROOT

        // 必须读**对外口径**（宿主进程视角），不能走 root shell：root 域看到的是
        // 未伪装的真值，会把"伪回锁"误判成"真解锁"从而放行。免解锁与伪回锁都靠这一条拦。
        val locked = sysProp("ro.boot.flash.locked")
        val vbState = sysProp("ro.boot.verifiedbootstate")
        if (locked == "1" && vbState == "green") return@withContext Skip.BOOT_LOCKED

        // 按 pid 解析真实可执行路径：ps 的 NAME 列只有进程名，拿不到路径就分不清是谁的 keymint。
        val pids = runCatching { ShellUtils.fastCmd(getRootShell(), "pidof keymint || true") }
            .getOrDefault("").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val foreign = pids.any { pid ->
            val exe = runCatching {
                ShellUtils.fastCmd(getRootShell(), "readlink /proc/$pid/exe")
            }.getOrDefault("").trim()
            exe.isNotEmpty() && !exe.contains("/tricky_store/engine/")
        }
        if (foreign) return@withContext Skip.FOREIGN_TEE
        Skip.NONE
    }
}
