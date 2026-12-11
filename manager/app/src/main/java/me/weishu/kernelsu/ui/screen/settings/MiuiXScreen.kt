package me.weishu.kernelsu.ui.screen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.design.panel.Xc8Panel
import me.weishu.kernelsu.ui.design.panel.Xc8Row
import me.weishu.kernelsu.ui.design.sukisu.SukiCard
import me.weishu.kernelsu.ui.design.sukisu.SukiDetailScaffold
import me.weishu.kernelsu.ui.design.sukisu.SukiRow
import me.weishu.kernelsu.ui.design.sukisu.SukiSpace
import me.weishu.kernelsu.ui.design.sukisu.SukiTheme
import me.weishu.kernelsu.ui.design.sukisu.SukiTrailing
import me.weishu.kernelsu.ui.design.sukisu.UiLayer
import me.weishu.kernelsu.ui.design.sukisu.UiLayerStore
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.theme.isInDarkTheme
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.TopAppBar

/**
 * 界面风格页：在这里切 [UiLayer]。
 *
 * **两套 UI 各画各的**：这一页本身也分两个版本 —— 选第一层时用 miuix 的骨架，
 * 选第二层时用第二层自己的骨架（[SukiDetailScaffold]）。这样切层之后你看到的
 * 是整页换掉，而不是第一层的壳里塞着第二层的控件。
 *
 * 之前这里是个只有标题栏的空壳（设置入口已经接好，但没有内容，也没有任何地方写
 * [UiLayerStore]），所以第二层在界面上根本打不开。
 */
@Composable
fun MiuiXScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val layer by remember(context) { UiLayerStore.state(context) }.collectAsStateWithLifecycle()
    val pick: (UiLayer) -> Unit = { UiLayerStore.write(context, it) }
    if (layer == UiLayer.SUKI) {
        // 必须包 SukiTheme：这一页是**推上来的二级页**，不在设置页那层主题里。
        // 不包的话它永远拿浅色令牌，而底下的一级页跟着系统走深色 —— 转场时
        // 浅色页盖在深色页上，看起来就是第一屏留下了一块黑影。
        SukiTheme(isDark = isInDarkTheme()) {
            SukiStylePage(current = layer, onPick = pick, onBack = onBack)
        }
    } else {
        MiuixStylePage(current = layer, onPick = pick, onBack = onBack)
    }
}

/** 第二层版本：一卡两行 + 单选圈。 */
@Composable
private fun SukiStylePage(
    current: UiLayer,
    onPick: (UiLayer) -> Unit,
    onBack: () -> Unit,
) {
    SukiDetailScaffold(
        title = stringResource(R.string.settings_ui_mode),
        onBack = onBack,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(padding)
                .padding(horizontal = SukiSpace.page),
            verticalArrangement = Arrangement.spacedBy(SukiSpace.cardGap),
        ) {
            SukiCard {
                SukiRow(
                    title = stringResource(R.string.settings_miuix),
                    trailing = SukiTrailing.Radio(current == UiLayer.MIUIX),
                    divider = false,
                    onClick = { onPick(UiLayer.MIUIX) },
                )
                SukiRow(
                    title = stringResource(R.string.settings_suki),
                    trailing = SukiTrailing.Radio(current == UiLayer.SUKI),
                    onClick = { onPick(UiLayer.SUKI) },
                )
            }
        }
    }
}

/** 第一层版本：miuix 骨架 + Xc8 面板。 */
@Composable
private fun MiuixStylePage(
    current: UiLayer,
    onPick: (UiLayer) -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                color = Color.Transparent,
                title = stringResource(R.string.settings_ui_mode),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.close),
                            tint = Xc.colors.text,
                        )
                    }
                },
            )
        },
        popupHost = { },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(padding)
                .padding(horizontal = 16.dp),
        ) {
            Xc8Panel {
                Xc8Row(
                    title = stringResource(R.string.settings_miuix),
                    onClick = { onPick(UiLayer.MIUIX) },
                    trailing = { if (current == UiLayer.MIUIX) SelectedMark() },
                )
                Xc8Row(
                    title = stringResource(R.string.settings_suki),
                    onClick = { onPick(UiLayer.SUKI) },
                    trailing = { if (current == UiLayer.SUKI) SelectedMark() },
                )
            }
        }
    }
}

@Composable
private fun SelectedMark() {
    Icon(
        imageVector = Icons.Rounded.Check,
        contentDescription = null,
        tint = Xc.colors.text,
    )
}
