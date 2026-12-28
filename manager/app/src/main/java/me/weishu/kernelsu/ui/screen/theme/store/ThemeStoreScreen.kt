package me.weishu.kernelsu.ui.screen.theme.store

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.design.token.Xc
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop

/**
 * 主题商店的**壳**：顶栏（搜索胶囊 + 铃铛）+ 路由分发 + 底栏。
 *
 * 页面级布局（推荐/分类/排行/搜索/详情/我的）各自成文件，这里只管"画哪一页"。
 * 路由是显式栈（见 [StoreState.backStack]）：根路由替换整栈，搜索/详情压栈，
 * 返回键与左上角返回走同一个 [StoreActions.back]。
 *
 * 详情与搜索是**沉浸页**：不画商店自己的顶栏/底栏（详情页图上有返回，搜索页自带
 * 输入框与取消），这样大图才能从屏幕顶边铺下来 —— 小米的详情页就是这种走法。
 */
@Composable
fun ThemeStoreScreen(
    state: StoreState,
    actions: StoreActions,
    innerPadding: PaddingValues,
    backdrop: LayerBackdrop?,
) {
    val context = LocalContext.current
    val notice = state.notice
    val noticeText = notice?.let { noticeText(it) }
    LaunchedEffect(noticeText) {
        if (noticeText != null) {
            Toast.makeText(context, noticeText, Toast.LENGTH_SHORT).show()
            actions.consumeNotice()
        }
    }
    val navEventState = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(
        state = navEventState,
        isBackEnabled = state.canGoBack,
        onBackCompleted = { actions.back() },
    )

    val layoutDirection = LocalLayoutDirection.current
    // 底部安全区这里不统一消费：根部底栏、压栈的详情操作栏和搜索页各自
    // navigationBarsPadding（见下方 StoreBottomBar 与 store/*.kt），
    // 根容器再补一次的话，带 bar 的页面会被顶高一个手势区。
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                top = innerPadding.calculateTopPadding(),
                start = innerPadding.calculateStartPadding(layoutDirection),
                end = innerPadding.calculateEndPadding(layoutDirection),
            ),
    ) {
        val isRoot = state.route.isRoot
        if (isRoot) {
            StoreTopBar(state = state, actions = actions)
        }
        Box(modifier = Modifier.weight(1f)) {
            when (val route = state.route) {
                StoreRoute.Home -> StoreHomePage(state = state, actions = actions, backdrop = backdrop)
                StoreRoute.Browse -> StoreBrowsePage(state = state, actions = actions)
                StoreRoute.Rank -> StoreRankPage(state = state, actions = actions)
                StoreRoute.Search -> StoreSearchPage(state = state, actions = actions)
                StoreRoute.Library -> StoreLibraryPage(state = state, actions = actions)
                is StoreRoute.Detail -> StoreDetailPage(state = state, actions = actions, themeId = route.themeId)
            }
        }
        // 详情/搜索是压栈页：详情自己有底部操作栏，搜索自己带输入框与取消；
        // 再叠一条商店底栏会变成两条 bar，既占空间又容易点错。
        if (isRoot) {
            StoreBottomBar(state = state, actions = actions)
        }
    }
}

/** 顶栏：小米那种「搜索胶囊 + 铃铛」，铃铛上的红点 = 有下载任务在跑。 */
@Composable
private fun StoreTopBar(state: StoreState, actions: StoreActions) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StoreSearchPill(
            text = state.query,
            hint = stringResource(R.string.store_search_hint_full),
            onClick = { actions.open(StoreRoute.Search) },
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        StoreIconCircle(
            icon = Icons.Rounded.Notifications,
            description = stringResource(R.string.store_bell_desc),
            badge = state.activeDownloads,
            onClick = {
                actions.setLibraryTab(LibraryTab.DOWNLOADS)
                actions.open(StoreRoute.Library)
            },
        )
    }
}

/**
 * 底栏：推荐 / 分类 / 排行 / 我的（下载、已安装、收藏都归在「我的」）。
 *
 * 底部手势区由底栏自己吃（navigationBarsPadding 放在 background 之后、padding 之前，
 * 底色一路铺到屏幕底边），ThemeStoreScreen 的根 Column 不再统一补 bottom。
 */
@Composable
private fun StoreBottomBar(state: StoreState, actions: StoreActions) {
    val route = state.route
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(Xc.colors.glassRim),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Xc.colors.surface)
                .navigationBarsPadding()
                .padding(top = 6.dp, bottom = 5.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StoreNavItem(
                label = stringResource(R.string.store_tab_home),
                icon = Icons.Rounded.Home,
                selected = route == StoreRoute.Home,
                onClick = { actions.open(StoreRoute.Home) },
            )
            StoreNavItem(
                label = stringResource(R.string.store_tab_browse),
                icon = Icons.Rounded.Apps,
                selected = route == StoreRoute.Browse,
                onClick = { actions.open(StoreRoute.Browse) },
            )
            StoreNavItem(
                label = stringResource(R.string.store_tab_rank),
                icon = Icons.Rounded.Star,
                selected = route == StoreRoute.Rank,
                onClick = { actions.open(StoreRoute.Rank) },
            )
            StoreNavItem(
                label = stringResource(R.string.store_tab_mine),
                icon = Icons.Rounded.Person,
                selected = route == StoreRoute.Library,
                badge = state.activeDownloads,
                onClick = { actions.open(StoreRoute.Library) },
            )
        }
    }
}

@Composable
private fun StoreNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    badge: Int = 0,
) {
    val tint = if (selected) Xc.colors.accent else Xc.colors.textMuted
    Column(
        modifier = Modifier
            .clip(Xc.shapes.md)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(22.dp),
            )
            if (badge > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(7.dp)
                        .clip(Xc.shapes.pill)
                        .background(Xc.colors.danger),
                )
            }
        }
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = tint,
            maxLines = 1,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** 一次性提示的文案（类型 → 本地化串）。 */
@Composable
private fun noticeText(notice: StoreNotice): String = when (notice) {
    StoreNotice.Applied -> stringResource(R.string.themes_applied)
    is StoreNotice.ApplyFailed -> stringResource(R.string.themes_apply_failed)
    StoreNotice.Favorited -> stringResource(R.string.store_notice_favorited)
    StoreNotice.Unfavorited -> stringResource(R.string.store_notice_unfavorited)
    is StoreNotice.DownloadQueued -> stringResource(R.string.store_notice_queued, notice.name)
    StoreNotice.AlreadyInstalled -> stringResource(R.string.store_notice_already_installed)
    StoreNotice.HistoryCleared -> stringResource(R.string.store_notice_history_cleared)
    StoreNotice.DownloadFailed -> stringResource(R.string.store_download_failed)
    StoreNotice.SourceSaved -> stringResource(R.string.store_notice_source_saved)
    StoreNotice.SourceReset -> stringResource(R.string.store_notice_source_reset)
    StoreNotice.InvalidSourceUrl -> stringResource(R.string.store_notice_source_invalid)
}
