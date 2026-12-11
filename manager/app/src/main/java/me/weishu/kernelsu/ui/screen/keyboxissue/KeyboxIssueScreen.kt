package me.weishu.kernelsu.ui.screen.keyboxissue

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.util.KeyboxAutoInstall
import me.weishu.kernelsu.ui.util.getRootShell
import com.topjohnwu.superuser.ShellUtils

/**
 * Keybox 签发页（自助）。
 *
 * 两种用法：
 *   1. **本地签发（自签）**：设备自己生成 EC 密钥与本地 CA 链，离线可用；
 *      面板必须明确写出「根到本地 CA，不含 Google 强完整性」。
 *   2. **导入已有箱子**：用户拿到的、别人签发的真箱子（含 Google 链）——用文件选择器读入。
 *
 * 所有写入都先过与引擎同一套「三道墙」（免解锁 / 伪回锁 / 已有别的 TEE 伪装）。
 */
@Composable
fun KeyboxIssueScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    // 导入：选一个 keybox.xml，读文本后交给 KeyboxAutoInstall（过闸 + EC-only 校验 + 写入）。
    val pickKeybox = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null && !busy) {
            busy = true
            status = null
            scope.launch {
                try {
                    val text: String? = withContext(kotlinx.coroutines.Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use {
                            it.readBytes().toString(Charsets.UTF_8)
                        }
                    }
                    if (text == null) {
                        status = "读取失败：无法打开所选文件"
                    } else {
                        val r = KeyboxAutoInstall.importKeybox(context, text)
                        status = when {
                            r.installed -> "已导入并写入（来源=你选择的箱子）"
                            r.skip == KeyboxAutoInstall.Skip.NO_ROOT ->
                                "需要 root：当前实例不是管理器或未授权"
                            r.skip != KeyboxAutoInstall.Skip.NONE ->
                                "已跳过：${r.skip}（未写入任何文件）"
                            else -> "未导入：${r.detail}"
                        }
                    }
                } catch (t: Throwable) {
                    status = "失败：${t.message ?: t.javaClass.simpleName}"
                } finally {
                    busy = false
                }
            }
        }
    }
    var engineState by remember { mutableStateOf("—") }

    // 读一次当前状态：箱子文件 + 引擎最近一次 fallback 结论
    remember(Unit) {
        runCatching {
            val shell = getRootShell()
            val out = ShellUtils.fastCmd(
                shell,
                "ls -l /data/adb/tricky_store/keybox-omk.xml 2>/dev/null; " +
                    "grep -o 'fallback=[a-z]*' /data/misc/keystore/omk/logs/keymint.log 2>/dev/null | tail -1",
            )
            engineState = out.trim().ifEmpty { "—" }
        }
        true
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_keybox_issue)) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                    }
                },
            )
        },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("引擎状态：$engineState", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(
                "当前给引擎的箱子在 /data/adb/tricky_store/keybox-omk.xml（EC-only）。",
                fontSize = 12.sp,
                color = Color(0xFF8A9690),
            )

            // 警告：必须直说
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFFFF3E0), RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("本地签发 = 自签", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFFA04800))
                Text(
                    "链根是本地 CA，不是 Google Key Attestation CA。它能过本地/脚本类检查，" +
                        "但过不了 Play Integrity 的 STRONG。要强完整性只能用别人签发的真箱子导入。",
                    fontSize = 12.sp,
                    color = Color(0xFF7A5A2A),
                )
            }

            Button(
                onClick = {
                    if (busy) return@Button
                    busy = true
                    status = null
                    scope.launch {
                        try {
                            val r = KeyboxAutoInstall.run(context)
                            status = when {
                                r.installed -> "已签发并写入（自签，不含 Google 强完整性）"
                                r.skip == KeyboxAutoInstall.Skip.NO_ROOT ->
                                    "需要 root：当前实例不是管理器或未授权，无法写入"
                                r.skip != KeyboxAutoInstall.Skip.NONE ->
                                    "已跳过：${r.skip}（未写入任何文件）"
                                else -> "失败：${r.detail}"
                            }
                        } catch (t: Throwable) {
                            status = "失败：${t.message ?: t.javaClass.simpleName}"
                        } finally {
                            busy = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.padding(end = 10.dp), strokeWidth = 2.dp)
                }
                Text(if (busy) "正在签发…" else "本地签发（自签）")
            }

            OutlinedButton(
                onClick = { if (!busy) pickKeybox.launch(arrayOf("text/xml", "application/xml", "*/*")) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
            ) { Text("导入已有 keybox（EC-only）") }

            status?.let {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFFEAF1EB), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                ) {
                    Text(it, fontSize = 12.sp)
                }
            }

            Text(
                "闸门（命中任一则不写、不启动引擎）：\n" +
                    "· bootloader 报「已锁」（免解锁 / 伪回锁）\n" +
                    "· 已有其他 TEE 伪装模块或非本引擎的 keymint 在跑",
                fontSize = 12.sp,
                color = Color(0xFF8A9690),
            )
        }
    }
}
