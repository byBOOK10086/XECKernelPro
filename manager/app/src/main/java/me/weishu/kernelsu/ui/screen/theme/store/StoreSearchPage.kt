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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.design.token.Xc
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton

/**
 * 搜索页（小米主题商店的搜索页）：胶囊输入框 + 取消 → 历史/热门词 → 双列结果。
 *
 * 搜索是**本地打分**（[me.weishu.kernelsu.data.theme.StoreQuery.search]）：索引本来就有全量
 * 数据，为了一个搜索框去请求服务端既慢又依赖后端；本地搜索还能离线用。
 * 历史存在 SharedPreferences 里（最多 10 条，重复的提到最前）。
 */
@Composable
fun StoreSearchPage(state: StoreState, actions: StoreActions) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        // 进页面就把焦点给输入框（键盘会自己起来）；拿不到焦点也不是错误，静默跳过。
        runCatching { focusRequester.requestFocus() }
    }
    // 搜索是压栈页，不画商店底栏；底部安全区由本页自己吃，ThemeStoreScreen 的根
    // Column 不再统一补 bottom，否则这里会叠成两个手势区。
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StoreSearchField(
                value = state.searchInput,
                hint = stringResource(R.string.themes_search_hint),
                onValueChange = actions.setSearchInput,
                onSubmit = { actions.submitSearch(state.searchInput) },
                onClear = actions.clearSearch,
                focusRequester = focusRequester,
                modifier = Modifier.weight(1f),
            )
            if (state.searchInput.isNotEmpty()) {
                TextButton(
                    text = stringResource(R.string.store_search_action),
                    onClick = { actions.submitSearch(state.searchInput) },
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
            TextButton(
                text = stringResource(R.string.store_search_cancel),
                onClick = actions.back,
                colors = ButtonDefaults.textButtonColors(),
            )
        }

        when {
            state.query.isBlank() -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                if (state.searchHistory.isNotEmpty()) {
                    item(key = "history-header") {
                        StoreSectionHeader(
                            title = stringResource(R.string.store_search_history),
                            actionLabel = stringResource(R.string.store_search_clear_history),
                            onAction = actions.clearHistory,
                        )
                    }
                    item(key = "history-chips") {
                        StoreChipsRow(
                            chips = state.searchHistory.map { StoreChip(it, it) },
                            selectedId = "",
                            onSelect = { keyword -> actions.submitSearch(keyword) },
                        )
                    }
                }
                if (state.hotWords.isNotEmpty()) {
                    item(key = "hot-header") {
                        StoreSectionHeader(title = stringResource(R.string.store_search_hot))
                    }
                    item(key = "hot-chips") {
                        StoreChipsRow(
                            chips = state.hotWords.map { StoreChip(it, it) },
                            selectedId = "",
                            onSelect = { keyword -> actions.submitSearch(keyword) },
                        )
                    }
                }
                item(key = "hint") {
                    StoreEmptyState(
                        title = stringResource(R.string.store_search_empty_input),
                        subtitle = stringResource(R.string.store_search_empty_hint),
                    )
                }
            }

            state.searchResults.isEmpty() -> StoreEmptyState(
                title = stringResource(R.string.store_search_no_result, state.query),
                actionLabel = stringResource(R.string.store_search_clear),
                onAction = actions.clearSearch,
                modifier = Modifier.fillMaxSize(),
            )

            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                item(key = "search-count") {
                    Text(
                        text = stringResource(R.string.store_result_count, state.searchResults.size),
                        fontSize = Xc.type.nav,
                        color = Xc.colors.textMuted,
                        modifier = Modifier.padding(start = 16.dp, top = 2.dp, bottom = 2.dp),
                    )
                }
                val rows = state.searchResults.chunked(2)
                itemsIndexed(
                    rows,
                    key = { _, row -> "search-${row.first().themeId}" },
                    contentType = { _, _ -> "grid-row" },
                ) { _, row ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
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
        }
    }
}

/** 搜索输入框（自绘：小米那条灰底胶囊 + 放大镜 + 清除）。 */
@Composable
private fun StoreSearchField(
    value: String,
    hint: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .height(38.dp)
            .clip(Xc.shapes.pill)
            .background(Xc.colors.surfaceMuted)
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = Xc.colors.textMuted,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(7.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(fontSize = Xc.type.sub, color = Xc.colors.text),
            cursorBrush = SolidColor(Xc.colors.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
            modifier = Modifier
                .weight(1f)
                .focusRequester(focusRequester),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(
                            text = hint,
                            fontSize = Xc.type.sub,
                            color = Xc.colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
            },
        )
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(Xc.shapes.pill)
                    .background(Xc.colors.textMuted.copy(alpha = 0.22f))
                    .clickable(onClick = onClear),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.store_search_clear),
                    tint = Xc.colors.surface,
                    modifier = Modifier.size(11.dp),
                )
            }
        }
    }
}
