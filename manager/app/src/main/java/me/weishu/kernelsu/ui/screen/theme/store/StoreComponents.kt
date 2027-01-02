package me.weishu.kernelsu.ui.screen.theme.store

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GetApp
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import me.weishu.kernelsu.R
import me.weishu.kernelsu.data.theme.Element
import me.weishu.kernelsu.data.theme.StoreBanner
import me.weishu.kernelsu.data.theme.StoreDownloadState
import me.weishu.kernelsu.data.theme.StoreTheme
import me.weishu.kernelsu.ui.component.RemotePreview
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.design.token.XcRadius
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

// --------------------------------------------------------------------------- 基础件
//
// 视觉口径照 HyperOS 主题商店：白卡 + 大圆角封面 + 16dp 页边距 + 药丸按钮，
// 颜色仍然全部来自 Xc 令牌（换主题时整店跟着变），不写死小米橙。

/** 顶栏搜索胶囊（小米主题商店顶部那条，点一下进搜索页）。 */
@Composable
fun StoreSearchPill(
    text: String,
    hint: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(Xc.shapes.pill)
            .background(Xc.surfaceMuted)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = Xc.colors.textMuted,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = text.ifEmpty { hint },
            fontSize = Xc.type.sub,
            color = if (text.isEmpty()) Xc.colors.textMuted else Xc.colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 圆形图标按钮（顶栏铃铛 / 详情页返回）。[badge] > 0 时右上角画红点。 */
@Composable
fun StoreIconCircle(
    icon: ImageVector,
    description: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badge: Int = 0,
) {
    Box(modifier = modifier.size(38.dp), contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .clip(Xc.shapes.pill)
                .background(Xc.surfaceMuted)
                .clickable(onClick = onClick),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = description,
                tint = Xc.colors.textSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
        if (badge > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 8.dp, end = 8.dp)
                    .size(7.dp)
                    .clip(Xc.shapes.pill)
                    .background(Xc.colors.danger),
            )
        }
    }
}

/** 分区标题：左粗标题 + 右「更多 >」。 */
@Composable
fun StoreSectionHeader(
    title: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 10.dp, top = 16.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            fontSize = Xc.type.body,
            fontWeight = FontWeight.Bold,
            color = Xc.colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onAction != null) {
            Row(
                modifier = Modifier
                    .clip(Xc.shapes.pill)
                    .clickable(onClick = onAction)
                    .padding(start = 8.dp, end = 2.dp, top = 3.dp, bottom = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = actionLabel, fontSize = Xc.type.caption, color = Xc.colors.textMuted)
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = Xc.colors.textMuted,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/** 小胶囊标签（免费/已装/可更新/精选/标签）。 */
@Composable
fun StoreBadge(
    text: String,
    background: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        fontSize = Xc.type.nav,
        fontWeight = FontWeight.Medium,
        color = contentColor,
        maxLines = 1,
        modifier = modifier
            .clip(Xc.shapes.xs)
            .background(background)
            .padding(horizontal = 5.dp, vertical = 2.dp),
    )
}

/** 一个 chips 选项。 */
data class StoreChip(val id: String, val label: String)

/**
 * 横向 chips 筛选条。
 *
 * [subtle] = true 时是小米那种"排序条"：未选中透明无底、选中才上强调色底；
 * 默认态则是分类条：未选中灰底、选中强调色浅底 + 强调色文字。
 */
@Composable
fun StoreChipsRow(
    chips: List<StoreChip>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    subtle: Boolean = false,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(chips, key = { _, chip -> chip.id }) { _, chip ->
            val selected = chip.id == selectedId
            Text(
                text = chip.label,
                fontSize = Xc.type.sub,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) Xc.colors.accent else Xc.colors.textSecondary,
                maxLines = 1,
                modifier = Modifier
                    .clip(Xc.shapes.pill)
                    .background(
                        when {
                            selected -> Xc.colors.accentSoft
                            subtle -> Color.Transparent
                            else -> Xc.surfaceMuted
                        }
                    )
                    .clickable { onSelect(chip.id) }
                    .padding(horizontal = if (subtle) 10.dp else 13.dp, vertical = 6.dp),
            )
        }
    }
}

/** 排行页顶部的下划线 tab（小米榜单那种：粗字 + 短横线）。 */
@Composable
fun StoreTabChips(
    chips: List<StoreChip>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        chips.forEach { chip ->
            val selected = chip.id == selectedId
            Column(
                modifier = Modifier
                    .clip(Xc.shapes.xs)
                    .clickable { onSelect(chip.id) }
                    .padding(vertical = 3.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = chip.label,
                    fontSize = Xc.type.body,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) Xc.colors.text else Xc.colors.textMuted,
                    maxLines = 1,
                )
                Box(
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .width(if (selected) 18.dp else 0.dp)
                        .height(3.dp)
                        .clip(Xc.shapes.pill)
                        .background(if (selected) Xc.colors.accent else Color.Transparent),
                )
            }
        }
    }
}

/** 一个标签胶囊；[onClick] 不为空时可点。 */
@Composable
fun StoreTagPill(
    text: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    Text(
        text = text,
        fontSize = Xc.type.nav,
        color = Xc.colors.textSecondary,
        maxLines = 1,
        modifier = modifier
            .clip(Xc.shapes.xs)
            .background(Xc.surfaceMuted)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 5.dp, vertical = 2.dp),
    )
}

/** 主题色板（索引里给了 accent/backdrop 才画）。 */
@Composable
fun StoreSwatches(colors: List<Color>, modifier: Modifier = Modifier) {
    if (colors.isEmpty()) return
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        colors.take(4).forEach { color ->
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(Xc.shapes.pill)
                    .background(color)
                    .border(1.dp, Xc.colors.glassRim, Xc.shapes.pill),
            )
        }
    }
}

// --------------------------------------------------------------------------- 横幅

/**
 * 精选轮播（自动 4.5s 一页，手动滑动后从当前页继续计时）。
 *
 * 小米主题商店的门面位：大图 + 底部渐变纱 + 标题/副标题 + 图内页点。
 */
@Composable
fun StoreBannerCarousel(
    banners: List<Pair<StoreBanner, StoreTheme?>>,
    onOpenTheme: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (banners.isEmpty()) return
    val pagerState = rememberPagerState(pageCount = { banners.size })
    LaunchedEffect(banners.size) {
        if (banners.size <= 1) return@LaunchedEffect
        while (true) {
            delay(4500)
            if (!pagerState.isScrollInProgress && pagerState.pageCount > 1) {
                pagerState.animateScrollToPage((pagerState.currentPage + 1) % pagerState.pageCount)
            }
        }
    }
    Box(modifier = modifier.fillMaxWidth()) {
        HorizontalPager(
            state = pagerState,
            contentPadding = PaddingValues(horizontal = 16.dp),
            pageSpacing = 10.dp,
        ) { page ->
            val (banner, theme) = banners[page]
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.86f)
                    .clip(RoundedCornerShape(XcRadius.card))
                    .clickable(enabled = banner.hasTarget) {
                        banner.themeId.takeIf { it.isNotEmpty() }?.let(onOpenTheme)
                    },
            ) {
                RemotePreview(
                    url = banner.imageUrl,
                    contentDescription = banner.title,
                    modifier = Modifier.fillMaxSize(),
                    placeholder = Xc.surfaceMuted,
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.45f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.74f),
                            )
                        ),
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 14.dp, end = 14.dp, bottom = 13.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = banner.title.ifEmpty { theme?.name.orEmpty() },
                            fontSize = Xc.type.body,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (theme?.featured == true) {
                            StoreBadge(
                                text = stringResource(R.string.themes_featured),
                                background = Xc.colors.accent,
                                contentColor = Xc.colors.onAccent,
                            )
                        }
                    }
                    val subtitle = banner.subtitle.ifEmpty { theme?.author.orEmpty() }
                    if (subtitle.isNotEmpty()) {
                        Text(
                            text = subtitle,
                            fontSize = Xc.type.caption,
                            color = Color.White.copy(alpha = 0.86f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        }
        if (banners.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 28.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(banners.size) { index ->
                    val active = pagerState.currentPage == index
                    Box(
                        modifier = Modifier
                            .width(if (active) 14.dp else 5.dp)
                            .height(5.dp)
                            .clip(Xc.shapes.pill)
                            .background(
                                if (active) {
                                    Color.White
                                } else {
                                    Color.White.copy(alpha = 0.45f)
                                }
                            ),
                    )
                }
            }
        }
    }
}

// --------------------------------------------------------------------------- 金刚区

/** 金刚区的一个入口。[tint] 决定图标与底色（浅底由 tint 自己降透明度得到）。 */
data class StoreShortcut(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val tint: Color,
    val onClick: () -> Unit,
)

/** 首页金刚区：一行最多 5 个圆形彩底图标，下面一行小字。 */
@Composable
fun StoreShortcutRow(
    entries: List<StoreShortcut>,
    modifier: Modifier = Modifier,
) {
    if (entries.isEmpty()) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        entries.take(5).forEach { entry ->
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(Xc.shapes.md)
                    .clickable(onClick = entry.onClick)
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(entry.tint.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = entry.icon,
                        contentDescription = entry.label,
                        tint = entry.tint,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Text(
                    text = entry.label,
                    fontSize = Xc.type.nav,
                    color = Xc.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
                )
            }
        }
    }
}

// --------------------------------------------------------------------------- 卡片

/** 横排货架卡（大封面，宽 116dp）。 */
@Composable
fun StoreShelfCard(
    theme: StoreTheme,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .width(116.dp)
            .clip(RoundedCornerShape(XcRadius.lg))
            .clickable(onClick = onOpen),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .clip(RoundedCornerShape(XcRadius.lg))
                .background(Xc.surfaceMuted),
        ) {
            RemotePreview(
                url = theme.coverUrl.takeIf { it.isNotEmpty() },
                contentDescription = theme.name,
                modifier = Modifier.fillMaxSize(),
                placeholder = Xc.surfaceMuted,
            )
            if (theme.installed || theme.updatable) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                0.62f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.68f),
                            )
                        )
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = if (theme.updatable) {
                            stringResource(R.string.themes_updatable)
                        } else {
                            stringResource(R.string.themes_installed)
                        },
                        fontSize = Xc.type.nav,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        maxLines = 1,
                    )
                }
            }
        }
        Text(
            text = theme.name,
            fontSize = Xc.type.sub,
            fontWeight = FontWeight.SemiBold,
            color = Xc.colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
        )
        Text(
            text = themeShelfSubtitle(theme),
            fontSize = Xc.type.nav,
            color = Xc.colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 1.dp, start = 2.dp, end = 2.dp),
        )
    }
}

/**
 * 网格卡（上图下字）—— 小米商店的主卡片。
 *
 * 封面右上角是收藏开关（不用滚进详情才能收藏），左上角是状态角标；
 * 下载中整块盖进度环，底部那一行是「作者 · 下载量 + 动作药丸」。
 */
@Composable
fun StoreThemeCard(
    theme: StoreTheme,
    downloadState: StoreDownloadState?,
    isFavorite: Boolean,
    onOpen: () -> Unit,
    onAction: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val running = downloadState as? StoreDownloadState.Running
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .clip(RoundedCornerShape(XcRadius.lg))
                .background(Xc.surfaceMuted),
        ) {
            RemotePreview(
                url = theme.coverUrl.takeIf { it.isNotEmpty() },
                contentDescription = theme.name,
                modifier = Modifier.fillMaxSize(),
                placeholder = Xc.surfaceMuted,
            )
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp),
            ) {
                when {
                    theme.updatable -> StoreBadge(
                        text = stringResource(R.string.themes_updatable),
                        background = Xc.colors.warningTint,
                        contentColor = Xc.colors.onWarningTint,
                    )

                    theme.installed -> StoreBadge(
                        text = stringResource(R.string.themes_installed),
                        background = Xc.colors.successTint,
                        contentColor = Xc.colors.onSuccessTint,
                    )

                    else -> StoreBadge(
                        // 有价签的主题不冒充"免费"：索引给了 priceCents 就照实显示。
                        text = if (theme.isFree) {
                            stringResource(R.string.store_badge_free)
                        } else {
                            priceText(theme.priceCents)
                        },
                        background = if (theme.isFree) {
                            Color.Black.copy(alpha = 0.42f)
                        } else {
                            Xc.colors.accent
                        },
                        contentColor = Color.White,
                    )
                }
            }
            if (running == null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp)
                        .size(26.dp)
                        .clip(Xc.shapes.pill)
                        .background(Color.Black.copy(alpha = 0.32f))
                        .clickable(onClick = onToggleFavorite),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isFavorite) {
                            Icons.Rounded.Bookmark
                        } else {
                            Icons.Rounded.BookmarkBorder
                        },
                        contentDescription = stringResource(
                            if (isFavorite) R.string.store_action_saved else R.string.store_action_save
                        ),
                        tint = Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            if (running != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.46f)),
                    contentAlignment = Alignment.Center,
                ) {
                    StoreProgressRing(progress = running.percent, diameter = 46.dp)
                }
            }
        }
        Text(
            text = theme.name,
            fontSize = Xc.type.sub,
            fontWeight = FontWeight.SemiBold,
            color = Xc.colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 7.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = theme.author.ifEmpty { formatDate(theme.updatedAt) },
                fontSize = Xc.type.nav,
                color = Xc.colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (theme.downloads > 0) {
                Text(
                    text = formatCount(theme.downloads),
                    fontSize = Xc.type.nav,
                    color = Xc.colors.textMuted,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                theme.tags.firstOrNull()?.let { tag -> StoreTagPill(tag) }
            }
            StoreActionChip(theme = theme, downloadState = downloadState, onAction = onAction)
        }
    }
}

/** 卡片底部的动作药丸：下载 / 更新 / 应用 / 取消 / 重试（小米的浅强调色小按钮）。 */
@Composable
fun StoreActionChip(
    theme: StoreTheme,
    downloadState: StoreDownloadState?,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var icon: ImageVector? = null
    val label = when (downloadState) {
        is StoreDownloadState.Running -> "${downloadState.percent}%"
        is StoreDownloadState.Queued -> stringResource(R.string.store_download_queued)
        is StoreDownloadState.Failed, is StoreDownloadState.Cancelled ->
            stringResource(R.string.store_action_retry)

        else -> when {
            theme.installed && !theme.updatable -> stringResource(R.string.themes_apply)
            theme.updatable -> {
                icon = Icons.Rounded.GetApp
                stringResource(R.string.store_action_update)
            }

            else -> {
                icon = Icons.Rounded.GetApp
                stringResource(R.string.themes_download)
            }
        }
    }
    Row(
        modifier = modifier
            .height(26.dp)
            .clip(Xc.shapes.pill)
            .background(Xc.colors.accentSoft)
            .clickable(onClick = onAction)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        val current = icon
        if (current != null) {
            Icon(
                imageVector = current,
                contentDescription = null,
                tint = Xc.colors.accent,
                modifier = Modifier.size(11.dp),
            )
        }
        Text(
            text = label,
            fontSize = Xc.type.nav,
            fontWeight = FontWeight.Medium,
            color = Xc.colors.accent,
            maxLines = 1,
        )
    }
}

/** 榜单一行：大号名次 + 封面缩略图 + 标题/作者/下载量 + 右侧状态。 */
@Composable
fun StoreRankRow(
    rank: Int,
    theme: StoreTheme,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val top = rank <= 3
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.width(34.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = rank.toString(),
                fontSize = if (top) 26.sp else 18.sp,
                fontWeight = if (top) FontWeight.Bold else FontWeight.Medium,
                color = if (top) Xc.colors.accent else Xc.colors.textMuted,
                maxLines = 1,
            )
        }
        Box(
            modifier = Modifier
                .size(width = 52.dp, height = 68.dp)
                .clip(RoundedCornerShape(XcRadius.banner))
                .background(Xc.surfaceMuted),
        ) {
            RemotePreview(
                url = theme.coverUrl.takeIf { it.isNotEmpty() },
                contentDescription = theme.name,
                modifier = Modifier.fillMaxSize(),
                placeholder = Xc.surfaceMuted,
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp),
        ) {
            Text(
                text = theme.name,
                fontSize = Xc.type.body,
                fontWeight = FontWeight.SemiBold,
                color = Xc.colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(
                    theme.author.takeIf { it.isNotEmpty() },
                    if (theme.downloads > 0) {
                        stringResource(R.string.store_downloads_count, formatCount(theme.downloads))
                    } else {
                        null
                    },
                ).joinToString(" · "),
                fontSize = Xc.type.nav,
                color = Xc.colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
            Row(
                modifier = Modifier.padding(top = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (theme.rating > 0f) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = Xc.colors.warning,
                            modifier = Modifier.size(11.dp),
                        )
                        Text(
                            text = String.format(java.util.Locale.US, "%.1f", theme.rating),
                            fontSize = Xc.type.nav,
                            color = Xc.colors.textSecondary,
                        )
                    }
                }
                if (theme.updatable) {
                    StoreBadge(
                        text = stringResource(R.string.themes_updatable),
                        background = Xc.colors.warningTint,
                        contentColor = Xc.colors.onWarningTint,
                    )
                } else if (theme.installed) {
                    StoreBadge(
                        text = stringResource(R.string.themes_installed),
                        background = Xc.colors.successTint,
                        contentColor = Xc.colors.onSuccessTint,
                    )
                }
            }
        }
    }
}

// --------------------------------------------------------------------------- 反馈态

/** 圆形进度（下载中盖在封面中央）。 */
@Composable
fun StoreProgressRing(
    progress: Int,
    diameter: Dp = 44.dp,
    ringColor: Color = Color.White,
    trackColor: Color = Color.White.copy(alpha = 0.28f),
    labelColor: Color = Color.White,
) {
    val clamped = progress.coerceIn(0, 100)
    Box(modifier = Modifier.size(diameter), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = size.minDimension * 0.10f
            val inset = stroke / 2f
            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = Size(size.width - stroke, size.height - stroke),
                style = Stroke(width = stroke),
            )
            drawArc(
                color = ringColor,
                startAngle = -90f,
                sweepAngle = 360f * clamped / 100f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = Size(size.width - stroke, size.height - stroke),
                style = Stroke(width = stroke),
            )
        }
        Text(
            text = "$clamped%",
            fontSize = Xc.type.nav,
            fontWeight = FontWeight.Medium,
            color = labelColor,
        )
    }
}

/** 细进度条（列表里用）。 */
@Composable
fun StoreProgressBar(progress: Int, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(Xc.shapes.pill)
            .background(Xc.surfaceMuted),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(progress.coerceIn(0, 100) / 100f)
                .height(4.dp)
                .clip(Xc.shapes.pill)
                .background(Xc.colors.accent),
        )
    }
}

/** 骨架屏块：横向扫光的灰条。 */
@Composable
fun StoreSkeletonBlock(
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = Xc.shapes.md,
) {
    // §九：减少动态效果时不扫光（无限动画不受系统 durationScale 管辖）。
    val skeletonReduced = me.weishu.kernelsu.ui.design.token.LocalXcReducedMotion.current
    val shift: Float
    if (skeletonReduced) {
        shift = 0.5f
    } else {
        val transition = rememberInfiniteTransition(label = "store-skeleton")
        shift = transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1300, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "store-skeleton-shift",
        ).value
    }
    val base = Xc.surfaceMuted
    val highlight = Xc.colors.surface
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(base, highlight, base),
                    start = Offset(shift * 900f - 300f, 0f),
                    end = Offset(shift * 900f, 260f),
                )
            ),
    )
}

/** 商店骨架屏：两列卡片占位（首屏/刷新时用，比转圈更像"正在长出来"）。 */
@Composable
fun StoreSkeletonGrid(rows: Int = 3) {
    Column(modifier = Modifier.fillMaxWidth()) {
        repeat(rows) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                repeat(2) {
                    Column(modifier = Modifier.weight(1f)) {
                        StoreSkeletonBlock(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(3f / 4f),
                            shape = RoundedCornerShape(XcRadius.lg),
                        )
                        Spacer(Modifier.height(8.dp))
                        StoreSkeletonBlock(
                            modifier = Modifier
                                .fillMaxWidth(0.7f)
                                .height(12.dp),
                            shape = Xc.shapes.xs,
                        )
                        Spacer(Modifier.height(6.dp))
                        StoreSkeletonBlock(
                            modifier = Modifier
                                .fillMaxWidth(0.45f)
                                .height(10.dp),
                            shape = Xc.shapes.xs,
                        )
                    }
                }
            }
        }
    }
}

/** 空态（图标 + 一句话 + 可选动作）。 */
@Composable
fun StoreEmptyState(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 44.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(Xc.shapes.pill)
                .background(Xc.surfaceMuted),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null,
                tint = Xc.colors.textMuted,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = title,
            fontSize = Xc.type.body,
            fontWeight = FontWeight.Medium,
            color = Xc.colors.textSecondary,
            textAlign = TextAlign.Center,
        )
        if (subtitle != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                fontSize = Xc.type.caption,
                color = Xc.colors.textMuted,
                textAlign = TextAlign.Center,
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            StoreActionButton(
                label = actionLabel,
                primary = true,
                enabled = true,
                onClick = onAction,
            )
        }
    }
}

/** 错误态（错误图标 + 文案 + 重试）。 */
@Composable
fun StoreErrorState(
    title: String,
    detail: String?,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 44.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(Xc.shapes.pill)
                .background(Xc.colors.dangerTint),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = Xc.colors.onDangerTint,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = title,
            fontSize = Xc.type.body,
            fontWeight = FontWeight.Medium,
            color = Xc.colors.textSecondary,
            textAlign = TextAlign.Center,
        )
        if (!detail.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = detail,
                fontSize = Xc.type.caption,
                color = Xc.colors.textMuted,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier
                .height(36.dp)
                .clip(Xc.shapes.pill)
                .background(Xc.surfaceMuted)
                .clickable(onClick = onAction)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = null,
                tint = Xc.colors.textSecondary,
                modifier = Modifier.size(14.dp),
            )
            Text(text = actionLabel, fontSize = Xc.type.sub, color = Xc.colors.textSecondary)
        }
    }
}

/** 详情/列表里的一行元信息（左标签右值）。 */
@Composable
fun StoreMetaRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = Xc.type.caption,
            color = Xc.colors.textMuted,
            modifier = Modifier.width(88.dp),
        )
        Text(
            text = value,
            fontSize = Xc.type.caption,
            color = Xc.colors.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 收藏按钮（详情页底部栏用，图标在上文字在下）。 */
@Composable
fun StoreFavoriteButton(
    isFavorite: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tint = if (isFavorite) Xc.colors.accent else Xc.colors.textSecondary
    Column(
        modifier = modifier
            .clip(Xc.shapes.md)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = if (isFavorite) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = stringResource(
                if (isFavorite) R.string.store_action_saved else R.string.store_action_save
            ),
            fontSize = Xc.type.nav,
            color = tint,
            maxLines = 1,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * 主按钮（下载/应用）。
 *
 * [primary] = false 时是次要按钮（取消/已安装）；[progress] 不为空时按钮内画一条
 * 进度填充（小米那种"按钮本身就是进度条"）。
 */
@Composable
fun StoreActionButton(
    label: String,
    primary: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    height: Dp = 38.dp,
    progress: Int? = null,
) {
    val contentColor = when {
        !enabled -> Xc.colors.textMuted
        primary -> Xc.colors.onAccent
        else -> Xc.colors.textSecondary
    }
    Box(
        modifier = modifier
            .height(height)
            .clip(Xc.shapes.pill)
            .background(
                when {
                    primary && enabled -> Xc.colors.accent
                    primary -> Xc.colors.accent.copy(alpha = 0.45f)
                    else -> Xc.surfaceMuted
                }
            )
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        if (progress != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress.coerceIn(0, 100) / 100f)
                    .fillMaxHeight()
                    .background(Color.White.copy(alpha = 0.20f)),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(5.dp))
            }
            Text(
                text = label,
                fontSize = Xc.type.sub,
                fontWeight = FontWeight.SemiBold,
                color = contentColor,
                maxLines = 1,
            )
        }
    }
}

// --------------------------------------------------------------------------- 纯函数

/** 价格展示：0 = 免费，其余按「分 → 元」显示（索引里就是分，避免浮点误差）。 */
fun priceText(priceCents: Int): String = if (priceCents <= 0) {
    ""
} else {
    val yuan = priceCents / 100
    val cents = priceCents % 100
    if (cents == 0) "¥$yuan" else "¥$yuan.${cents.toString().padStart(2, '0')}"
}

/** 下载量/评分人数的短写：1234 → 1.2k，1200000 → 1.2m。 */
fun formatCount(value: Long): String = when {
    value >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fm", value / 1_000_000.0)
    value >= 1_000 -> String.format(java.util.Locale.US, "%.1fk", value / 1_000.0)
    else -> value.toString()
}

/** 字节数 → 人类可读（卡片空间小，保留 1 位小数）。 */
fun formatBytes(bytes: Long): String = when {
    bytes <= 0L -> ""
    bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

/** 索引里的时间串 → 只留日期（详情页「更新于」用）。 */
fun formatDate(raw: String): String = raw.take(10)

/** 货架卡的第二行：作者优先，没有就退到大小/日期。 */
fun themeShelfSubtitle(theme: StoreTheme): String = when {
    theme.author.isNotEmpty() -> theme.author
    theme.size > 0L -> formatBytes(theme.size)
    else -> formatDate(theme.updatedAt)
}

/** 主题的三个令牌色，给卡片色板用。 */
fun StoreTheme.swatchColors(): List<Color> = buildList {
    me.weishu.kernelsu.data.theme.ThemeCodec.parseColor(accentHex)?.let { add(Color(it)) }
    me.weishu.kernelsu.data.theme.ThemeCodec.parseColor(backdropDarkHex)?.let { add(Color(it)) }
    me.weishu.kernelsu.data.theme.ThemeCodec.parseColor(backdropLightHex)?.let { add(Color(it)) }
}

/** 元素 id → 本地化文案（分类页 chips / 详情页「包含」）。 */
@Composable
fun elementLabel(element: String): String = when (element) {
    Element.COLORS -> stringResource(R.string.themes_category_colors)
    Element.MODE_BADGE -> stringResource(R.string.themes_category_mode_badge)
    Element.WALLPAPER -> stringResource(R.string.store_element_wallpaper)
    Element.FONT -> stringResource(R.string.store_element_font)
    else -> element
}

/** 分类 id → 本地化文案。 */
@Composable
fun categoryLabel(category: String): String = when (category) {
    StoreTheme.CATEGORY_THEME -> stringResource(R.string.store_category_theme)
    StoreTheme.CATEGORY_COLORS -> stringResource(R.string.themes_category_colors)
    StoreTheme.CATEGORY_BADGE -> stringResource(R.string.themes_category_mode_badge)
    StoreTheme.CATEGORY_FONT -> stringResource(R.string.store_element_font)
    StoreTheme.CATEGORY_WALLPAPER -> stringResource(R.string.store_element_wallpaper)
    else -> category
}

/** 下载状态 → 一句话（下载管理页）。 */
@Composable
fun downloadStateLabel(download: StoreDownloadState?): String = when (download) {
    null -> ""
    is StoreDownloadState.Queued -> stringResource(R.string.store_download_queued)
    is StoreDownloadState.Running -> stringResource(R.string.themes_downloading, download.percent)
    is StoreDownloadState.Installed -> stringResource(R.string.themes_installed)
    is StoreDownloadState.Failed -> stringResource(R.string.store_download_failed)
    is StoreDownloadState.Cancelled -> stringResource(R.string.store_download_cancelled)
}

/** 失败码 → 主文案（数据层只给码，这里才翻译）。 */
@Composable
fun storeErrorTitle(code: String?): String = when (code) {
    me.weishu.kernelsu.data.theme.StoreFailure.CODE_NO_NETWORK ->
        stringResource(R.string.store_error_no_network)

    me.weishu.kernelsu.data.theme.StoreFailure.CODE_UNREACHABLE ->
        stringResource(R.string.store_error_unreachable)

    me.weishu.kernelsu.data.theme.StoreFailure.CODE_PARSE ->
        stringResource(R.string.store_error_parse)

    me.weishu.kernelsu.data.theme.StoreFailure.CODE_CACHE ->
        stringResource(R.string.store_error_cache)

    else -> stringResource(R.string.store_error_unknown)
}

/** 时间戳 → `MM-dd HH:mm`（列表/页脚里只展示到分钟）。 */
fun formatEpoch(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    return java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date(epochMs))
}

/** 提示条上用的"已安装数量"（首页/我的都可能显示）。 */
@Composable
fun installedCountLabel(count: Int): String = stringResource(R.string.store_installed_count, count)
