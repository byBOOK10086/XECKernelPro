package me.weishu.kernelsu.ui.design.panel

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cottage
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import me.weishu.kernelsu.ui.design.glass.xPlateIfTranslucent
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.design.token.XcEasing
import top.yukonga.miuix.kmp.basic.Icon

/** 一席的直径。 */
private val DockSlot = 48.dp

/** 席间空隙。滑块位移量 = [DockSlot] + [DockGap]。 */
private val DockGap = 6.dp

/**
 * 底栏（2026-11-11 第四版：选中态从"实心墨圆"改成"强调色滑块"）。
 *
 * ## 这一版修的是什么
 *
 * 第三版把每一席做成「选中 = 实心圆填 `Xc.colors.text`」。在奶白纸面上，那是
 * 一颗 #29332E 的近黑圆，**不透明、无过渡、瞬间跳变** —— 用户原话是"深色圆形过于
 * 突兀"。突兀感来自三件事的叠加：太深的填充、太硬的边界、以及切换时没有任何过渡。
 *
 * 这一版三件一起改：
 *  * 填充 → `accent @ 14%`：还是"选中"，但落在纸色上是鼠尾草绿的一层薄雾，
 *    不再是贴上去的一块黑；
 *  * 形状 → 仍然 46dp 圆形（设计稿的圆是这一栏的特征，不改）；
 *  * 运动 → 改成**一颗滑块在四席之间移动** + 图标颜色/缩放过渡。上一版是每格
 *    自己闪一下，眼睛看到的是一次跳变；单颗滑块移动才能读出"位置变了"。
 *
 * ## 为什么不做"液体玻璃"
 *
 * 仓库里那套玻璃底栏（`ui/component/FloatingBottomBar.kt`）已经不在这条渲染路径上
 * （`BottomBar()` 零调用），而且它依赖 backdrop 采样链，在没有模糊的设备上会退化成
 * 一坨脏色。这一栏保持"微透明实色 + 1px 描边"，与设计稿的克制方向一致。
 *
 * 页面索引与 [me.weishu.kernelsu.ui.viewmodel.MainPagerConfig] 保持一致：
 * 0 设备 / 1 超级用户 / 2 模块 / 3 设置（检测已降级为二级页面）。
 */
@Composable
fun Xc8Dock(
    selectedPage: Int,
    onSelectPage: (Int) -> Unit,
    modifier: Modifier = Modifier,
    moduleBadge: Int = 0,
    superuserCount: Int = 0,
    /**
     * false = 只有管理器、没有完整 KernelSU（无 root / 驱动未应答）。
     *
     * 旧 miuix 底栏（BottomBarMiuix / NavigationRailMiuix）本来就有
     * `if (!fullFeatured) return`；换成 Xc8Dock 后这条门禁丢了，超级用户和
     * 模块页会在完全没有 root 的设备上继续暴露。这里把两席隐藏，只留
     * 设备与设置；已保存的 1/2 页码由 MainScreen 夹回。
     */
    fullFeatured: Boolean = true,
    /** true = 悬浮药丸；false = 贴底整宽栏（设置里的“悬浮底栏”开关）。 */
    floating: Boolean = true,
) {
    val items = listOf(
        DockItem(Icons.Rounded.Cottage, stringResource(R.string.home_section_device), 0),
        DockItem(Icons.Rounded.Person, stringResource(R.string.superuser), 1),
        DockItem(Icons.Rounded.Extension, stringResource(R.string.module), 2),
        DockItem(Icons.Rounded.Settings, stringResource(R.string.settings), 3),
    ).filter { fullFeatured || it.page == 0 || it.page == 3 }
    val surface = Xc.colors.surface
    val rim = Xc.maskRim
    val accent = Xc.colors.accent
    // 微透明：底色本身就是页面的纸色，透出一点点让托盘"浮"起来，
    // 但不做 backdrop 模糊 —— 扁平面板一旦半透明到 70% 以下，文字会开始发虚。
    val trayAlpha = if (Xc.colors.isDark) 0.82f else 0.88f

    // 无 root 时 1/2 会被过滤掉；找不到就落到第一席，不能让它算成 -1
    // 把滑块顶到托盘外。
    val effectiveSelectedPage = items.firstOrNull { it.page == selectedPage }?.page
        ?: items.firstOrNull()?.page
        ?: 0
    val selectedIndex = items.indexOfFirst { it.page == effectiveSelectedPage }.coerceAtLeast(0)

    if (!floating) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                // 贴边底栏：透明档走玻璃板（全宽、只圆上角由调用点决定），不透明档照旧。
                .xPlateIfTranslucent(androidx.compose.foundation.shape.RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .then(
                    if (Xc.surfaceAlpha < 0.999f) Modifier else Modifier.background(surface.copy(alpha = trayAlpha)),
                )
                .navigationBarsPadding()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { item ->
                DockItemCell(
                    item = item,
                    selected = item.page == effectiveSelectedPage,
                    showBadge = (item.page == 2 && moduleBadge > 0) ||
                        (item.page == 1 && superuserCount > 0),
                    onClick = { onSelectPage(item.page) },
                )
            }
        }
        return
    }

    val pitch = DockSlot + DockGap
    val indicatorOffset by animateDpAsState(
        targetValue = pitch * selectedIndex,
        animationSpec = tween(Xc.motion.state, easing = XcEasing.standard),
        label = "dockIndicator",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .clip(Xc.shapes.pill)
                .xPlateIfTranslucent(Xc.shapes.pill)
            .then(
                if (Xc.surfaceAlpha < 0.999f) {
                    Modifier
                } else {
                    Modifier.background(surface.copy(alpha = trayAlpha), Xc.shapes.pill)
                },
            )
                .border(1.dp, rim.copy(alpha = 0.75f), Xc.shapes.pill)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            // 滑块与图标叠在同一个坐标系里：滑块按 pitch 平移，图标行位置固定，
            // 所以容器宽度自始至终不变 —— 设计要求「不允许导航栏整体跳动」。
            Box {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(indicatorOffset.roundToPx(), 0) }
                        .size(DockSlot)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.14f)),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(DockGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items.forEach { item ->
                        DockItemCell(
                            item = item,
                            selected = item.page == effectiveSelectedPage,
                            showBadge = (item.page == 2 && moduleBadge > 0) ||
                                (item.page == 1 && superuserCount > 0),
                            onClick = { onSelectPage(item.page) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 一席：图标 + 无障碍标签 + 目标页。
 *
 * 颜色与缩放都是 [animateColorAsState] / [animateFloatAsState] 驱动的，不用
 * `indication` —— 底栏的反馈是"滑块移过去 + 图标变色"，再叠一层按压凹陷会互相打架。
 */
@Composable
private fun DockItemCell(
    item: DockItem,
    selected: Boolean,
    showBadge: Boolean,
    onClick: () -> Unit,
) {
    val badgeDescription = if (showBadge) stringResource(R.string.nav_badge_has_items) else null
    val tint by animateColorAsState(
        targetValue = if (selected) Xc.colors.accent else Xc.colors.textMuted,
        animationSpec = tween(Xc.motion.state, easing = XcEasing.standard),
        label = "dockTint",
    )
    val scale by animateFloatAsState(
        targetValue = if (selected) Xc.motion.navIconScale else 1f,
        animationSpec = tween(Xc.motion.state, easing = XcEasing.standard),
        label = "dockScale",
    )
    Box(
        modifier = Modifier
            .size(DockSlot)
            .clip(CircleShape)
            .semantics {
                this.selected = selected
                role = Role.Tab
                badgeDescription?.let { stateDescription = it }
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = item.icon,
            contentDescription = item.label,
            tint = tint,
            modifier = Modifier
                .size(21.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
        )
        if (showBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-7).dp, y = 8.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(Xc.colors.accent),
            )
        }
    }
}

/** 底栏一格：图标 + 无障碍标签 + 目标页。 */
private data class DockItem(
    val icon: ImageVector,
    val label: String,
    val page: Int,
)
