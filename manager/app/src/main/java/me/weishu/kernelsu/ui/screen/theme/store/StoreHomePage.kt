package me.weishu.kernelsu.ui.screen.theme.store

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.data.theme.StoreDownloadState
import me.weishu.kernelsu.data.theme.StoreTheme
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.design.token.XcRadius
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop

/**
 * 推荐页（商店首页）—— 对齐小米/HyperOS 主题商店的推荐页：
 *
 * 精选轮播（图内页点）→ 金刚区（分类圆标）→ 运营分区横排货架 → 热门榜单 Top3 →
 * 双列瀑布卡片 → 页脚（数据源/更新时间）。
 *
 * 所有分区都来自索引本身：索引没写 sections 就不硬造，榜单只用真实下载量，
 * 页脚把数据源与上次更新时间摊开（商店的"透明度"）。
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun StoreHomePage(
    state: StoreState,
    actions: StoreActions,
    backdrop: LayerBackdrop?,
) {
    when {
        state.isEmptyCatalog && state.loading -> StoreHomeSkeleton()

        state.isEmptyCatalog && state.errorCode != null -> StoreErrorState(
            title = storeErrorTitle(state.errorCode),
            detail = state.errorDetail,
            actionLabel = stringResource(R.string.store_retry),
            onAction = actions.refresh,
            modifier = Modifier.fillMaxSize(),
        )

        state.isEmptyCatalog -> StoreEmptyState(
            title = stringResource(R.string.store_empty_catalog),
            subtitle = stringResource(R.string.store_empty_catalog_hint),
            actionLabel = stringResource(R.string.store_retry),
            onAction = actions.refresh,
            modifier = Modifier.fillMaxSize(),
        )

        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            item(key = "banners", contentType = "banners") {
                StoreBannerCarousel(
                    banners = state.banners,
                    onOpenTheme = { id -> actions.open(StoreRoute.Detail(id)) },
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            item(key = "shortcuts", contentType = "shortcuts") {
                StoreShortcutRow(entries = homeShortcuts(state = state, actions = actions))
            }

            if (state.fromCache || state.errorCode != null) {
                item(key = "status", contentType = "status") {
                    StoreStatusBar(state = state, onRetry = actions.refresh)
                }
            }

            val sections = state.sections
            sections.forEach { (section, themes) ->
                item(key = "section-${section.id}", contentType = "section-header") {
                    StoreSectionHeader(
                        title = section.title,
                        actionLabel = stringResource(R.string.store_more),
                        onAction = { actions.open(StoreRoute.Browse) },
                    )
                }
                item(key = "section-shelf-${section.id}", contentType = "section-shelf") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(top = 2.dp, bottom = 2.dp),
                    ) {
                        itemsIndexed(themes, key = { _, theme -> theme.themeId }) { _, theme ->
                            StoreShelfCard(
                                theme = theme,
                                onOpen = { actions.open(StoreRoute.Detail(theme.themeId)) },
                            )
                        }
                    }
                }
            }

            val topThree = state.rank(RankBoard.HOT).take(3)
            if (topThree.isNotEmpty()) {
                item(key = "rank-strip", contentType = "rank") {
                    Column {
                        StoreSectionHeader(
                            title = stringResource(R.string.store_home_rank),
                            actionLabel = stringResource(R.string.store_view_all),
                            onAction = { actions.open(StoreRoute.Rank) },
                        )
                        topThree.forEachIndexed { index, theme ->
                            StoreRankRow(
                                rank = index + 1,
                                theme = theme,
                                onOpen = { actions.open(StoreRoute.Detail(theme.themeId)) },
                            )
                        }
                    }
                }
            }

            item(key = "recommend-header", contentType = "header") {
                StoreSectionHeader(title = stringResource(R.string.store_section_recommend))
            }

            val recommended = state.recommended
            itemsIndexed(
                recommended.chunked(2),
                key = { _, row -> "recommend-${row.first().themeId}" },
                contentType = { _, _ -> "grid-row" },
            ) { _, row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    row.forEach { theme ->
                        StoreThemeCard(
                            theme = theme,
                            downloadState = state.downloads[theme.themeId],
                            isFavorite = state.favorites.contains(theme.themeId),
                            onOpen = { actions.open(StoreRoute.Detail(theme.themeId)) },
                            onAction = { quickAction(theme, state, actions) },
                            onToggleFavorite = { actions.toggleFavorite(theme.themeId) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }

            item(key = "footer", contentType = "footer") {
                StoreFooter(state = state, onRefresh = actions.refresh)
            }
        }
    }
}

/** 云同步/离线/刷新失败时的细提示条（有内容可画时才出现，不抢主内容）。 */
@Composable
private fun StoreStatusBar(state: StoreState, onRetry: () -> Unit) {
    val stamp = formatEpoch(state.fetchedAt)
    val text = when {
        state.errorCode != null -> storeErrorTitle(state.errorCode)
        state.fromCache -> if (stamp.isEmpty()) {
            stringResource(R.string.themes_offline)
        } else {
            stringResource(R.string.store_offline_notice, stamp)
        }

        else -> return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(XcRadius.md))
            .background(Xc.colors.warningTint)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Info,
            contentDescription = null,
            tint = Xc.colors.onWarningTint,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = text,
            fontSize = 12.sp,
            color = Xc.colors.onWarningTint,
            maxLines = 1,
            modifier = Modifier
                .weight(1f)
                .padding(start = 6.dp),
        )
        Text(
            text = stringResource(R.string.store_retry),
            fontSize = 12.sp,
            color = Xc.colors.accent,
            maxLines = 1,
            modifier = Modifier
                .clip(Xc.shapes.pill)
                .clickable(onClick = onRetry)
                .padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/**
 * 金刚区入口：全部 + 索引里真实出现过的分类（最多 3 个）+ 榜单/我的兜底。
 *
 * 分类不是写死的常量：索引里没有「字体」这个分类，商店就不该画一个点了没结果的字体入口。
 */
@Composable
private fun homeShortcuts(state: StoreState, actions: StoreActions): List<StoreShortcut> {
    val tints = shortcutTints()
    val entries = ArrayList<StoreShortcut>(5)
    entries += StoreShortcut(
        id = "all",
        label = stringResource(R.string.store_filters_all),
        icon = Icons.Rounded.Apps,
        tint = tints[0],
        onClick = {
            actions.resetFilters()
            actions.open(StoreRoute.Browse)
        },
    )
    state.catalog.presentCategories().take(3).forEachIndexed { index, category ->
        entries += StoreShortcut(
            id = category,
            label = categoryLabel(category),
            icon = categoryIcon(category),
            tint = tints[(index + 1) % tints.size],
            onClick = {
                actions.resetFilters()
                actions.setCategory(category)
                actions.open(StoreRoute.Browse)
            },
        )
    }
    if (entries.size < 5) {
        entries += StoreShortcut(
            id = "rank",
            label = stringResource(R.string.store_tab_rank),
            icon = Icons.Rounded.Star,
            tint = tints[3 % tints.size],
            onClick = { actions.open(StoreRoute.Rank) },
        )
    }
    if (entries.size < 5) {
        entries += StoreShortcut(
            id = "mine",
            label = stringResource(R.string.store_tab_mine),
            icon = Icons.Rounded.Person,
            tint = tints[4 % tints.size],
            onClick = { actions.open(StoreRoute.Library) },
        )
    }
    return entries
}

/** 金刚区图标的底色：全部取自语义令牌，换主题时整排跟着变。 */
@Composable
private fun shortcutTints(): List<Color> = listOf(
    Xc.colors.accent,
    Xc.colors.warning,
    Xc.colors.success,
    Xc.colors.accent,
    Xc.colors.warning,
)

/** 分类 id → 金刚区图标。 */
private fun categoryIcon(category: String): ImageVector = when (category) {
    StoreTheme.CATEGORY_COLORS -> Icons.Rounded.Palette
    StoreTheme.CATEGORY_BADGE -> Icons.Rounded.Badge
    StoreTheme.CATEGORY_FONT -> Icons.Rounded.Description
    StoreTheme.CATEGORY_WALLPAPER -> Icons.Rounded.Wallpaper
    else -> Icons.Rounded.Style
}

/** 首屏骨架：轮播 + 金刚区 + 两列卡片。 */
@Composable
private fun StoreHomeSkeleton() {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp),
    ) {
        item(key = "sk-banner") {
            StoreSkeletonBlock(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .aspectRatio(1.86f),
                shape = RoundedCornerShape(XcRadius.card),
            )
        }
        item(key = "sk-shortcuts") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                repeat(5) {
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        StoreSkeletonBlock(
                            modifier = Modifier.size(46.dp),
                            shape = CircleShape,
                        )
                        Spacer(Modifier.height(8.dp))
                        StoreSkeletonBlock(
                            modifier = Modifier
                                .fillMaxWidth(0.62f)
                                .height(9.dp),
                            shape = Xc.shapes.xs,
                        )
                    }
                }
            }
        }
        item(key = "sk-grid") { StoreSkeletonGrid(rows = 2) }
    }
}

/** 页脚：数据源、上次更新时间、缓存提示 —— 商店的"透明度"放这里。 */
@Composable
internal fun StoreFooter(state: StoreState, onRefresh: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        val source = state.sourceLabel
        if (source.isNotEmpty()) {
            Text(
                text = if (state.fellBack) {
                    stringResource(
                        R.string.themes_source_fallback,
                        me.weishu.kernelsu.data.theme.ThemeStoreSettings.labelOf(
                            me.weishu.kernelsu.data.theme.ThemeStoreSettings.primaryUrl
                        ),
                        source,
                    )
                } else {
                    stringResource(R.string.themes_source, source)
                },
                fontSize = 11.sp,
                color = Xc.colors.textMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val stamp = formatEpoch(state.fetchedAt)
        if (stamp.isNotEmpty()) {
            Text(
                text = stringResource(R.string.store_updated_at, stamp),
                fontSize = 11.sp,
                color = Xc.colors.textMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
            )
        }
        if (state.fromCache) {
            Text(
                text = stringResource(R.string.themes_offline),
                fontSize = 11.sp,
                color = Xc.colors.warning,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            horizontalArrangement = Arrangement.Center,
        ) {
            StoreActionButton(
                label = stringResource(R.string.themes_refresh),
                primary = false,
                enabled = !state.loading && !state.refreshing,
                onClick = onRefresh,
                height = 34.dp,
            )
        }
    }
}

/**
 * 卡片右下角的快捷动作：已装 → 应用；否则 → 下载。
 *
 * 单独抽出来是因为首页网格、分类网格、收藏页三处都要用同一套判断，
 * 复制三份迟早会出现"某处点了没反应"。
 */
internal fun quickAction(theme: StoreTheme, state: StoreState, actions: StoreActions) {
    val current = state.downloads[theme.themeId]
    when {
        current is StoreDownloadState.Running || current is StoreDownloadState.Queued ->
            actions.cancelDownload(theme.themeId)

        theme.installed && !theme.updatable -> actions.applyTheme(theme.themeId)
        else -> actions.download(theme)
    }
}
