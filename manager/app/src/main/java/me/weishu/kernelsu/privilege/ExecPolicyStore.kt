package me.weishu.kernelsu.privilege

import android.content.Context
import androidx.core.content.edit
import me.weishu.kernelsu.Natives

/**
 * 受限授权（exec 白名单）的管理器侧存储与内核同步。
 *
 * 语义（与 kernel/policy/exec_policy.c 对齐）：
 *  - 受限 uid 只能通过 `su -c <command>` 拿 root，且命令首 token 必须在
 *    白名单里：含 `/` 的规则必须与绝对路径逐字节一致；不含 `/` 的规则按
 *    basename（PATH 风格，su.rs 的固定最小 PATH）匹配。优先使用绝对路径。
 *    GRANT_ROOT 与交互式 su 一律拒绝（fail closed）。
 *  - 白名单策略只存内核 RAM——重启即清零。这里用 SharedPreferences 做持久
 *    层，保存时即时推送（内核接受后才落盘）；开机后由 [BootReplay] 在
 *    USER_UNLOCKED / MY_PACKAGE_REPLACED 重放，MainActivity 启动时也会兜底
 *    重放（内核表为空时推送幂等）。
 */
object ExecPolicyStore {

    private const val PREFS = "exec_policies"
    private const val MAX_ENTRIES = 8
    private const val MAX_PATH = 96

    fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * paths 为空 = 解除限制。
     *
     * 先推内核，只有内核接受才写 SharedPreferences；失败时保留旧持久层并
     * 返回 false（调用方据此提示"内核较旧"并保持旧 UI 状态）。
     */
    fun set(context: Context, uid: Int, paths: List<String>): Boolean {
        val cleaned = paths.map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(MAX_ENTRIES)
        if (!push(uid, cleaned)) return false
        prefs(context).edit {
            if (cleaned.isEmpty()) {
                remove(uid.toString())
            } else {
                putString(uid.toString(), cleaned.joinToString("\n"))
            }
        }
        return true
    }

    fun get(context: Context, uid: Int): List<String> =
        prefs(context).getString(uid.toString(), null)
            ?.split('\n')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()

    fun push(uid: Int, paths: List<String>): Boolean =
        runCatching {
            Natives.setExecPolicy(uid, paths.isNotEmpty(), paths.toTypedArray())
        }.getOrDefault(false)

    /**
     * 开机重放：把持久层的全部策略推回内核（幂等，内核表重启后为空）。
     * @return 所有条目都被内核接受（没有条目时也算成功）。
     */
    fun pushAll(context: Context): Boolean {
        val all = prefs(context).all ?: return false
        var allAccepted = true
        for ((key, value) in all) {
            val uid = key.toIntOrNull() ?: continue
            val paths = (value as? String)
                ?.split('\n')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            if (!push(uid, paths)) allAccepted = false
        }
        return allAccepted
    }
}
