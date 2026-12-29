package me.weishu.kernelsu.ui.screen.tools

import android.content.Intent
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.R
import me.weishu.kernelsu.privilege.StealthEntrance
import me.weishu.kernelsu.ui.component.dialog.rememberConfirmDialog
import me.weishu.kernelsu.ui.design.panel.Xc8Chevron
import me.weishu.kernelsu.ui.design.panel.Xc8Panel
import me.weishu.kernelsu.ui.design.panel.Xc8Row
import me.weishu.kernelsu.ui.design.panel.Xc8SectionLabel
import me.weishu.kernelsu.ui.design.panel.Xc8Switch
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.navigation3.Route
import me.weishu.kernelsu.ui.screen.settings.PifSection
import me.weishu.kernelsu.ui.viewmodel.HomeViewModel
import me.weishu.kernelsu.ui.webui.OmyWebUIActivity
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
fun ToolsScreen() {
    val navigator = LocalNavigator.current
    val scrollBehavior = MiuixScrollBehavior()
    val context = LocalContext.current

    // XEC SCORE 从首页搬到这里（2026-11-09）：数据仍然只有一个来源 —— HomeViewModel
    // 与 `ui/screen/home/XecScore.kt`，工具箱不另造评分逻辑。
    // 进页面刷一次：工具箱可能先于首页被打开（从设置直达、或进程恢复直接落在这一页），
    // 那样 ViewModel 还是初始态，不刷就会显示"未安装 / 0 分"。
    val homeViewModel = viewModel<HomeViewModel>()
    val homeState by homeViewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { homeViewModel.refresh() }

    var showVendorKeys by rememberSaveable { mutableStateOf(false) }
    var showKeyboxPool by rememberSaveable { mutableStateOf(false) }
    var stealthOn by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var stealthBusy by remember { mutableStateOf(false) }
    val showStealthConfirm = rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        stealthOn = StealthEntrance.isIconHidden(context)
    }
    fun changeStealth(enable: Boolean) {
        if (stealthBusy) return
        stealthBusy = true
        scope.launch {
            try {
                val ok = withContext(Dispatchers.IO) {
                    runCatching { if (enable) StealthEntrance.enable(context) else StealthEntrance.disable(context) }.getOrDefault(false)
                }
                stealthOn = StealthEntrance.isIconHidden(context)
                if (!ok) Toast.makeText(context, R.string.stealth_change_failed, Toast.LENGTH_LONG).show()
            } finally { stealthBusy = false }
        }
    }
    val stealthConfirm = rememberConfirmDialog(onConfirm = { changeStealth(true) })
    if (showStealthConfirm.value) {
        stealthConfirm.showConfirm(
            title = stringResource(id = R.string.stealth_title),
            content = stringResource(
                id = R.string.stealth_confirm_body,
                StealthEntrance.adbFallback(context),
            ),
        )
        showStealthConfirm.value = false
    }
    // 行点击与开关共用同一入口：开 -> 先弹确认；关 -> 直接执行。
    val onToggleStealth: (Boolean) -> Unit = { want ->
        if (want) {
            showStealthConfirm.value = true
        } else if (!stealthBusy) {
            changeStealth(false)
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                color = Color.Transparent,
                title = stringResource(R.string.tools_title),
                navigationIcon = {
                    IconButton(onClick = { navigator.pop() }) {
                        val layoutDirection = LocalLayoutDirection.current
                        Icon(
                            modifier = Modifier.graphicsLayer {
                                if (layoutDirection == LayoutDirection.Rtl) scaleX = -1f
                            },
                            imageVector = MiuixIcons.Back,
                            contentDescription = stringResource(R.string.tools_back),
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        popupHost = { },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal),
    ) { innerPadding ->
        // 目录只有固定的几组。滚出屏幕时保留文件选择器、未完成的操作和评分状态。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .scrollEndHaptic()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .verticalScroll(rememberScrollState(), overscrollEffect = null)
                .padding(horizontal = 22.dp)
                .padding(
                    PaddingValues(
                        top = innerPadding.calculateTopPadding() + 4.dp,
                        start = innerPadding.calculateStartPadding(LocalLayoutDirection.current),
                        end = innerPadding.calculateEndPadding(LocalLayoutDirection.current),
                        bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp,
                    ),
                ),
        ) {
            ToolHeading(R.string.tools_section_diagnostics)
            XecScoreCard(state = homeState, onClick = { navigator.push(Route.Detect) })
            Xc8Panel(modifier = Modifier.padding(top = 8.dp)) {
                Xc8Row(
                    title = stringResource(R.string.vendor_keys_title),
                    subtitle = stringResource(R.string.vendor_keys_summary),
                    leading = Icons.Rounded.Security,
                    onClick = { showVendorKeys = true },
                    trailing = { Xc8Chevron() },
                )
            }

            ToolHeading(R.string.tools_section_engine)
            Xc8Panel {
                Xc8Row(
                    title = stringResource(R.string.keybox_pool_title),
                    subtitle = stringResource(R.string.keybox_pool_summary),
                    leading = Icons.Rounded.Key,
                    onClick = { showKeyboxPool = true },
                    trailing = { Xc8Chevron() },
                )
                Xc8Row(
                    title = stringResource(R.string.omy_webui_title),
                    subtitle = stringResource(R.string.omy_webui_summary),
                    leading = Icons.Rounded.Tune,
                    onClick = { context.startActivity(Intent(context, OmyWebUIActivity::class.java)) },
                    trailing = { Xc8Chevron() },
                )
            }

            ToolHeading(R.string.tools_section_system)
            Xc8Panel {
                Xc8Row(
                    title = stringResource(R.string.hma_oss_title),
                    subtitle = stringResource(R.string.hma_oss_summary),
                    leading = Icons.Rounded.Apps,
                    onClick = { navigator.push(Route.HmaOss) },
                    trailing = { Xc8Chevron() },
                )
                Xc8Row(
                    title = stringResource(R.string.stealth_title),
                    subtitle = stringResource(R.string.stealth_summary),
                    leading = Icons.Rounded.VisibilityOff,
                    onClick = { onToggleStealth(!stealthOn) },
                    trailing = {
                        Xc8Switch(checked = stealthOn, onCheckedChange = onToggleStealth)
                    },
                )
            }

            ToolHeading(R.string.tools_section_fingerprint)
            PifSection()
        }
    }

    if (showVendorKeys) VendorKeyDialog(onDismiss = { showVendorKeys = false })
    if (showKeyboxPool) KeyboxPoolDialog(onDismiss = { showKeyboxPool = false })
}

@Composable
private fun ToolHeading(@StringRes title: Int) {
    Xc8SectionLabel(
        text = stringResource(title),
        modifier = Modifier.padding(vertical = 8.dp).semantics { heading() },
    )
}
