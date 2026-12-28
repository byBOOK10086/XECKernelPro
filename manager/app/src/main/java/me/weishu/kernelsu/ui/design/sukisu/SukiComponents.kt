package me.weishu.kernelsu.ui.design.sukisu

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Cottage
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.ui.design.clear.clearShaderUsable
import top.yukonga.miuix.kmp.shader.isRuntimeShaderSupported
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import kotlin.math.abs
import me.weishu.kernelsu.ui.design.glass.xTranslucentPlate
import me.weishu.kernelsu.ui.design.clear.ClearGlassSurface
import me.weishu.kernelsu.ui.design.clear.LocalWallpaperBackdrop
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.design.token.LocalXcReducedMotion

/**
 * 第二 UI 层的组件族。
 *
 * 三条硬规矩（写在这里是因为后面每个页面都会照抄）：
 *
 * 1. **一卡多行**：一个分组是一张卡，行与行之间只有 1px 分割线，
 *    不允许每行各自圆角 —— 那是「叠卡片」，不是这一层的形态。
 * 2. **分割线只在卡内**：线从卡片内边距起、到内边距止，不顶到卡边。
 * 3. **可点的东西都要有反馈**：统一走 [sukiClickable]（按下收缩 + 回弹），
 *    不再出现「点了没反应」的控件。水滴反馈是第一层的东西，这一层不用。
 */

/** 分组标题。 */
@Composable
fun SukiSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = Suki.colors.secondary,
        modifier = modifier.padding(start = 3.dp, top = SukiSpace.sectionGap, bottom = 8.dp),
    )
}

/**
 * 分组卡片。
 *
 * [content] 里放 [SukiRow]；第一行传 `divider = false`，
 * 其余行按默认画分割线。
 */
@Composable
fun SukiCard(
    modifier: Modifier = Modifier,
    fill: Color = Suki.colors.paper,
    radius: Dp = Suki.shapes.card,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(radius)
    val translucent = Suki.surfaceAlpha < 0.999f
    Column(
        modifier = modifier
            .fillMaxWidth()
            // 透明档走与第一层同一套玻璃板；不透明档保持 Suki 自己的实色 + 遮罩边。
            .then(
                if (translucent) {
                    Modifier.xTranslucentPlate(shape, fill = fill.sukiSurface(), rim = Xc.maskRim)
                } else {
                    Modifier.clip(shape).background(fill.sukiSurface())
                },
            ),
        content = content,
    )
}

/** 行尾类型。 */
sealed interface SukiTrailing {
    data object None : SukiTrailing
    data object Chevron : SukiTrailing
    data object Dot : SukiTrailing
    data object DotOff : SukiTrailing
    data class Toggle(val checked: Boolean) : SukiTrailing
    data class Radio(val checked: Boolean) : SukiTrailing
}

/**
 * 卡内的一行。
 *
 * [divider] 画的是**这一行的顶线**；所以一个三行分组的第一行传 false。
 */
@Composable
fun SukiRow(
    title: String,
    modifier: Modifier = Modifier,
    value: String? = null,
    subtitle: String? = null,
    leading: ImageVector? = null,
    trailing: SukiTrailing = SukiTrailing.Chevron,
    divider: Boolean = true,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    val colors = Suki.colors
    val clickable = onClick != null && enabled
    // 分割线：遮罩档用第一层的亮边（不跟着淡掉），不透明档照旧。
    val dividerColor = colors.divider.sukiRim()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (subtitle == null) SukiSpace.rowHeight else SukiSpace.rowHeight + 16.dp)
            .then(if (divider) Modifier.drawBehind {
                drawLine(
                    color = dividerColor,
                    start = Offset(SukiSpace.cardPadH.toPx(), 0f),
                    end = Offset(size.width - SukiSpace.cardPadH.toPx(), 0f),
                    strokeWidth = 1.dp.toPx(),
                )
            } else Modifier)
            .then(
                if (clickable) {
                    Modifier.sukiClickable(enabled = enabled, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = SukiSpace.cardPadH),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            Icon(
                imageVector = leading,
                contentDescription = null,
                tint = if (enabled) colors.accentInk else colors.mutedInk,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = SukiType.body.value.sp,
                color = if (enabled) colors.ink else colors.mutedInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    fontSize = SukiType.rowSubtitle.value.sp,
                    color = colors.mutedInk,
                    // 两行：设置页有几条副标题在 360dp 上会超出第一行，
                    // 截断等于把说明丢掉（第一层给的是两行）。
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (value != null) {
            Text(
                text = value,
                fontSize = SukiType.rowValue.value.sp,
                color = colors.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // 有开关时把文字让到开关左边，否则会被盖住（设计稿踩过的坑）。
                modifier = Modifier.padding(end = if (trailing is SukiTrailing.Toggle) 10.dp else 4.dp),
            )
        }
        when (trailing) {
            SukiTrailing.None -> Unit
            SukiTrailing.Chevron -> Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.mutedInk,
                modifier = Modifier.size(18.dp),
            )
            SukiTrailing.Dot -> StatusDot(colors.success)
            SukiTrailing.DotOff -> StatusDot(colors.mutedInk)
            is SukiTrailing.Toggle -> SukiSwitch(checked = trailing.checked)
            is SukiTrailing.Radio -> SukiRadio(checked = trailing.checked)
        }
    }
}

/** 行尾状态点。 */
@Composable
private fun StatusDot(color: Color) {
    Box(
        modifier = Modifier
            .size(8.dp)
            .clip(RoundedCornerShape(Suki.shapes.pill))
            .background(color),
    )
}

/** 单选圈：选中时内点放大淡入，圈本身换成强调色。 */
@Composable
private fun SukiRadio(checked: Boolean) {
    val colors = Suki.colors
    val progress by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = sukiSpec(SukiDuration.short, SukiEasing.emphasized),
        label = "sukiRadio",
    )
    val ring = RoundedCornerShape(Suki.shapes.pill)
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(ring)
            .border(1.5.dp, if (checked) colors.accent else colors.mutedInk, ring),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(9.dp)
                .graphicsLayer {
                    scaleX = progress
                    scaleY = progress
                    alpha = progress
                }
                .clip(ring)
                .background(colors.accent),
        )
    }
}

/** 开关。视觉件，状态由调用方给；滑块位置与轨道色都跟着 [checked] 走动画。 */
@Composable
fun SukiSwitch(
    checked: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = Suki.colors
    val progress by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = sukiSpec(SukiDuration.short, SukiEasing.emphasized),
        label = "sukiSwitch",
    )
    Box(
        modifier = modifier
            .width(34.dp)
            .height(22.dp)
            .clip(RoundedCornerShape(Suki.shapes.pill))
            .background(lerp(colors.divider, colors.accent, progress)),
        contentAlignment = Alignment.CenterStart,
    ) {
        // 轨道 34、滑块 16、两端各留 3 —— 滑块行程正好 12dp。
        Box(
            modifier = Modifier
                .offset { IntOffset((3.dp.toPx() + progress * 12.dp.toPx()).roundToInt(), 0) }
                .size(16.dp)
                .clip(RoundedCornerShape(Suki.shapes.pill))
                .background(colors.paper),
        )
    }
}

/** 药丸标签（状态卡上的 `LKM`）。 */
@Composable
fun SukiTag(
    text: String,
    modifier: Modifier = Modifier,
    fg: Color = Suki.colors.success,
    bg: Color = Suki.colors.successPill,
) {
    Text(
        text = text,
        fontSize = SukiType.caption.value.sp,
        fontWeight = FontWeight.SemiBold,
        color = fg,
        modifier = modifier
            .clip(RoundedCornerShape(Suki.shapes.tag))
            .background(bg.sukiSurface())
            .padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

/** 列表里的图标砖（应用 / 模块图标）。 */
@Composable
fun SukiAppIcon(
    glyph: String,
    modifier: Modifier = Modifier,
    tint: Color = Suki.colors.soft,
    size: Dp = 44.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(Suki.shapes.tile))
            .background(tint.sukiSurface()),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = glyph,
            fontSize = (size.value * 0.36f).sp,
            fontWeight = FontWeight.SemiBold,
            color = Suki.colors.accentInk,
        )
    }
}

/** 搜索框。 */
@Composable
fun SukiSearchField(
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val colors = Suki.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(Suki.shapes.field))
            .background(colors.muted.sukiSurface())
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = colors.mutedInk,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = placeholder,
            fontSize = SukiType.body.value.sp,
            color = colors.mutedInk,
        )
    }
}

/** 顶栏：logo + 字标，右侧可选两个图标按钮。 */
@Composable
fun SukiBrandBar(
    modifier: Modifier = Modifier,
    trailing: @Composable (RowScope.() -> Unit)? = null,
) {
    val colors = Suki.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = SukiSpace.page),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // logo 走系统图标资源，不改动任何美术资产。
        androidx.compose.foundation.Image(
            painter = androidx.compose.ui.res.painterResource(
                id = me.weishu.kernelsu.R.drawable.ic_launcher_foreground,
            ),
            contentDescription = null,
            modifier = Modifier.size(46.dp),
        )
        Spacer(Modifier.width(8.dp))
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
            Text(
                text = "XECKernel",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = colors.ink,
            )
            Text(
                text = "Ultra",
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                color = colors.brandBlue,
            )
        }
        trailing?.invoke(this)
    }
}

/** 浮动胶囊导航的四个槽位。 */
enum class SukiTab(val labelRes: Int, val icon: ImageVector) {
    Device(me.weishu.kernelsu.R.string.home_section_device, Icons.Rounded.Cottage),
    SuperUser(me.weishu.kernelsu.R.string.superuser, Icons.Rounded.Person),
    Module(me.weishu.kernelsu.R.string.module, Icons.Rounded.Extension),
    Settings(me.weishu.kernelsu.R.string.settings, Icons.Rounded.Settings),
}

/**
 * 浮动胶囊导航 · 液态玻璃。
 *
 * 底栏与选中指示器都是**真 clear glass**（`ClearGlassSurface`：圆角盒 SDF → 屏幕空间
 * 法线 → 二次斜面折射 → 亮度自适应 → 菲涅尔亮边 + 贴边高光），采样源是根层的壁纸
 * backdrop —— 导航栏不在壁纸的录制子树里，采它合法。指示器是一块折射更强的透镜，
 * 滑动时按「还差多远」横向拉伸，落位收圆；设备不支持 RenderEffect 或没有采样源时
 * 自动落到实色 + 亮边档（同一个入口）。
 */
@Composable
fun SukiNavBar(
    selected: SukiTab,
    onSelect: (SukiTab) -> Unit,
    modifier: Modifier = Modifier,
    tabs: List<SukiTab> = SukiTab.entries,
) {
    val backdrop = LocalWallpaperBackdrop.current
    val darkTheme = Suki.colors.bg.luminance() < 0.5f
    val barShape = RoundedCornerShape(Suki.shapes.nav)
    val wallpaper = LocalDockWallpaper.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val shader = remember { isRuntimeShaderSupported() && clearShaderUsable }
    var bounds by remember { mutableStateOf<DockBounds?>(null) }
    val samples = key(wallpaper, bounds, tabs.size) {
        val area = bounds
        val colors by produceState<List<Color>>(emptyList()) {
            if (wallpaper != null && area != null && !area.row.isEmpty) {
                value = withContext(Dispatchers.Default) { wallpaper.sample(area, tabs.size) }
            }
        }
        colors
    }
    val fallbackInk = if (darkTheme) Color.White else Color(0xFF1C1F24)
    val barTint = if (darkTheme) Color.Black.copy(alpha = 0.26f) else Color.White.copy(alpha = 0.24f)
    val barRim = Color.White.copy(alpha = if (darkTheme) 0.17f else 0.32f)
    val lensTint = if (darkTheme) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.10f)
    val lensRim = Color.White.copy(alpha = if (darkTheme) 0.29f else 0.48f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .height(62.dp)
            .shadow(
                elevation = 12.dp,
                shape = barShape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = 0.22f),
                spotColor = Color.Black.copy(alpha = 0.22f),
            ),
    ) {
        ClearGlassSurface(
            backdrop = backdrop,
            modifier = Modifier.fillMaxSize(),
            shape = barShape,
            tint = barTint,
            blurRadius = 3.dp,
            refraction = 12.dp,
            rimColor = barRim,
            adaptive = true,
            specular = 0.52f,
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(6.dp)) {
                val slotWidth = maxWidth / tabs.size
                // 用实际 tabs 里的下标，不要用 enum ordinal：无 root 时 tabs 只有
                // [Device, Settings] 两项，ordinal=3 的 Settings 会把透镜推出栏外。
                val selectedIndex = tabs.indexOf(selected).coerceAtLeast(0)
                val reduced = LocalXcReducedMotion.current
                val position by animateFloatAsState(
                    targetValue = selectedIndex.toFloat(),
                    animationSpec = if (reduced) {
                        snap()
                    } else {
                        spring(dampingRatio = 0.8f, stiffness = 380f)
                    },
                    label = "sukiNavIndicator",
                )
                // 还在路上就横向拉伸：差得越远越宽，落位时收圆。
                val stretch = 1f + (abs(selectedIndex - position) * 0.20f).coerceAtMost(0.17f)
                val lensWidth = (slotWidth - 4.dp) * stretch
                ClearGlassSurface(
                    backdrop = backdrop,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset {
                            IntOffset(
                                ((position + 0.5f) * slotWidth.toPx() - lensWidth.toPx() / 2f).roundToInt(),
                                0,
                            )
                        }
                        .width(lensWidth)
                        .height(50.dp),
                    shape = RoundedCornerShape(25.dp),
                    tint = lensTint,
                    blurRadius = 2.dp,
                    refraction = 16.dp,
                    rimColor = lensRim,
                    adaptive = true,
                    specular = 0.74f,
                ) {}
                Row(
                    modifier = Modifier.fillMaxSize().onGloballyPositioned { coordinates ->
                        bounds = DockBounds(coordinates.findRootCoordinates().size, coordinates.boundsInRoot())
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEachIndexed { index, tab ->
                        val active = tab == selected
                        val sample = samples.getOrNull(if (rtl) tabs.lastIndex - index else index)
                        val surface = Xc.colors.surface
                        val ink = remember(sample, active, shader, barTint, lensTint, surface, fallbackInk) {
                            if (sample == null) {
                                fallbackInk.copy(alpha = if (active) 1f else 0.70f)
                            } else {
                                dockInk(sample, if (active) lensTint else barTint, surface, shader, active)
                            }
                        }
                        val inkShadow = if (ink.luminance() > 0.5f) Color.Black.copy(alpha = 0.45f)
                            else Color.White.copy(alpha = 0.6f)
                        val tint by animateColorAsState(
                            targetValue = ink,
                            animationSpec = sukiSpec<Color>(SukiDuration.short),
                            label = "sukiNavTint",
                        )
                        val glyphScale by animateFloatAsState(
                            targetValue = if (active) 1.12f else 1f,
                            animationSpec = sukiSpec(SukiDuration.short, SukiEasing.emphasized),
                            label = "sukiNavGlyph",
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .sukiClickable { onSelect(tab) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier
                                    .size(20.dp)
                                    .graphicsLayer {
                                        scaleX = glyphScale
                                        scaleY = glyphScale
                                    },
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = androidx.compose.ui.res.stringResource(tab.labelRes),
                                fontSize = 9.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = tint,
                                style = TextStyle(shadow = Shadow(inkShadow, Offset(0f, 1f), 3f)),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 告警条：首页异常态永远排在最前。 */
@Composable
fun SukiWarning(
    text: String,
    modifier: Modifier = Modifier,
    tone: SukiTone = SukiTone.Warn,
    onClick: (() -> Unit)? = null,
) {
    val colors = Suki.colors
    val fg = when (tone) {
        // 这一层没有黄色：需要留意 = 品牌橙，必须处理 = 红。
        SukiTone.Warn -> colors.accent
        SukiTone.Danger -> colors.danger
        SukiTone.Success -> colors.success
        SukiTone.Neutral -> colors.secondary
    }
    val bg = when (tone) {
        SukiTone.Warn -> colors.soft
        SukiTone.Danger -> colors.dangerTint
        SukiTone.Success -> colors.successTint
        SukiTone.Neutral -> colors.muted
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Suki.shapes.card))
            .background(bg.sukiSurface())
            .then(if (onClick != null) Modifier.sukiClickable(onClick = onClick) else Modifier)
            .padding(horizontal = SukiSpace.cardPadH, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            fontSize = SukiType.body.value.sp,
            color = fg,
            modifier = Modifier.weight(1f),
        )
        if (onClick != null) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** 语义色调。 */
enum class SukiTone { Success, Warn, Danger, Neutral }

/** 描边卡片（评分卡这类需要区分于普通卡片的容器）。 */
@Composable
fun SukiOutlinedCard(
    modifier: Modifier = Modifier,
    fill: Color = Suki.colors.paper,
    radius: Dp = Suki.shapes.card,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(radius)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (Suki.surfaceAlpha < 0.999f) {
                    Modifier.xTranslucentPlate(shape, fill = fill.sukiSurface(), rim = Xc.maskRim)
                } else {
                    Modifier
                        .clip(shape)
                        .background(fill.sukiSurface())
                        .border(1.dp, Suki.colors.divider.sukiRim(), shape)
                },
            ),
        content = content,
    )
}

/**
 * 一页的骨架：内容留白。
 *
 * 导航**已经上移到壳层**（MainScreen）：四个主分页共用同一根 [SukiNavBar]，
 * 页面只负责自己的内容和底部留白 —— 导航画在页面里的话，切页时会出现两套叠在一起
 * （真机上就是这么露出来的）。
 *
 * **这里不刷底色**：第一层的自定义背景 / 全局背景画在根层，页面必须是透明的才能透出来
 * （用户要求第二层跟着主界面的背景走）。卡片自己的透明度由 [Color.sukiSurface] 跟随
 * 「组件透明 / 背景板透明度」。
 *
 * [bottomPadding] 由壳层量好底栏高度后传进来；[content] 收到的 [PaddingValues]
 * 已经算好了「顶部留白 + 底部让开导航」，直接当 `contentPadding` 用即可。
 */
@Composable
fun SukiPageScaffold(
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
    content: @Composable (PaddingValues) -> Unit,
) {
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(modifier = modifier.fillMaxSize()) {
        content(PaddingValues(top = statusBar + 6.dp, bottom = bottomPadding))
    }
}
