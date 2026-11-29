package me.weishu.kernelsu.ui.screen.theme.store

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.data.theme.StoreDownloadState
import me.weishu.kernelsu.data.theme.StoreTheme
import me.weishu.kernelsu.ui.component.RemotePreview
import me.weishu.kernelsu.ui.component.dialog.XDialog
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.design.token.XcRadius
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.navigation3.Route
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField

/**
 * 「我的」页（小米主题商店的「我的」）：当前主题大卡 → 发布/数据源/壁纸入口 →
 * 已安装 / 下载 / 收藏三个分段。
 *
 * 下载管理不做「暂停/继续」：主题包只有几 MB，暂停再续的收益远小于实现成本
 * （还要断点续传、临时文件目录、跨进程恢复）。这里给的是**取消/重试**两个动作，
 * 语义清楚、状态机也简单。
 */
@Composable
fun StoreLibraryPage(state: StoreState, actions: StoreActions) {
    val navigator = LocalNavigator.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp),
    ) {
        item(key = "current-theme") {
            CurrentThemeCard(state = state, actions = actions)
        }
        item(key = "entries") {
            LibraryEntries(
                state = state,
                actions = actions,
                onOpenWallpaper = { navigator.push(Route.Wallpaper) },
            )
        }
        item(key = "library-tabs") {
            StoreChipsRow(
                chips = listOf(
                    StoreChip(LibraryTab.INSTALLED.name, stringResource(R.string.themes_installed)),
                    StoreChip(LibraryTab.DOWNLOADS.name, stringResource(R.string.store_library_downloads)),
                    StoreChip(LibraryTab.FAVORITES.name, stringResource(R.string.store_library_favorites)),
                ),
                selectedId = state.libraryTab.name,
                onSelect = { id ->
                    runCatching { LibraryTab.valueOf(id) }.getOrNull()?.let(actions.setLibraryTab)
                },
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        when (state.libraryTab) {
            LibraryTab.INSTALLED -> installedSection(state = state, actions = actions)
            LibraryTab.DOWNLOADS -> downloadsSection(state = state, actions = actions)
            LibraryTab.FAVORITES -> favoritesSection(state = state, actions = actions)
        }
    }
    if (state.sourceDialogOpen) {
        SourceDialog(state = state, actions = actions)
    }
}

/** 当前主题卡：封面对 + 名字 + 一句话（没装就写"系统默认"）。 */
@Composable
private fun CurrentThemeCard(state: StoreState, actions: StoreActions) {
    val current = state.currentTheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(XcRadius.card))
            .background(Xc.colors.surfaceMuted)
            .clickable(enabled = current != null) {
                current?.let { actions.open(StoreRoute.Detail(it.themeId)) }
            }
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(width = 58.dp, height = 74.dp)
                    .clip(RoundedCornerShape(XcRadius.banner))
                    .background(Xc.colors.surface),
            ) {
                RemotePreview(
                    url = current?.coverUrl?.takeIf { it.isNotEmpty() },
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    placeholder = Xc.colors.surfaceMuted,
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
            ) {
                Text(
                    text = stringResource(R.string.store_current_theme),
                    fontSize = 11.sp,
                    color = Xc.colors.accent,
                    maxLines = 1,
                )
                Text(
                    text = current?.name ?: stringResource(R.string.store_current_theme_none),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = Xc.colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Text(
                    text = if (current != null) {
                        themeShelfSubtitle(current)
                    } else {
                        stringResource(R.string.store_current_theme_hint)
                    },
                    fontSize = 11.sp,
                    color = Xc.colors.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (current != null) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = Xc.colors.textMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Text(
            text = installedCountLabel(state.installedThemes.size),
            fontSize = 11.sp,
            color = Xc.colors.textMuted,
            maxLines = 1,
            modifier = Modifier.padding(top = 9.dp),
        )
    }
}

/** 三个入口：发布我的主题 / 数据源 / 壁纸与锁屏。 */
@Composable
private fun LibraryEntries(
    state: StoreState,
    actions: StoreActions,
    onOpenWallpaper: () -> Unit,
) {
    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LibraryEntry(
            icon = Icons.Rounded.Share,
            title = stringResource(R.string.themes_publish_entry_title),
            subtitle = stringResource(R.string.themes_publish_entry_summary, state.localThemeCount),
            onClick = actions.openPublish,
        )
        LibraryEntry(
            icon = Icons.Rounded.Language,
            title = stringResource(R.string.store_source_title),
            subtitle = if (state.sourceUrl.isEmpty()) {
                stringResource(R.string.store_source_builtin)
            } else {
                state.sourceUrl
            },
            onClick = actions.openSourceDialog,
        )
        LibraryEntry(
            icon = Icons.Rounded.Wallpaper,
            title = stringResource(R.string.settings_wallpaper),
            subtitle = null,
            onClick = onOpenWallpaper,
        )
    }
}

@Composable
private fun LibraryEntry(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(XcRadius.lg))
            .background(Xc.colors.surfaceMuted)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(XcRadius.sm))
                .background(Xc.colors.accentSoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Xc.colors.accent,
                modifier = Modifier.size(17.dp),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp),
        ) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = Xc.colors.text,
                maxLines = 1,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = Xc.colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = Xc.colors.textMuted,
            modifier = Modifier.size(18.dp),
        )
    }
}

/** 已安装：双列网格（应用 / 可更新）。 */
private fun LazyListScope.installedSection(state: StoreState, actions: StoreActions) {
    val themes = state.installedThemes
    if (themes.isEmpty()) {
        item(key = "installed-empty") {
            StoreEmptyState(
                title = stringResource(R.string.store_library_empty_installed),
                subtitle = stringResource(R.string.store_library_empty_installed_hint),
                actionLabel = stringResource(R.string.store_tab_home),
                onAction = { actions.open(StoreRoute.Home) },
            )
        }
        return
    }
    val rows = themes.chunked(2)
    itemsIndexed(
        rows,
        key = { _, row -> "inst-${row.first().themeId}" },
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
}

/** 下载管理：一行一个，带进度条与取消/重试/应用。 */
private fun LazyListScope.downloadsSection(state: StoreState, actions: StoreActions) {
    val entries = state.downloadEntries
    if (entries.isEmpty()) {
        item(key = "downloads-empty") {
            StoreEmptyState(
                title = stringResource(R.string.store_library_empty_downloads),
                subtitle = stringResource(R.string.store_library_empty_downloads_hint),
                actionLabel = stringResource(R.string.store_tab_home),
                onAction = { actions.open(StoreRoute.Home) },
            )
        }
        return
    }
    itemsIndexed(entries, key = { _, entry -> "dl-${entry.first.themeId}" }) { _, entry ->
        DownloadRow(
            theme = entry.first,
            download = entry.second,
            actions = actions,
            isCurrent = state.currentThemeId == entry.first.themeId,
        )
    }
    item(key = "clear-finished") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
        ) {
            StoreActionButton(
                label = stringResource(R.string.store_download_clear_finished),
                primary = false,
                enabled = true,
                onClick = actions.clearFinishedDownloads,
                height = 34.dp,
            )
        }
    }
}

@Composable
private fun DownloadRow(
    theme: StoreTheme,
    download: StoreDownloadState,
    actions: StoreActions,
    isCurrent: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(width = 52.dp, height = 66.dp)
                .clip(RoundedCornerShape(XcRadius.banner))
                .background(Xc.colors.surfaceMuted),
        ) {
            RemotePreview(
                url = theme.coverUrl.takeIf { it.isNotEmpty() },
                contentDescription = theme.name,
                modifier = Modifier.fillMaxSize(),
                placeholder = Xc.colors.surfaceMuted,
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
        ) {
            Text(
                text = theme.name,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = Xc.colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = downloadStateLabel(download),
                fontSize = 11.sp,
                color = when (download) {
                    is StoreDownloadState.Failed -> Xc.colors.danger
                    is StoreDownloadState.Installed -> Xc.colors.success
                    else -> Xc.colors.textMuted
                },
                maxLines = 1,
                modifier = Modifier.padding(top = 1.dp),
            )
            if (download is StoreDownloadState.Running) {
                Spacer(Modifier.height(6.dp))
                StoreProgressBar(progress = download.percent)
            }
        }
        when (download) {
            is StoreDownloadState.Running, is StoreDownloadState.Queued -> StoreActionButton(
                label = stringResource(R.string.store_action_cancel),
                primary = false,
                enabled = true,
                onClick = { actions.cancelDownload(theme.themeId) },
                height = 30.dp,
            )

            is StoreDownloadState.Failed, is StoreDownloadState.Cancelled -> StoreActionButton(
                label = stringResource(R.string.store_action_retry),
                primary = false,
                enabled = true,
                onClick = { actions.retryDownload(theme) },
                height = 30.dp,
            )

            is StoreDownloadState.Installed -> StoreActionButton(
                label = if (isCurrent) {
                    stringResource(R.string.store_action_in_use)
                } else {
                    stringResource(R.string.themes_apply)
                },
                primary = !isCurrent,
                enabled = !isCurrent,
                onClick = { actions.applyTheme(theme.themeId) },
                height = 30.dp,
            )
        }
    }
}

/** 收藏：双列网格。 */
private fun LazyListScope.favoritesSection(state: StoreState, actions: StoreActions) {
    val themes = state.favoriteThemes
    if (themes.isEmpty()) {
        item(key = "favorites-empty") {
            StoreEmptyState(
                title = stringResource(R.string.store_library_empty_favorites),
                subtitle = stringResource(R.string.store_library_empty_favorites_hint),
                actionLabel = stringResource(R.string.store_tab_home),
                onAction = { actions.open(StoreRoute.Home) },
            )
        }
        return
    }
    val rows = themes.chunked(2)
    itemsIndexed(
        rows,
        key = { _, row -> "fav-${row.first().themeId}" },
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
                    isFavorite = true,
                    onOpen = { actions.open(StoreRoute.Detail(theme.themeId)) },
                    onAction = { quickAction(theme, state, actions) },
                    onToggleFavorite = { actions.toggleFavorite(theme.themeId) },
                    modifier = Modifier.weight(1f),
                )
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

/**
 * 数据源编辑对话框。
 *
 * 为什么商店需要这个：自建/镜像源是真实需求（GitHub 在国内常年抽风，用户也可能想指向
 * 自己的主题仓库）。入口放在「我的」而不是推荐页，避免普通用户误触。
 */
@Composable
private fun SourceDialog(state: StoreState, actions: StoreActions) {
    var draft by rememberSaveable(state.sourceUrl) { mutableStateOf(state.sourceUrl) }
    XDialog(
        show = true,
        onDismissRequest = actions.dismissSourceDialog,
        maxWidth = 460.dp,
    ) {
        Text(
            text = stringResource(R.string.store_source_title),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = Xc.colors.text,
        )
        Text(
            text = stringResource(R.string.store_source_hint),
            fontSize = 12.sp,
            color = Xc.colors.textMuted,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
        )
        TextField(
            value = draft,
            onValueChange = { draft = it },
            label = stringResource(R.string.store_source_input),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StoreActionButton(
                label = stringResource(R.string.store_source_save),
                primary = true,
                enabled = true,
                onClick = { actions.saveSourceUrl(draft) },
            )
            StoreActionButton(
                label = stringResource(R.string.store_source_reset),
                primary = false,
                enabled = state.sourceUrl.isNotEmpty(),
                onClick = actions.resetSourceUrl,
            )
        }
    }
}
