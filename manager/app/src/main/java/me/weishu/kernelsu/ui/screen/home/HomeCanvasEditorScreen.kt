package me.weishu.kernelsu.ui.screen.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.weishu.kernelsu.ui.design.glass.xPlateIfTranslucent
import me.weishu.kernelsu.R
import me.weishu.kernelsu.data.home.HomeCanvasAppearance
import me.weishu.kernelsu.data.home.HomeCanvasCodec
import me.weishu.kernelsu.data.home.HomeCanvasDraft
import me.weishu.kernelsu.data.home.HomeCanvasStore
import me.weishu.kernelsu.data.home.HomeCanvasWidget
import me.weishu.kernelsu.data.home.HomeCanvasWidgetType
import me.weishu.kernelsu.ui.design.token.Xc
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

private val draftSaver = Saver<HomeCanvasDraft, String>(
    save = { HomeCanvasCodec.encode(it) },
    restore = { HomeCanvasCodec.decode(it) },
)

private enum class CanvasConfirmation { CLEAR, LOAD, DEFAULT }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeCanvasEditorScreen(onDismissRequest: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val savedDraft = remember(context) { HomeCanvasStore.lastSaved(context) }
    val hasAppliedCanvas = remember(context) { HomeCanvasStore.read(context) != null }
    // 续编最近的存档（包括已恢复内置首页的情况）；重建时优先恢复未应用的编辑。
    var draft by rememberSaveable(stateSaver = draftSaver) { mutableStateOf(savedDraft ?: HomeCanvasDraft()) }
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var appearanceId by remember { mutableStateOf<String?>(null) }
    var showCatalogue by remember { mutableStateOf(false) }
    var showPreview by rememberSaveable { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<CanvasConfirmation?>(null) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val addedTypes = draft.widgets.map { it.type }.toSet()

    fun updateWidgets(widgets: List<HomeCanvasWidget>) {
        draft = HomeCanvasStore.normalize(draft.copy(widgets = widgets))
    }

    // ── 拖拽排序（2026-12-12 用户要求：组件要能直接拖着排）──────────────────────
    // 手势挂在每一行上（长按起拖），这里只放跨行共享的状态与换位算法。
    val listState = rememberLazyListState()
    val haptics = LocalHapticFeedback.current
    val edgePx = with(LocalDensity.current) { 64.dp.toPx() }
    /** 正在拖的组件 id；null = 没有在拖。 */
    var draggingId by remember { mutableStateOf<String?>(null) }
    /** 被拖那一行相对自己槽位的像素位移，跟着手指累加。 */
    var dragDelta by remember { mutableFloatStateOf(0f) }
    /** 拖到视口上下沿时的自动滚动方向：-1 / 0 / 1。 */
    var autoScroll by remember { mutableIntStateOf(0) }
    /**
     * 换位那一帧用掉的旧 offset。布局刷新之前 `layoutInfo` 还是旧的，不锁住的话
     * 同一个目标会被连换两次（来回弹）；布局一到（offset 变了）就解锁。
     */
    var staleOffset by remember { mutableStateOf<Int?>(null) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    // 手势块里的 lambda 是在旧组合里建的，列表必须从最新状态读，不能吃闭包里的旧值。
    val widgetsNow = rememberUpdatedState(draft.widgets)

    fun onDragStart(widgetId: String) {
        settleJob?.cancel()
        settleJob = null
        draggingId = widgetId
        dragDelta = 0f
        autoScroll = 0
        staleOffset = null
        selectedId = widgetId
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    /** 松手 / 手势被取消：把卡片滑回槽位，再摘掉拖拽态。 */
    fun settleDrag() {
        autoScroll = 0
        staleOffset = null
        val from = dragDelta
        settleJob?.cancel()
        settleJob = scope.launch {
            // 滑动期间仍挂着 draggingId（保持置顶、阴影、不参与 animateItem），滑完再摘。
            animate(from, 0f, animationSpec = tween(180, easing = FastOutSlowInEasing)) { value, _ ->
                dragDelta = value
            }
            dragDelta = 0f
            draggingId = null
        }
    }

    /**
     * 按当前位移判断要不要换位，并顺手刷新自动滚动方向。
     *
     * 手指动（[onDrag]）和列表自己在滚（下面的自动滚动循环）都要走这一份：
     * 只挂在手指事件上的话，拖到边缘停住不动时列表虽然在滚，卡却一直不换位。
     */
    fun evaluateSwap(widgetId: String) {
        val list = widgetsNow.value
        val from = list.indexOfFirst { it.id == widgetId }
        if (from < 0) return
        val layout = listState.layoutInfo
        val info = layout.visibleItemsInfo.firstOrNull { it.key == widgetId } ?: return
        val center = info.offset + info.size / 2f + dragDelta
        autoScroll = when {
            center < layout.viewportStartOffset + edgePx -> -1
            center > layout.viewportEndOffset - edgePx -> 1
            else -> 0
        }
        val pending = staleOffset
        if (pending != null) {
            if (info.offset == pending) return
            staleOffset = null
        }
        // 表头 / 表尾的 item 没有字符串 key（默认 key 是索引），只和组件行换位。
        val target = layout.visibleItemsInfo.firstOrNull { item ->
            item.key is String && item.key != widgetId &&
                center.toInt() in item.offset..(item.offset + item.size)
        } ?: return
        val to = list.indexOfFirst { it.id == target.key }
        if (to < 0 || to == from) return
        val ordered = list.toMutableList()
        ordered.add(to, ordered.removeAt(from))
        updateWidgets(ordered)
        // 槽位换了，位移补上两个 offset 的差 —— 视觉上那张卡才继续黏在手指下面。
        dragDelta += (info.offset - target.offset).toFloat()
        staleOffset = info.offset
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    fun onDrag(widgetId: String, amount: Float) {
        dragDelta += amount
        evaluateSwap(widgetId)
    }

    LaunchedEffect(draggingId) {
        if (draggingId == null) return@LaunchedEffect
        while (true) {
            val widgetId = draggingId ?: break
            val direction = autoScroll
            if (direction != 0) {
                // 列表滚了多少，位移就补多少 —— 否则内容往上走、卡留在原地，手指下面就空了。
                dragDelta += listState.scrollBy(direction * 14f)
                evaluateSwap(widgetId)
            }
            withFrameNanos { }
        }
    }

    fun commit(restoreDefault: Boolean) {
        if (saving) return
        saving = true
        saveFailed = false
        val committed = draft
        scope.launch {
            val success = if (restoreDefault) {
                HomeCanvasStore.restoreDefault(context)
            } else {
                HomeCanvasStore.apply(context, committed)
            }
            saving = false
            if (success) onDismissRequest() else saveFailed = true
        }
    }

    BackHandler(enabled = saving) {}
    Column(
        Modifier.fillMaxSize().background(Xc.colors.backdrop)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .onSizeChanged { viewportWidthPx = it.width },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onDismissRequest, enabled = !saving) {
                Icon(Icons.Rounded.Close, stringResource(R.string.home_canvas_close), tint = Xc.colors.text)
            }
            Text(
                stringResource(R.string.home_canvas_title),
                color = Xc.colors.text,
                style = Xc.typography.title,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(
                    Modifier.fillMaxWidth()
                        .xPlateIfTranslucent(Xc.shapes.lg)
                        .then(
                            if (Xc.surfaceAlpha < 0.999f) {
                                Modifier
                            } else {
                                Modifier.background(Xc.surface, Xc.shapes.lg)
                            },
                        )
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Security, null, tint = Xc.colors.accent)
                    Text(stringResource(R.string.home_canvas_safety_note), color = Xc.colors.textSecondary, fontSize = Xc.type.sub)
                }
            }
            item {
                Column(
                    Modifier.fillMaxWidth().background(Xc.colors.accentSoft, Xc.shapes.lg).padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CanvasPhonePreview(draft, viewportWidthPx, compact = true)
                    if (draft.widgets.isEmpty()) {
                        Text(stringResource(R.string.home_canvas_empty_title), color = Xc.colors.text, fontWeight = FontWeight.SemiBold)
                        Text(
                            stringResource(R.string.home_canvas_empty_summary),
                            color = Xc.colors.textSecondary,
                            fontSize = Xc.type.sub,
                            textAlign = TextAlign.Center,
                        )
                    }
                    CanvasPrimaryButton(
                        label = stringResource(R.string.home_canvas_add_component),
                        enabled = !saving && addedTypes.size < HomeCanvasWidgetType.entries.size,
                        onClick = { showCatalogue = true },
                    )
                    if (draft.widgets.isNotEmpty()) {
                        Text(
                            stringResource(R.string.home_canvas_drag_hint),
                            color = Xc.colors.textSecondary,
                            fontSize = Xc.type.caption,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            items(draft.widgets, key = { it.id }) { widget ->
                val index = draft.widgets.indexOfFirst { it.id == widget.id }
                val dragging = draggingId == widget.id
                CanvasWidgetRow(
                    widget = widget,
                    selected = selectedId == widget.id,
                    enabled = !saving,
                    dragging = dragging,
                    canMoveUp = index > 0,
                    canMoveDown = index < draft.widgets.lastIndex,
                    modifier = Modifier
                        // 被拖的那张卡：置顶 + 跟手；其余的走 animateItem() 让位。
                        .then(
                            if (dragging) {
                                Modifier.zIndex(1f).graphicsLayer { translationY = dragDelta }
                            } else {
                                Modifier.animateItem()
                            },
                        )
                        .pointerInput(widget.id, saving) {
                            if (saving) return@pointerInput
                            detectDragGesturesAfterLongPress(
                                onDragStart = { onDragStart(widget.id) },
                                onDragEnd = { settleDrag() },
                                onDragCancel = { settleDrag() },
                                onDrag = { change, amount ->
                                    change.consume()
                                    onDrag(widget.id, amount.y)
                                },
                            )
                        },
                    onSelect = { selectedId = widget.id },
                    onMove = { delta ->
                        val currentIndex = draft.widgets.indexOfFirst { it.id == widget.id }
                        val target = currentIndex + delta
                        if (currentIndex >= 0 && target in draft.widgets.indices) {
                            val ordered = draft.widgets.toMutableList()
                            ordered.add(target, ordered.removeAt(currentIndex))
                            updateWidgets(ordered)
                            selectedId = widget.id
                        }
                    },
                    onDelete = {
                        updateWidgets(draft.widgets.filterNot { it.id == widget.id })
                        if (selectedId == widget.id) selectedId = null
                    },
                    onAppearance = {
                        selectedId = widget.id
                        appearanceId = widget.id
                    },
                )
            }
            item {
                ChoiceGroup(
                    title = stringResource(R.string.home_canvas_columns),
                    choices = listOf(
                        R.string.home_canvas_columns_single to 1,
                        R.string.home_canvas_columns_double to 2,
                    ),
                    selected = draft.columns,
                ) { value ->
                    draft = HomeCanvasStore.normalize(draft.copy(columns = value))
                }
            }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    CanvasTextButton(
                        stringResource(R.string.home_canvas_load_saved),
                        enabled = savedDraft != null && draft != savedDraft && !saving,
                    ) {
                        if (draft.widgets.isEmpty()) {
                            draft = savedDraft ?: draft
                            selectedId = null
                        } else {
                            confirmation = CanvasConfirmation.LOAD
                        }
                    }
                    CanvasTextButton(
                        stringResource(R.string.home_canvas_clear),
                        enabled = draft.widgets.isNotEmpty() && !saving,
                    ) { confirmation = CanvasConfirmation.CLEAR }
                    if (hasAppliedCanvas) {
                        CanvasTextButton(stringResource(R.string.home_canvas_reset), enabled = !saving) {
                            saveFailed = false
                            confirmation = CanvasConfirmation.DEFAULT
                        }
                    }
                }
            }
        }
        CanvasPrimaryButton(
            label = stringResource(R.string.home_canvas_preview),
            enabled = !saving,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
        ) {
            saveFailed = false
            showPreview = true
        }
    }

    if (showCatalogue) {
        ModalBottomSheet(
            onDismissRequest = { showCatalogue = false },
            containerColor = Xc.surface,
        ) {
            LazyColumn(contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 16.dp)) {
                item {
                    Text(
                        stringResource(R.string.home_canvas_catalogue_title),
                        style = Xc.typography.title,
                        color = Xc.colors.text,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp).semantics { heading() },
                    )
                }
                items(HomeCanvasWidgetType.entries) { type ->
                    val added = type in addedTypes
                    CanvasTextButton(
                        label = if (added) stringResource(R.string.home_canvas_catalogue_added, widgetLabel(type)) else widgetLabel(type),
                        enabled = !added,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (draft.widgets.none { it.type == type }) {
                            val widget = HomeCanvasWidget(id = type.key, type = type)
                            updateWidgets(draft.widgets + widget)
                            selectedId = widget.id
                        }
                        showCatalogue = false
                    }
                }
            }
        }
    }

    draft.widgets.firstOrNull { it.id == appearanceId }?.let { widget ->
        AppearanceSheet(widget, draft, onDismiss = { appearanceId = null }) { appearance ->
            updateWidgets(draft.widgets.map { if (it.id == widget.id) it.copy(appearance = appearance) else it })
        }
    }

    if (showPreview) {
        AlertDialog(
            onDismissRequest = { if (!saving) showPreview = false },
            properties = DialogProperties(dismissOnBackPress = !saving, dismissOnClickOutside = !saving),
            containerColor = Xc.surface,
            title = { CanvasDialogTitle(stringResource(R.string.home_canvas_preview)) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(if (draft.widgets.isEmpty()) R.string.home_canvas_apply_empty else R.string.home_canvas_sample_note),
                        color = Xc.colors.textSecondary,
                        fontSize = Xc.type.sub,
                    )
                    CanvasPhonePreview(draft, viewportWidthPx, compact = false)
                    if (saveFailed) SaveError()
                }
            },
            confirmButton = {
                CanvasPrimaryButton(
                    label = stringResource(if (saving) R.string.home_canvas_applying else R.string.home_canvas_apply),
                    enabled = draft.widgets.isNotEmpty() && !saving,
                ) { commit(restoreDefault = false) }
            },
            dismissButton = {
                CanvasTextButton(stringResource(R.string.home_canvas_edit_canvas), enabled = !saving) { showPreview = false }
            },
        )
    }

    confirmation?.let { action ->
        val title = when (action) {
            CanvasConfirmation.CLEAR -> R.string.home_canvas_clear
            CanvasConfirmation.LOAD -> R.string.home_canvas_load_saved
            CanvasConfirmation.DEFAULT -> R.string.home_canvas_reset
        }
        val message = when (action) {
            CanvasConfirmation.CLEAR -> R.string.home_canvas_clear_confirm
            CanvasConfirmation.LOAD -> R.string.home_canvas_load_confirm
            CanvasConfirmation.DEFAULT -> R.string.home_canvas_reset_confirm
        }
        AlertDialog(
            onDismissRequest = { if (!saving) confirmation = null },
            properties = DialogProperties(dismissOnBackPress = !saving, dismissOnClickOutside = !saving),
            containerColor = Xc.surface,
            title = { CanvasDialogTitle(stringResource(title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(message), color = Xc.colors.textSecondary)
                    if (saveFailed && action == CanvasConfirmation.DEFAULT) SaveError()
                }
            },
            confirmButton = {
                val confirmLabel = when {
                    saving -> R.string.home_canvas_applying
                    else -> title
                }
                CanvasPrimaryButton(stringResource(confirmLabel), enabled = !saving) {
                    if (action == CanvasConfirmation.DEFAULT) {
                        commit(restoreDefault = true)
                    } else {
                        draft = if (action == CanvasConfirmation.LOAD) savedDraft ?: draft else HomeCanvasDraft()
                        selectedId = null
                        confirmation = null
                    }
                }
            },
            dismissButton = {
                CanvasTextButton(stringResource(android.R.string.cancel), enabled = !saving) { confirmation = null }
            },
        )
    }
}

@Composable
private fun CanvasWidgetRow(
    widget: HomeCanvasWidget,
    selected: Boolean,
    enabled: Boolean,
    dragging: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onSelect: () -> Unit,
    onMove: (Int) -> Unit,
    onDelete: () -> Unit,
    onAppearance: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = Xc.shapes.lg
    Column(
        modifier.fillMaxWidth()
            // 拖着的那张卡抬起来：阴影在裁剪之前画，卡片本体再按圆角裁。
            .then(if (dragging) Modifier.shadow(14.dp, shape) else Modifier)
            .xPlateIfTranslucent(shape)
            .then(
                if (Xc.surfaceAlpha < 0.999f) Modifier else Modifier.clip(shape).background(Xc.surface),
            )
            .border(1.dp, if (dragging || selected) Xc.colors.accent else Xc.colors.glassRim, shape),
    ) {
        Text(
            widgetLabel(widget.type),
            color = Xc.colors.text,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth().selectable(selected, enabled, role = Role.RadioButton, onClick = onSelect)
                .padding(horizontal = 14.dp, vertical = 14.dp),
        )
        // 拖着的卡不显示操作条：一排按钮挂在被拖的卡上既挡视线，也容易误触。
        if (selected && !dragging) {
            Row(Modifier.padding(horizontal = 4.dp)) {
                CanvasIconButton(Icons.Rounded.ArrowUpward, R.string.home_canvas_move_up, enabled && canMoveUp) { onMove(-1) }
                CanvasIconButton(Icons.Rounded.ArrowDownward, R.string.home_canvas_move_down, enabled && canMoveDown) { onMove(1) }
                CanvasIconButton(Icons.Rounded.Palette, R.string.home_canvas_edit_style, enabled, onAppearance)
                CanvasIconButton(Icons.Rounded.Delete, R.string.home_canvas_delete, enabled, onDelete)
            }
        }
    }
}

@Composable
private fun CanvasPhonePreview(draft: HomeCanvasDraft, viewportWidthPx: Int, compact: Boolean) {
    val shape = RoundedCornerShape(20.dp)
    val density = LocalDensity.current
    BoxWithConstraints(
        Modifier.widthIn(max = if (compact) 124.dp else 224.dp)
            .heightIn(max = if (compact) 240.dp else 344.dp)
            .aspectRatio(9f / 17f, matchHeightConstraintsFirst = true)
            .border(3.dp, Xc.colors.textSecondary, shape).clip(shape).background(Xc.colors.backdrop).padding(6.dp),
    ) {
        // 缩略图与确认框都模拟编辑器所在窗口的实际宽度，不能用两个固定倍率决定是否折行。
        val scale = constraints.maxWidth.toFloat() / viewportWidthPx.coerceAtLeast(1)
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.padding(vertical = 4.dp).size(28.dp, 3.dp).background(Xc.colors.textMuted, RoundedCornerShape(50)))
            if (draft.widgets.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(10.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Add, stringResource(R.string.home_canvas_preview_empty), tint = Xc.colors.accent, modifier = Modifier.size(32.dp))
                }
            } else if (viewportWidthPx > 0 && scale > 0f) {
                CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale)) {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        userScrollEnabled = !compact,
                        contentPadding = PaddingValues(horizontal = draft.horizontalPaddingDp.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(draft.spacingDp.dp),
                    ) {
                        item {
                            HomeCanvasLayout(draft) { widget, itemModifier ->
                                HomeCanvasSampleCard(widget, modifier = itemModifier)
                            }
                        }
                    }
                }
            }
            Box(Modifier.padding(top = 4.dp, bottom = 2.dp).size(38.dp, 3.dp).background(Xc.colors.textMuted, RoundedCornerShape(50)))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppearanceSheet(
    widget: HomeCanvasWidget,
    draft: HomeCanvasDraft,
    onDismiss: () -> Unit,
    onDone: (HomeCanvasAppearance) -> Unit,
) {
    var style by remember(widget.id) { mutableStateOf(widget.appearance) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Xc.surface) {
        LazyColumn(
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { CanvasDialogTitle(stringResource(R.string.home_canvas_style_title)) }
            item {
                HomeCanvasLayout(draft.copy(widgets = listOf(widget.copy(appearance = style)))) { sample, modifier ->
                    HomeCanvasSampleCard(sample, modifier)
                }
            }
            item {
                val options = listOf(
                    R.string.home_canvas_theme_default to null,
                    R.string.home_canvas_transparent to 0x00000000L,
                    R.string.home_canvas_soft to 0x2020B486L,
                    R.string.home_canvas_accent to 0x484B74DAL,
                )
                ChoiceGroup(stringResource(R.string.home_canvas_background), options, style.backgroundArgb) { value ->
                    style = style.copy(backgroundArgb = value)
                }
            }
            item {
                val options = listOf(
                    R.string.home_canvas_theme_default to null,
                    R.string.home_canvas_soft to 0x667A8599L,
                    R.string.home_canvas_accent to 0xCF4B74DAL,
                )
                ChoiceGroup(stringResource(R.string.home_canvas_border_tint), options, style.borderArgb) { value ->
                    style = style.copy(borderArgb = value, borderDp = style.borderDp.coerceAtLeast(1))
                }
            }
            item {
                DpChoices(R.string.home_canvas_border_width, listOf(0, 1, 2), style.borderDp) { style = style.copy(borderDp = it) }
            }
            item {
                DpChoices(R.string.home_canvas_radius, listOf(8, 12, 16, 20, 24), style.cornerDp) { style = style.copy(cornerDp = it) }
            }
            item {
                DpChoices(R.string.home_canvas_padding, listOf(12, 16, 20), style.paddingDp) { style = style.copy(paddingDp = it) }
            }
            if (draft.columns > 1) {
                item {
                    ChoiceGroup(
                        title = stringResource(R.string.home_canvas_span),
                        choices = listOf(
                            R.string.home_canvas_span_half to 1,
                            R.string.home_canvas_span_full to 2,
                        ),
                        selected = style.span.coerceIn(1, 2),
                    ) { value -> style = style.copy(span = value) }
                }
            }
            item {
                ChoiceGroup(
                    title = stringResource(R.string.home_canvas_height),
                    choices = listOf(
                        R.string.home_canvas_height_auto to 0,
                        R.string.home_canvas_height_small to 96,
                        R.string.home_canvas_height_medium to 132,
                        R.string.home_canvas_height_large to 180,
                    ),
                    selected = style.minHeightDp,
                ) { value -> style = style.copy(minHeightDp = value) }
            }
            item {
                CanvasPrimaryButton(stringResource(android.R.string.ok), modifier = Modifier.fillMaxWidth()) {
                    onDone(style)
                    onDismiss()
                }
            }
        }
    }
}

@Composable
private fun <T> ChoiceGroup(title: String, choices: List<Pair<Int, T>>, selected: T, onSelect: (T) -> Unit) {
    Text(title, color = Xc.colors.textSecondary, fontWeight = FontWeight.Medium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        choices.forEach { (label, value) ->
            FilterChip(value == selected, { onSelect(value) }, label = { Text(stringResource(label)) })
        }
    }
}

@Composable
private fun DpChoices(title: Int, values: List<Int>, selected: Int, onSelect: (Int) -> Unit) {
    Text(stringResource(title), color = Xc.colors.textSecondary, fontWeight = FontWeight.Medium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        values.forEach { value ->
            FilterChip(value == selected, { onSelect(value) }, label = { Text(stringResource(R.string.home_canvas_dp, value)) })
        }
    }
}

@Composable
private fun CanvasPrimaryButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val accent = Xc.colors.accent
    val foreground = if (accent.luminance() > 0.179f) Color.Black else Color.White
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = Xc.shapes.lg,
        colors = ButtonDefaults.buttonColors(
            containerColor = accent,
            contentColor = foreground,
            disabledContainerColor = Xc.colors.surfaceMuted,
            disabledContentColor = Xc.colors.textMuted,
        ),
    ) {
        Text(label, color = if (enabled) foreground else Xc.colors.textMuted, textAlign = TextAlign.Center)
    }
}

@Composable
private fun CanvasTextButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = modifier) {
        Text(label, color = if (enabled) Xc.colors.accent else Xc.colors.textMuted, textAlign = TextAlign.Center)
    }
}

@Composable
private fun CanvasIconButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(icon, stringResource(label), tint = if (enabled) Xc.colors.text else Xc.colors.textMuted)
    }
}

@Composable
private fun CanvasDialogTitle(label: String) {
    Text(label, color = Xc.colors.text, style = Xc.typography.title, modifier = Modifier.semantics { heading() })
}

@Composable
private fun SaveError() {
    Text(
        stringResource(R.string.home_canvas_save_error),
        color = Xc.colors.danger,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun widgetLabel(type: HomeCanvasWidgetType): String = stringResource(
    when (type) {
        HomeCanvasWidgetType.STATUS -> R.string.home_canvas_widget_status
        HomeCanvasWidgetType.STATS -> R.string.home_canvas_widget_stats
        HomeCanvasWidgetType.DEVICE -> R.string.home_canvas_widget_device
        HomeCanvasWidgetType.SECURITY -> R.string.home_canvas_widget_security
        HomeCanvasWidgetType.MODULES -> R.string.home_canvas_widget_modules
        HomeCanvasWidgetType.SUPPORT -> R.string.home_canvas_widget_support
    },
)
