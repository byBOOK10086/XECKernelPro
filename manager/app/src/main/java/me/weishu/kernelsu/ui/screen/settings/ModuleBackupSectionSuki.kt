package me.weishu.kernelsu.ui.screen.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.weishu.kernelsu.ui.component.dialog.ConfirmResult
import me.weishu.kernelsu.ui.design.sukisu.SukiCard
import me.weishu.kernelsu.ui.design.sukisu.SukiRow
import me.weishu.kernelsu.ui.design.sukisu.SukiSpace
import me.weishu.kernelsu.ui.design.sukisu.SukiWarning
import me.weishu.kernelsu.ui.design.sukisu.rememberSukiConfirmDialog
import me.weishu.kernelsu.ui.util.awaitRootShell

/** What the picked archive is. File-private like the first layer's own copy. */
private enum class SukiBackupKind { Modules, Allowlist }

/**
 * Module / allowlist backup and restore, second UI layer.
 *
 * Same four actions, same launchers, same toasts and same confirm flows as
 * [ModuleBackupSection]; only the widgets change (SukiCard + SukiRow, Suki confirm dialog).
 *
 * Two semantics the user must not miss, so the dialogs repeat them:
 *  - Module restore unpacks into `modules_update`, and ksud only renames it into `modules`
 *    on the next boot. "No reboot = not restored" is literally true, and a restore is
 *    additive: existing modules missing from the backup are not removed.
 *  - The kernel reads `/data/adb/ksu/.allowlist` only at boot and has no reload, and any
 *    grant change before the reboot makes the kernel write its in-memory table back over
 *    the restored file. So it has to be "write, then reboot".
 *
 * [kind] is rememberSaveable: picking a file leaves for the system picker and the Activity
 * may be recreated. A plain remember would fall back to Modules in the callback and unpack
 * the allowlist tar as a module archive (or the other way round).
 */
@Composable
fun ModuleBackupSectionSuki(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val confirm = rememberSukiConfirmDialog()
    var kind by rememberSaveable { mutableStateOf(SukiBackupKind.Modules) }
    var busy by remember { mutableStateOf(false) }

    // Not wrapped in KsuIsValid: backup / restore only needs a root shell, which still works
    // when the kernel does not recognize this app as the manager, and the old guarded form
    // made the whole section silently disappear. Root is probed here; without it the four
    // rows are disabled and the reason is shown.
    var rootGranted by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) {
        while (rootGranted != true) {
            rootGranted = runCatching { awaitRootShell(timeoutMs = 4_000L).isRoot }.getOrDefault(false)
            if (rootGranted != true) delay(5_000L)
        }
    }
    val rootReady = rootGranted != false

    fun say(text: String) {
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }

    /**
     * Every long-running action enters here: **busy is always reset in finally**, any
     * exception becomes one readable line, and cancellation is rethrown as is (otherwise a
     * cancelled coroutine would be swallowed as "operation failed" and leave the page
     * spinning forever).
     */
    fun launchBusy(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                say("操作失败：${t.message ?: t.javaClass.simpleName}")
            } finally {
                busy = false
            }
        }
    }
    val createLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-tar"),
    ) { uri ->
        if (uri != null) {
            val which = kind
            launchBusy {
                val message = if (which == SukiBackupKind.Modules) {
                    ModuleBackupOps.backupModules(context, uri).fold(
                        onSuccess = { "已备份 ${it.modules.size} 个模块（${it.bytes / 1024} KB）：${it.modules.joinToString("、")}" },
                        onFailure = { "备份失败：${it.message}" },
                    )
                } else {
                    ModuleBackupOps.backupAllowlist(context, uri).fold(
                        onSuccess = { "已备份授权表（${it / 1024} KB）" },
                        onFailure = { "备份失败：${it.message}" },
                    )
                }
                say(message)
            }
        }
    }

    val openLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val which = kind
            launchBusy {
                if (which == SukiBackupKind.Modules) {
                    val result = ModuleBackupOps.restoreModules(context, uri)
                    result.onSuccess { done ->
                        val count = done.installed.size
                        val skippedNote = if (done.skipped.isEmpty()) {
                            ""
                        } else {
                            "\n\n⚠️ 有 ${done.skipped.size} 个没恢复：" +
                                done.skipped.joinToString("\n") { "· ${it.id} —— ${it.reason}" }
                        }
                        val answer = confirm.awaitConfirm(
                            title = "已放入 $count 个模块",
                            content = "它们被解到 `modules_update`，**重启后**才由 ksud 合并生效；" +
                                "不重启就等于没恢复。\n\n" +
                                "恢复的模块：${done.installed.joinToString("、")}\n\n" +
                                "注意：恢复是**叠加**的 —— 备份里没有的现有模块不会被删除，" +
                                "同名模块会被这份备份覆盖；备份里带 `disable` 标记的模块恢复后仍是禁用。" +
                                "带 `initrc/`、`preinit/` 的模块要等到**再下一次**开机才装进 modules.rc。" +
                                skippedNote + "\n\n" +
                                "现在重启，还是稍后自己重启？（模块已经排队，**下次开机一定生效**；" +
                                "「稍后」只是把重启推后，不是撤销）",
                            markdown = true,
                            confirm = "立即重启",
                            dismiss = "稍后",
                        )
                        if (answer == ConfirmResult.Confirmed) {
                            ModuleBackupOps.reboot()
                        }
                    }.onFailure { say("恢复失败：${it.message}") }
                } else {
                    val result = ModuleBackupOps.restoreAllowlist(context, uri)
                    result.onSuccess {
                        val answer = confirm.awaitConfirm(
                            title = "授权表已写入",
                            content = "内核**只在开机时**读 `/data/adb/ksu/.allowlist`，" +
                                "运行期没有重新加载的通道 —— 所以**重启后才会生效**。\n\n" +
                                "⚠️ 重启之前**不要再动任何授权**：那样内核会把当前内存里的旧表" +
                                "整表写回，刚恢复的内容会被覆盖。\n\n" +
                                "如果这份备份里不含本管理器自己，重启后管理器会失去 root，" +
                                "那种情况只能重刷内核恢复。原表已留了一份 `.allowlist.bak-*`。",
                            markdown = true,
                            confirm = "立即重启",
                            dismiss = "稍后",
                        )
                        if (answer == ConfirmResult.Confirmed) {
                            ModuleBackupOps.reboot()
                        }
                    }.onFailure { say("恢复失败：${it.message}") }
                }
            }
        }
    }

    // No extra top padding: the page already spaces its items by SukiSpace.cardGap.
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SukiSpace.cardGap),
    ) {
        SukiCard {
            SukiRow(
                title = "备份模块",
                leading = Icons.Rounded.Archive,
                divider = false,
                enabled = !busy && rootReady,
                onClick = {
                    kind = SukiBackupKind.Modules
                    createLauncher.launch("xec-modules.tar")
                },
            )
            SukiRow(
                title = "恢复模块",
                leading = Icons.Rounded.Unarchive,
                enabled = !busy && rootReady,
                onClick = {
                    kind = SukiBackupKind.Modules
                    openLauncher.launch(arrayOf("application/x-tar", "application/octet-stream", "*/*"))
                },
            )
            SukiRow(
                title = "备份超级用户授权",
                leading = Icons.Rounded.Security,
                enabled = !busy && rootReady,
                onClick = {
                    kind = SukiBackupKind.Allowlist
                    createLauncher.launch("xec-allowlist.tar")
                },
            )
            SukiRow(
                title = "恢复超级用户授权",
                leading = Icons.Rounded.Security,
                enabled = !busy && rootReady,
                onClick = {
                    kind = SukiBackupKind.Allowlist
                    openLauncher.launch(arrayOf("application/x-tar", "application/octet-stream", "*/*"))
                },
            )
        }
        if (rootGranted == false) {
            // Outside the card on purpose: a card holds rows only, and the reason why the
            // four rows are greyed out reads better as its own block below them.
            SukiWarning(
                text = "当前拿不到 root shell，四项操作都不可用：请先在「授权」里确认本管理器有 " +
                    "root，或换上与安装包同一版本的内核（管理器没被内核认成 manager 时，页面上" +
                    "的模块更新检查等设置也会一并消失）。",
            )
        }
    }
}
