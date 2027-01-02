package me.weishu.kernelsu.ui.screen.flash

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.component.KeyEventBlocker
import me.weishu.kernelsu.ui.design.glass.xGlassBody
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.theme.LocalEnableBlur
import me.weishu.kernelsu.ui.util.BlurredBar
import me.weishu.kernelsu.ui.util.rememberBlurBackdrop
import top.yukonga.miuix.kmp.basic.FloatingActionButton
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Share
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * @author weishu
 * @date 2023/1/1.
 */


// Lets you flash modules sequentially when mutiple zipUris are selected
@Composable
fun FlashScreenMiuix(
    state: FlashUiState,
    actions: FlashScreenActions,
) {
    val enableBlur = LocalEnableBlur.current
    val scrollState = rememberScrollState()
    val backdrop = rememberBlurBackdrop(enableBlur)
    val blurActive = backdrop != null
    val barColor = Color.Transparent

    // 对话框是同窗口玻璃浮层，必须叠在 Scaffold 之上，所以整体包一层 Box
    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopBar(
                    state.flashingStatus,
                    onBack = actions.onBack,
                    onSave = actions.onSaveLog,
                    backdrop = backdrop,
                    barColor = barColor,
                    patchOnly = state.patchOnly,
                )
            },
            floatingActionButton = {
                if (state.showStuckBootTxn) {
                    // 事务卡住时刷写闸门是永久关的，必须给一个显式的解除动作。
                    FloatingActionButton(
                        modifier = Modifier
                            .padding(
                                bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
                                end = 20.dp,
                            )
                            .border(0.05.dp, colorScheme.error.copy(alpha = 0.6f), CircleShape),
                        onClick = actions.onClearStuckBootTxn,
                        shadowElevation = 0.dp,
                        content = {
                            Icon(
                                Icons.Rounded.Delete,
                                stringResource(id = R.string.flash_boot_txn_clear),
                                Modifier.size(40.dp),
                                tint = colorScheme.onPrimary,
                            )
                        },
                    )
                } else if (state.flashingStatus == FlashingStatus.SUCCESS) {
                    val isRebootAction = state.showRebootAction
                    FloatingActionButton(
                        modifier = Modifier
                            .padding(
                                bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() +
                                        WindowInsets.captionBar.asPaddingValues().calculateBottomPadding() + 20.dp,
                                end = 20.dp
                            )
                            .border(0.05.dp, colorScheme.outline.copy(alpha = 0.5f), CircleShape),
                        onClick = {
                            if (!state.actionInProgress) {
                                if (isRebootAction) actions.onReboot() else actions.onClose()
                            }
                        },
                        shadowElevation = 0.dp,
                        content = {
                            if (state.actionInProgress) {
                                InfiniteProgressIndicator(color = colorScheme.onPrimary)
                            } else {
                                Icon(
                                    if (isRebootAction) Icons.Rounded.PowerSettingsNew else Icons.Rounded.Close,
                                    stringResource(if (isRebootAction) state.rebootLabelRes else R.string.close),
                                    Modifier.size(40.dp),
                                    tint = colorScheme.onPrimary
                                )
                            }
                        },
                    )
                }
            },
            popupHost = { },
            contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)
        ) { innerPadding ->
            val layoutDirection = LocalLayoutDirection.current
            KeyEventBlocker {
                it.key == Key.VolumeDown || it.key == Key.VolumeUp
            }

            Box(modifier = if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier) {
                Column(
                    modifier = Modifier
                        .fillMaxSize(1f)
                        .scrollEndHaptic()
                        .padding(
                            start = innerPadding.calculateStartPadding(layoutDirection),
                            end = innerPadding.calculateEndPadding(layoutDirection),
                        )
                        .verticalScroll(scrollState),
                ) {
                    LaunchedEffect(state.text) {
                        scrollState.animateScrollTo(scrollState.maxValue)
                    }
                    Spacer(Modifier.height(innerPadding.calculateTopPadding()))
                    // 日志压进玻璃卡体：磨砂玻璃垫底后文字跟着主题语义色走
                    // （浅色档深字 / 深色档浅字），不再固定纯黑。
                    Text(
                        modifier = Modifier
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .fillMaxWidth()
                            .xGlassBody(backdrop = backdrop, shape = Xc.shapes.lg)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        text = state.text,
                        color = Xc.colors.text,
                        fontSize = Xc.type.sub,
                        fontFamily = FontFamily.Monospace,
                    )
                    if (state.flashingStatus == FlashingStatus.SUCCESS && state.showRebootAction) {
                        // 成功页要有**带文字**的重启入口：之前只有一个无文字的图标 FAB
                        // （Refresh 图标），用户以为"没有重启选项"（2026-12-18 bugreport）。
                        Spacer(Modifier.height(12.dp))
                        TextButton(
                            onClick = { if (!state.actionInProgress) actions.onReboot() },
                            text = stringResource(state.rebootLabelRes),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp),
                        )
                    }
                    if (state.flashingStatus == FlashingStatus.SUCCESS && state.patchOnly) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.patch_success_hint),
                            color = Xc.colors.textSecondary,
                            fontSize = Xc.type.sub,
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                    }
                    Spacer(
                        Modifier.height(
                            12.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() +
                                    WindowInsets.captionBar.asPaddingValues().calculateBottomPadding()
                        )
                    )
                }
            }
        }

        if (state.showJailbreakWarning) {
            JailbreakFlashWarningDialog(
                backdrop = backdrop,
                onConfirm = actions.onConfirmJailbreakWarning,
                onDismiss = actions.onDismissJailbreakWarning,
            )
        }
    }
}


@Composable
private fun TopBar(
    status: FlashingStatus,
    onBack: () -> Unit = {},
    onSave: () -> Unit = {},
    backdrop: LayerBackdrop?,
    barColor: Color,
    patchOnly: Boolean = false,
) {
    BlurredBar(backdrop) {
        SmallTopAppBar(
            title = stringResource(
                when (status) {
                    FlashingStatus.FLASHING -> R.string.flashing
                    FlashingStatus.SUCCESS -> if (patchOnly) R.string.patch_success else R.string.flash_success
                    FlashingStatus.FAILED -> R.string.flash_failed
                }
            ),
            color = barColor,
            navigationIcon = {
                IconButton(
                    onClick = onBack
                ) {
                    val layoutDirection = LocalLayoutDirection.current
                    Icon(
                        modifier = Modifier.graphicsLayer {
                            if (layoutDirection == LayoutDirection.Rtl) scaleX = -1f
                        },
                        imageVector = MiuixIcons.Back,
                        contentDescription = null,
                        tint = colorScheme.onBackground
                    )
                }
            },
            actions = {
                IconButton(
                    onClick = onSave
                ) {
                    Icon(
                        imageVector = MiuixIcons.Share,
                        contentDescription = stringResource(id = R.string.save_log),
                        tint = colorScheme.onBackground
                    )
                }
            },
        )
    }
}
