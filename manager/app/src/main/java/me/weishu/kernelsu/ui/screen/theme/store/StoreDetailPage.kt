package me.weishu.kernelsu.ui.screen.theme.store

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.GetApp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import me.weishu.kernelsu.R
import me.weishu.kernelsu.data.theme.StoreDownloadState
import me.weishu.kernelsu.data.theme.StoreTheme
import me.weishu.kernelsu.ui.component.RemotePreview
import me.weishu.kernelsu.ui.component.dialog.XDialog
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.design.token.XcRadius
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back

/**
 * 详情页（**整页沉浸**，对齐小米主题商店的主题详情）：
 *
 * 顶图满宽横滑（图上浮返回/收藏、右下角页码）→ 缩略图条 → 标题/作者/三项数据 →
 * 元信息卡 → 标签 → 介绍/更新说明 → 相关推荐，底部固定「收藏 + 大号 CTA」栏。
 *
 * 为什么是整页而不是弹窗：详情里要放多图、标签、相关推荐和两段长文本，
 * 弹窗在手机上会被键盘/手势区挤成一条缝；小米的详情也是整页。
 */
@Composable
fun StoreDetailPage(state: StoreState, actions: StoreActions, themeId: String) {
    val theme = state.catalog.byId(themeId)
    if (theme == null) {
        StoreEmptyState(
            title = stringResource(R.string.store_detail_missing),
            actionLabel = stringResource(R.string.store_retry),
            onAction = actions.refresh,
            modifier = Modifier.fillMaxSize(),
        )
        return
    }
    var expanded by rememberSaveable(theme.themeId) { mutableStateOf(false) }
    var previewAt by remember(theme.themeId) { mutableStateOf<Int?>(null) }
    val images = remember(theme.themeId) { theme.allImages }
    val download = state.downloads[theme.themeId]
    val isFavorite = state.favorites.contains(theme.themeId)
    val isCurrent = state.currentThemeId == theme.themeId
    val pagerState = rememberPagerState(pageCount = { images.size.coerceAtLeast(1) })
    val scope = rememberCoroutineScope()

    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            item(key = "hero") {
                DetailHero(
                    theme = theme,
                    images = images,
                    pagerState = pagerState,
                    isFavorite = isFavorite,
                    onBack = actions.back,
                    onToggleFavorite = { actions.toggleFavorite(theme.themeId) },
                    onOpenPreview = { index -> previewAt = index },
                )
            }
            if (images.size > 1) {
                item(key = "thumbs") {
                    DetailThumbs(
                        images = images,
                        selected = pagerState.currentPage,
                        onSelect = { index ->
                            scope.launch { pagerState.animateScrollToPage(index) }
                        },
                    )
                }
            }
            item(key = "head") { DetailHeader(theme = theme) }
            item(key = "stats") { DetailStats(theme = theme) }
            item(key = "meta") { DetailMeta(theme = theme) }
            if (theme.tags.isNotEmpty()) {
                item(key = "tags") { DetailTags(tags = theme.tags, actions = actions) }
            }
            if (theme.summary.isNotEmpty() || theme.description.isNotEmpty()) {
                item(key = "about") {
                    DetailText(
                        title = stringResource(R.string.store_detail_about),
                        body = theme.description.ifEmpty { theme.summary },
                        expanded = expanded,
                        onToggle = { expanded = !expanded },
                    )
                }
            }
            if (theme.changelog.isNotEmpty()) {
                item(key = "changelog") {
                    DetailText(
                        title = stringResource(R.string.store_detail_changelog),
                        body = theme.changelog,
                        expanded = true,
                        onToggle = null,
                    )
                }
            }
            val related = state.related(theme)
            if (related.isNotEmpty()) {
                item(key = "related-title") {
                    StoreSectionHeader(title = stringResource(R.string.store_detail_related))
                }
                item(key = "related-shelf") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        itemsIndexed(related, key = { _, item -> "rel-${item.themeId}" }) { _, item ->
                            StoreShelfCard(
                                theme = item,
                                onOpen = { actions.open(StoreRoute.Detail(item.themeId)) },
                            )
                        }
                    }
                }
            }
            item(key = "meta-footer") {
                Text(
                    text = stringResource(R.string.store_detail_checksum, theme.sha256.take(16)),
                    fontSize = Xc.type.nav,
                    color = Xc.colors.textMuted,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
        DetailActionBar(
            theme = theme,
            download = download,
            isFavorite = isFavorite,
            isCurrent = isCurrent,
            busy = state.busy,
            actions = actions,
        )
    }

    val index = previewAt
    if (index != null && images.isNotEmpty()) {
        XDialog(show = true, onDismissRequest = { previewAt = null }, maxWidth = 560.dp) {
            val previewPager = rememberPagerState(initialPage = index.coerceIn(0, images.lastIndex)) {
                images.size
            }
            HorizontalPager(state = previewPager, modifier = Modifier.fillMaxWidth()) { page ->
                RemotePreview(
                    url = images[page],
                    contentDescription = theme.name,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(3f / 4f)
                        .clip(RoundedCornerShape(XcRadius.lg)),
                    placeholder = Xc.surfaceMuted,
                )
            }
            Text(
                text = stringResource(
                    R.string.store_preview_position,
                    previewPager.currentPage + 1,
                    images.size,
                ),
                fontSize = Xc.type.nav,
                color = Xc.colors.textMuted,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
        }
    }
}

/** 顶部大图：满宽、多图横滑、图上浮返回/收藏、右下角页码。 */
@Composable
private fun DetailHero(
    theme: StoreTheme,
    images: List<String>,
    pagerState: PagerState,
    isFavorite: Boolean,
    onBack: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenPreview: (Int) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .background(Xc.surfaceMuted),
    ) {
        if (images.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(Xc.colors.accentSoft, Xc.surfaceMuted)
                        )
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = theme.name,
                    fontSize = Xc.type.h1,
                    fontWeight = FontWeight.Bold,
                    color = Xc.colors.textSecondary,
                )
            }
        } else {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                RemotePreview(
                    url = images[page],
                    contentDescription = theme.name,
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable { onOpenPreview(page) },
                    placeholder = Xc.surfaceMuted,
                )
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(110.dp)
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.52f),
                    )
                ),
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(12.dp)
                .size(34.dp)
                .clip(Xc.shapes.pill)
                .background(Color.Black.copy(alpha = 0.34f))
                .clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = MiuixIcons.Back,
                contentDescription = stringResource(R.string.themes_title),
                tint = Color.White,
                modifier = Modifier.size(17.dp),
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp)
                .size(34.dp)
                .clip(Xc.shapes.pill)
                .background(Color.Black.copy(alpha = 0.34f))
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
                tint = if (isFavorite) Xc.colors.warning else Color.White,
                modifier = Modifier.size(17.dp),
            )
        }
        if (images.size > 1) {
            Text(
                text = "${pagerState.currentPage + 1} / ${images.size}",
                fontSize = Xc.type.nav,
                color = Color.White,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 14.dp, bottom = 12.dp)
                    .clip(Xc.shapes.pill)
                    .background(Color.Black.copy(alpha = 0.38f))
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            )
        }
    }
}

/** 缩略图条：当前页有一圈强调色描边，点一下把大图滚过去。 */
@Composable
private fun DetailThumbs(
    images: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(images, key = { index, url -> "$index:$url" }) { index, url ->
            val active = index == selected
            Box(
                modifier = Modifier
                    .size(width = 46.dp, height = 60.dp)
                    .clip(RoundedCornerShape(XcRadius.sm))
                    .then(
                        if (active) {
                            Modifier.border(2.dp, Xc.colors.accent, RoundedCornerShape(XcRadius.sm))
                        } else {
                            Modifier
                        }
                    )
                    .clickable { onSelect(index) },
            ) {
                RemotePreview(
                    url = url,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    placeholder = Xc.surfaceMuted,
                )
            }
        }
    }
}

/** 标题 + 状态角标 + 作者头像行。 */
@Composable
private fun DetailHeader(theme: StoreTheme) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = theme.name,
                fontSize = Xc.type.h1,
                fontWeight = FontWeight.Bold,
                color = Xc.colors.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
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

                theme.isFree -> StoreBadge(
                    text = stringResource(R.string.store_badge_free),
                    background = Xc.colors.accentSoft,
                    contentColor = Xc.colors.accent,
                )

                else -> StoreBadge(
                    text = priceText(theme.priceCents),
                    background = Xc.colors.accent,
                    contentColor = Xc.colors.onAccent,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val initial = theme.author.trim().take(1).uppercase().ifEmpty { "X" }
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(Xc.colors.accentSoft),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = initial,
                    fontSize = Xc.type.nav,
                    fontWeight = FontWeight.SemiBold,
                    color = Xc.colors.accent,
                )
            }
            Text(
                text = if (theme.author.isNotEmpty()) {
                    stringResource(R.string.themes_by, theme.author)
                } else {
                    stringResource(R.string.store_source_builtin)
                },
                fontSize = Xc.type.caption,
                color = Xc.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 6.dp),
            )
            if (theme.updatedAt.isNotEmpty()) {
                Text(
                    text = formatDate(theme.updatedAt),
                    fontSize = Xc.type.caption,
                    color = Xc.colors.textMuted,
                )
            }
        }
    }
}

/** 三项数据卡：下载 / 评分 / 大小（数字大、标签小，小米详情页那一排）。 */
@Composable
private fun DetailStats(theme: StoreTheme) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(XcRadius.lg))
            .background(Xc.surfaceMuted)
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatCell(
            value = if (theme.downloads > 0) formatCount(theme.downloads) else "—",
            label = stringResource(R.string.store_stat_downloads),
            modifier = Modifier.weight(1f),
        )
        StatCell(
            value = if (theme.rating > 0f) {
                String.format(java.util.Locale.US, "%.1f", theme.rating)
            } else {
                "—"
            },
            label = stringResource(R.string.store_stat_rating),
            modifier = Modifier.weight(1f),
        )
        StatCell(
            value = formatBytes(theme.size).ifEmpty { "—" },
            label = stringResource(R.string.store_detail_size),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun StatCell(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            fontSize = Xc.type.body,
            fontWeight = FontWeight.Bold,
            color = Xc.colors.text,
            maxLines = 1,
        )
        Text(
            text = label,
            fontSize = Xc.type.nav,
            color = Xc.colors.textMuted,
            maxLines = 1,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** 元信息卡：版本 / 大小 / 更新时间 / 包含元素 / 最低管理器版本。 */
@Composable
private fun DetailMeta(theme: StoreTheme) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(XcRadius.lg))
            .background(Xc.surfaceMuted)
            .padding(horizontal = 14.dp, vertical = 9.dp),
    ) {
        if (theme.version.isNotEmpty()) {
            StoreMetaRow(
                label = stringResource(R.string.store_detail_version),
                value = theme.version,
            )
        }
        val size = formatBytes(theme.size)
        if (size.isNotEmpty()) {
            StoreMetaRow(label = stringResource(R.string.store_detail_size), value = size)
        }
        if (theme.updatedAt.isNotEmpty()) {
            StoreMetaRow(
                label = stringResource(R.string.store_detail_updated),
                value = formatDate(theme.updatedAt),
            )
        }
        val elements = theme.effectiveElements.map { elementLabel(it) }
        if (elements.isNotEmpty()) {
            StoreMetaRow(
                label = stringResource(R.string.store_detail_elements),
                value = elements.joinToString(" · "),
            )
        }
        if (theme.minManagerVersion > 0) {
            StoreMetaRow(
                label = stringResource(R.string.store_detail_requires),
                value = theme.minManagerVersion.toString(),
            )
        }
        if (theme.ratingCount > 0) {
            StoreMetaRow(
                label = stringResource(R.string.store_stat_rating),
                value = stringResource(R.string.store_rating_count, theme.ratingCount),
            )
        }
    }
}

/** 标签行：点一个标签 → 分类页按该标签筛。 */
@Composable
private fun DetailTags(tags: List<String>, actions: StoreActions) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(tags, key = { _, tag -> tag }) { _, tag ->
            StoreTagPill(
                text = tag,
                onClick = {
                    actions.setTag(tag)
                    actions.open(StoreRoute.Browse)
                },
                modifier = Modifier.padding(vertical = 2.dp),
            )
        }
    }
}

/** 可展开的长文本（介绍/更新说明）。 */
@Composable
private fun DetailText(
    title: String,
    body: String,
    expanded: Boolean,
    onToggle: (() -> Unit)?,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            text = title,
            fontSize = Xc.type.body,
            fontWeight = FontWeight.Bold,
            color = Xc.colors.text,
        )
        Text(
            text = body,
            fontSize = Xc.type.sub,
            color = Xc.colors.textSecondary,
            maxLines = if (expanded) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 5.dp),
        )
        if (onToggle != null) {
            Text(
                text = stringResource(
                    if (expanded) R.string.store_detail_collapse else R.string.store_detail_expand
                ),
                fontSize = Xc.type.caption,
                color = Xc.colors.accent,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .clip(Xc.shapes.pill)
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }
}

/**
 * 底部操作栏：收藏 + 大号 CTA（下载/更新/应用/取消/重试，下载中按钮本身就是进度条）。
 *
 * 详情页是沉浸页（没有商店底栏），底部手势区由这条 bar 自己吃 navigationBarsPadding：
 * 放在 background 之后、padding 之前，底色才能铺到手势区下面。
 */
@Composable
private fun DetailActionBar(
    theme: StoreTheme,
    download: StoreDownloadState?,
    isFavorite: Boolean,
    isCurrent: Boolean,
    busy: Boolean,
    actions: StoreActions,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Xc.surface)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StoreFavoriteButton(
            isFavorite = isFavorite,
            onClick = { actions.toggleFavorite(theme.themeId) },
        )
        Spacer(Modifier.width(12.dp))
        val cta = Modifier.weight(1f)
        when (download) {
            is StoreDownloadState.Running -> StoreActionButton(
                label = stringResource(R.string.themes_downloading, download.percent),
                primary = true,
                enabled = true,
                onClick = { actions.cancelDownload(theme.themeId) },
                modifier = cta,
                height = 46.dp,
                progress = download.percent,
            )

            is StoreDownloadState.Queued -> StoreActionButton(
                label = stringResource(R.string.store_download_queued),
                primary = true,
                enabled = true,
                onClick = { actions.cancelDownload(theme.themeId) },
                modifier = cta,
                height = 46.dp,
                progress = 0,
            )

            is StoreDownloadState.Failed, is StoreDownloadState.Cancelled -> StoreActionButton(
                label = stringResource(R.string.store_action_retry),
                primary = true,
                enabled = true,
                icon = Icons.Rounded.GetApp,
                onClick = { actions.retryDownload(theme) },
                modifier = cta,
                height = 46.dp,
            )

            else -> when {
                isCurrent -> StoreActionButton(
                    label = stringResource(R.string.store_action_in_use),
                    primary = false,
                    enabled = false,
                    onClick = {},
                    modifier = cta,
                    height = 46.dp,
                )

                theme.installed && !theme.updatable -> StoreActionButton(
                    label = stringResource(R.string.themes_apply),
                    primary = true,
                    enabled = !busy,
                    onClick = { actions.applyTheme(theme.themeId) },
                    modifier = cta,
                    height = 46.dp,
                )

                else -> StoreActionButton(
                    label = if (theme.updatable) {
                        stringResource(R.string.store_action_update)
                    } else {
                        stringResource(R.string.themes_download)
                    },
                    primary = true,
                    enabled = !busy,
                    icon = Icons.Rounded.GetApp,
                    onClick = { actions.download(theme) },
                    modifier = cta,
                    height = 46.dp,
                )
            }
        }
    }
}
