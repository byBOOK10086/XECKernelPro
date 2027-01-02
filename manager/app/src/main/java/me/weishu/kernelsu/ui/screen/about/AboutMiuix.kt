package me.weishu.kernelsu.ui.screen.about

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.component.DeveloperListDialog
import me.weishu.kernelsu.ui.design.panel.Xc8Chevron
import me.weishu.kernelsu.ui.design.panel.Xc8Panel
import me.weishu.kernelsu.ui.design.panel.Xc8Row
import me.weishu.kernelsu.ui.design.token.Xc
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back

/**
 * 关于页：和首页/设置同一套 Xc8 面板语言。
 *
 * 旧实现是一个巨大的视差 logo + 全屏 `fillParentMaxHeight` 内容项，图标还会
 * 先放大到 245dp 再裁成 100dp，滚动后只剩大片空白。这里收敛成：
 * 顶部品牌信息 → 链接 → 开发者名单 → AGPL，全部走 Xc8Panel。
 */
@Composable
fun AboutScreenMiuix(
    state: AboutUiState,
    actions: AboutScreenActions,
) {
    val scrollBehavior = MiuixScrollBehavior()
    var showDevelopers by remember { mutableStateOf(false) }

    DeveloperListDialog(
        show = showDevelopers,
        onDismissRequest = { showDevelopers = false },
    )

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                color = Color.Transparent,
                title = state.title,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(
                            imageVector = MiuixIcons.Back,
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
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            contentPadding = innerPadding,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            overscrollEffect = null,
        ) {
            item(key = "brand") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, bottom = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(RoundedCornerShape(22.dp)),
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_launcher_bg),
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                        Image(
                            painter = painterResource(R.drawable.ic_launcher_foreground),
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                    Text(
                        text = state.appName,
                        fontSize = Xc.type.stat,
                        fontWeight = FontWeight.SemiBold,
                        color = Xc.colors.text,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                    Text(
                        text = state.versionName,
                        fontSize = Xc.type.sub,
                        color = Xc.colors.textMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }

            item(key = "links") {
                Xc8Panel {
                    state.links.forEach { link ->
                        Xc8Row(
                            title = link.fullText,
                            onClick = { actions.onOpenLink(link.url) },
                            trailing = { Xc8Chevron() },
                        )
                    }
                }
            }

            item(key = "developers") {
                Xc8Panel {
                    Xc8Row(
                        title = stringResource(R.string.home_support_title),
                        subtitle = stringResource(R.string.home_support_content),
                        onClick = { showDevelopers = true },
                        trailing = { Xc8Chevron() },
                    )
                }
            }

            item(key = "license") {
                Xc8Panel {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = stringResource(R.string.about_agpl_title),
                            fontSize = Xc.type.body,
                            fontWeight = FontWeight.Medium,
                            color = Xc.colors.text,
                        )
                        Text(
                            text = stringResource(R.string.about_agpl_notice),
                            fontSize = Xc.type.sub,
                            lineHeight = 18.sp,
                            color = Xc.colors.textMuted,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }

            item(key = "bottom") {
                Spacer(
                    Modifier.height(
                        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 8.dp,
                    ),
                )
            }
        }
    }
}
