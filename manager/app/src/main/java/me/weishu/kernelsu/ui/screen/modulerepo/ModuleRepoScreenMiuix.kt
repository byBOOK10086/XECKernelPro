package me.weishu.kernelsu.ui.screen.modulerepo

import android.annotation.SuppressLint
import android.widget.Toast
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.data.repository.ModuleRepoSettings
import me.weishu.kernelsu.ui.component.ListPopupDefaults
import me.weishu.kernelsu.ui.component.ScrollToTopOnChange
import me.weishu.kernelsu.ui.component.SearchStatus
import me.weishu.kernelsu.ui.component.dialog.XDialog
import me.weishu.kernelsu.ui.component.dialog.XDialogTitle
import me.weishu.kernelsu.ui.component.miuix.SearchBarFake
import me.weishu.kernelsu.ui.component.miuix.SearchBox
import me.weishu.kernelsu.ui.component.miuix.SearchPager
import me.weishu.kernelsu.ui.component.miuix.deferredTopPadding
import me.weishu.kernelsu.ui.design.glass.xGlassBody
import me.weishu.kernelsu.ui.design.island.IslandTopBar
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.theme.LocalEnableBlur
import me.weishu.kernelsu.ui.util.rememberBlurBackdrop
import me.weishu.kernelsu.ui.util.rememberContentReady
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.RefreshState
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Sort
import top.yukonga.miuix.kmp.icon.extended.UploadCloud
import top.yukonga.miuix.kmp.overlay.OverlayListPopup
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private val RepoSortOptions = listOf(
    RepoSort.UPDATED to R.string.module_repos_sort_updated,
    RepoSort.CREATED to R.string.module_repos_sort_created,
    RepoSort.NAME to R.string.module_repos_sort_name,
    RepoSort.STARS to R.string.module_repos_sort_stars,
)

@Composable
internal fun RepoSourceDialog(
    show: Boolean,
    sourceHost: String,
    sourceDraft: String,
    onSourceDraftChange: (String) -> Unit,
    onDismissRequest: () -> Unit,
    onSave: (String) -> Unit,
) {
    val context = LocalContext.current
    val badUrlMessage = stringResource(R.string.module_repos_source_bad_url)
    XDialog(show = show, onDismissRequest = onDismissRequest) {
        XDialogTitle(
            text = stringResource(R.string.module_repos_source),
            summary = stringResource(R.string.module_repos_source_summary, sourceHost),
        )
        TextField(
            value = sourceDraft,
            onValueChange = onSourceDraftChange,
            label = stringResource(R.string.module_repos_source_hint),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                text = stringResource(R.string.module_repos_source_use_default),
                onClick = { onSourceDraftChange(ModuleRepoSettings.DEFAULT_URL) },
            )
            TextButton(
                text = stringResource(R.string.module_repos_source_official),
                onClick = { onSourceDraftChange(ModuleRepoSettings.OFFICIAL_URL) },
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            Spacer(Modifier.weight(1f))
            TextButton(
                text = stringResource(R.string.module_repos_source_save),
                onClick = {
                    if (!sourceDraft.startsWith("http")) {
                        Toast.makeText(
                            context,
                            badUrlMessage,
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        onSave(sourceDraft)
                    }
                },
            )
        }
    }
}

@Composable
internal fun RepoTopBar(
    state: ModuleRepoUiState,
    actions: ModuleRepoActions,
    searchStatus: SearchStatus,
    scrollBehavior: ScrollBehavior,
    dynamicTopPadding: androidx.compose.ui.unit.Dp,
    sourceDialog: Boolean,
    onSourceDialogChange: (Boolean) -> Unit,
) {
    val density = LocalDensity.current
    IslandTopBar(
        islandTitle = stringResource(R.string.module_repos),
        islandLive = (state.source ?: state.repoUrl).takeIf { it.isNotEmpty() },
        statusActive = me.weishu.kernelsu.Natives.isFullFeatured() ||
            me.weishu.kernelsu.BuildConfig.PREVIEW_UNLOCK_ALL,
    ) {
        searchStatus.TopAppBarAnim(backgroundColor = Color.Transparent) {
            TopAppBar(
                color = Color.Transparent,
                title = stringResource(R.string.module_repos),
                actions = {
                    RepoTopBarActions(
                        state = state,
                        actions = actions,
                        sourceDialog = sourceDialog,
                        onSourceDialogChange = onSourceDialogChange,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        val layoutDirection = LocalLayoutDirection.current
                        Icon(
                            modifier = Modifier.graphicsLayer {
                                if (layoutDirection == LayoutDirection.Rtl) scaleX = -1f
                            },
                            imageVector = MiuixIcons.Back,
                            contentDescription = null,
                            tint = colorScheme.onSurface,
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
                bottomContent = {
                    RepoCollapsedSearch(
                        searchStatus = searchStatus,
                        actions = actions,
                        density = density,
                        dynamicTopPadding = dynamicTopPadding,
                    )
                },
            )
        }
    }
}

@Composable
private fun RepoTopBarActions(
    state: ModuleRepoUiState,
    actions: ModuleRepoActions,
    sourceDialog: Boolean,
    onSourceDialogChange: (Boolean) -> Unit,
) {
    var showSortPopup by remember { mutableStateOf(false) }
    OverlayListPopup(
        show = showSortPopup,
        enableWindowDim = false,
        popupPositionProvider = ListPopupDefaults.MenuPositionProvider,
        alignment = PopupPositionProvider.Align.TopEnd,
        onDismissRequest = { showSortPopup = false },
        content = {
            ListPopupColumn {
                RepoSortOptions.forEachIndexed { index, (order, resId) ->
                    DropdownImpl(
                        text = stringResource(resId),
                        optionSize = RepoSortOptions.size,
                        isSelected = state.sortOrder == order,
                        onSelectedIndexChange = {
                            actions.onSetSortOrder(order)
                            showSortPopup = false
                        },
                        index = index,
                    )
                }
            }
        },
    )
    IconButton(
        onClick = { onSourceDialogChange(true) },
        holdDownState = sourceDialog,
    ) {
        Icon(
            imageVector = MiuixIcons.UploadCloud,
            tint = colorScheme.onSurface,
            contentDescription = stringResource(R.string.module_repos_source),
        )
    }
    IconButton(
        onClick = { showSortPopup = true },
        holdDownState = showSortPopup,
    ) {
        Icon(
            imageVector = MiuixIcons.Sort,
            tint = colorScheme.onSurface,
            contentDescription = stringResource(R.string.menu_sort),
        )
    }
}

@Composable
private fun RepoCollapsedSearch(
    searchStatus: SearchStatus,
    actions: ModuleRepoActions,
    density: Density,
    dynamicTopPadding: androidx.compose.ui.unit.Dp,
) {
    Box(
        modifier = Modifier
            .alpha(if (searchStatus.isCollapsed()) 1f else 0f)
            .onGloballyPositioned { coordinates ->
                with(density) {
                    val newOffsetY = coordinates.positionInWindow().y.toDp()
                    if (searchStatus.offsetY != newOffsetY) {
                        actions.onSearchStatusChange(searchStatus.copy(offsetY = newOffsetY))
                    }
                }
            }
            .then(
                if (searchStatus.isCollapsed()) {
                    Modifier.pointerInput(Unit) {
                        detectTapGestures {
                            actions.onSearchStatusChange(
                                searchStatus.copy(current = SearchStatus.Status.EXPANDING),
                            )
                        }
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        SearchBarFake(searchStatus.label, dynamicTopPadding)
    }
}

@Composable
internal fun RepoSearchPopup(
    state: ModuleRepoUiState,
    actions: ModuleRepoActions,
    searchStatus: SearchStatus,
    dynamicTopPadding: androidx.compose.ui.unit.Dp,
    backdrop: LayerBackdrop?,
) {
    searchStatus.SearchPager(
        onSearchStatusChange = actions.onSearchStatusChange,
        defaultResult = {},
        searchBarTopPadding = dynamicTopPadding,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .overScrollVertical(),
        ) {
            item { Spacer(Modifier.height(6.dp)) }
            items(state.searchResults, key = { it.moduleId }, contentType = { "module" }) { module ->
                RepoModuleCard(
                    module = module,
                    backdrop = backdrop,
                    compact = true,
                    onClick = { actions.onOpenRepoDetail(module) },
                )
            }
        }
    }
}

@Composable
internal fun RepoContent(
    state: ModuleRepoUiState,
    actions: ModuleRepoActions,
    searchStatus: SearchStatus,
    innerPadding: PaddingValues,
    fellBack: Boolean,
    sourceHost: String,
    backdrop: LayerBackdrop?,
    scrollBehavior: ScrollBehavior,
) {
    val layoutDirection = LocalLayoutDirection.current
    val isLoading = state.modules.isEmpty()
    val hadDataOnEntry = remember { state.modules.isNotEmpty() }
    val contentReady = hadDataOnEntry || rememberContentReady()

    searchStatus.SearchBox {
        val pullToRefreshState = rememberPullToRefreshState()
        val lazyListState = rememberLazyListState()
        val refreshTick = remember { mutableIntStateOf(0) }
        val latestModules = rememberUpdatedState(state.modules)
        val latestRefreshing = rememberUpdatedState(state.isRefreshing)
        ScrollToTopOnChange(
            lazyListState,
            state.sortOrder,
            refreshTick.intValue,
            isBusy = { latestRefreshing.value },
        ) { latestModules.value }
        val refreshTexts = listOf(
            stringResource(R.string.refresh_pulling),
            stringResource(R.string.refresh_release),
            stringResource(R.string.refresh_refresh),
            stringResource(R.string.refresh_complete),
        )
        PullToRefresh(
            isRefreshing = state.isRefreshing,
            pullToRefreshState = pullToRefreshState,
            onRefresh = {
                actions.onRefresh()
                refreshTick.intValue++
            },
            refreshTexts = refreshTexts,
            contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding() + 6.dp,
                start = innerPadding.calculateStartPadding(layoutDirection),
                end = innerPadding.calculateEndPadding(layoutDirection),
            ),
        ) {
            if (!contentReady || isLoading) {
                RepoLoadingState(
                    offline = state.offline,
                    refreshState = pullToRefreshState.refreshState,
                    onRefresh = actions.onRefresh,
                    innerPadding = innerPadding,
                    layoutDirection = layoutDirection,
                )
            } else {
                RepoModuleList(
                    state = state,
                    actions = actions,
                    innerPadding = innerPadding,
                    layoutDirection = layoutDirection,
                    lazyListState = lazyListState,
                    scrollBehavior = scrollBehavior,
                    fellBack = fellBack,
                    sourceHost = sourceHost,
                    backdrop = backdrop,
                )
            }
        }
    }
}

@Composable
private fun RepoLoadingState(
    offline: Boolean,
    refreshState: RefreshState,
    onRefresh: () -> Unit,
    innerPadding: PaddingValues,
    layoutDirection: LayoutDirection,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                top = innerPadding.calculateTopPadding(),
                start = innerPadding.calculateStartPadding(layoutDirection),
                end = innerPadding.calculateEndPadding(layoutDirection),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (offline) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(R.string.network_offline),
                    color = colorScheme.onSurfaceVariantSummary,
                    fontSize = Xc.type.body,
                )
                Spacer(Modifier.height(12.dp))
                TextButton(
                    modifier = Modifier
                        .padding(horizontal = 24.dp)
                        .fillMaxWidth(),
                    text = stringResource(R.string.network_retry),
                    onClick = onRefresh,
                )
            }
        } else if (refreshState == RefreshState.Idle) {
            InfiniteProgressIndicator()
        }
    }
}

@Composable
private fun RepoModuleList(
    state: ModuleRepoUiState,
    actions: ModuleRepoActions,
    innerPadding: PaddingValues,
    layoutDirection: LayoutDirection,
    lazyListState: LazyListState,
    scrollBehavior: ScrollBehavior,
    fellBack: Boolean,
    sourceHost: String,
    backdrop: LayerBackdrop?,
) {
    Box(modifier = if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier) {
        LazyColumn(
            state = lazyListState,
            modifier = Modifier
                .fillMaxHeight()
                .scrollEndHaptic()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding() + 6.dp,
                start = innerPadding.calculateStartPadding(layoutDirection),
                end = innerPadding.calculateEndPadding(layoutDirection),
            ),
            overscrollEffect = null,
        ) {
            item {
                RepoSourceNotice(fellBack = fellBack, sourceHost = sourceHost)
            }
            items(items = state.modules, key = { it.moduleId }, contentType = { "module" }) { module ->
                RepoModuleCard(
                    module = module,
                    backdrop = backdrop,
                    compact = false,
                    onClick = { actions.onOpenRepoDetail(module) },
                )
            }
            item {
                Spacer(
                    Modifier.height(
                        WindowInsets.systemBars.asPaddingValues().calculateBottomPadding(),
                    ),
                )
            }
        }
    }
}

@Composable
private fun RepoSourceNotice(
    fellBack: Boolean,
    sourceHost: String,
) {
    Text(
        text = if (fellBack) {
            stringResource(
                R.string.module_repos_source_fallback,
                ModuleRepoSettings.labelOf(ModuleRepoSettings.primaryUrl),
                sourceHost,
            )
        } else {
            stringResource(R.string.module_repos_source_current, sourceHost)
        },
        fontSize = Xc.type.sub,
        color = colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp),
    )
}
