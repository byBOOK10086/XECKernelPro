package me.weishu.kernelsu.privilege

import android.content.BroadcastReceiver
import android.content.Context
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * M-2：内核的受限 exec 白名单与 per-app uname 表只存 RAM，重启即清空。
 * 管理器侧持久层（[ExecPolicyStore] / [UtsSpoofStore]）在 USER_UNLOCKED /
 * MY_PACKAGE_REPLACED 时重放回内核，不再依赖用户先打开管理器前台。
 *
 * 广播接收者主线程只负责调度：用 goAsync() 续命，在后台单线程里推送，
 * 完成后 finish()，避免 ioctl 阻塞导致 ANR。重复调度会被合并（例如
 * XecBootReceiver 与其父类 BootCompletedReceiver 都会为 USER_UNLOCKED 调用）。
 */
object BootReplay {
    private const val TAG = "XecBootReplay"

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "xec-boot-replay").apply { isDaemon = true }
    }
    private val scheduled = AtomicBoolean(false)

    /** 同步重放；@return 两个 store 是否都被内核接受。 */
    @JvmStatic
    fun replayNow(context: Context): Boolean {
        val app = context.applicationContext ?: context
        val execOk = runCatching { ExecPolicyStore.pushAll(app) }.getOrDefault(false)
        val utsOk = runCatching { UtsSpoofStore.pushAll(app) }.getOrDefault(false)
        if (!execOk || !utsOk) {
            Log.w(TAG, "boot replay incomplete: exec=$execOk uts=$utsOk")
        }
        return execOk && utsOk
    }

    /**
     * 从 BroadcastReceiver.onReceive 调度重放。必须在主线程调用（goAsync
     * 的要求）；接收者即使马上返回，系统也会等到 pending result finish()。
     */
    @JvmStatic
    fun replayFromReceiver(receiver: BroadcastReceiver, context: Context) {
        if (!scheduled.compareAndSet(false, true)) {
            // 已有一次重放在排队/执行：合并，不重复推送。
            return
        }
        val pending = runCatching { receiver.goAsync() }.getOrNull()
        val app = context.applicationContext ?: context
        val submitted = runCatching {
            executor.execute {
                try {
                    replayNow(app)
                } finally {
                    scheduled.set(false)
                    runCatching { pending?.finish() }
                }
            }
        }.isSuccess
        if (!submitted) {
            scheduled.set(false)
            runCatching { pending?.finish() }
            Log.w(TAG, "could not schedule boot replay")
        }
    }
}
