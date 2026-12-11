package me.weishu.kernelsu.ui.design.sukisu

import android.os.Parcelable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.parcelize.Parcelize
import kotlin.coroutines.resume
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.component.dialog.ConfirmDialogHandle
import me.weishu.kernelsu.ui.component.dialog.ConfirmDialogVisuals
import me.weishu.kernelsu.ui.component.dialog.ConfirmResult
import me.weishu.kernelsu.ui.component.dialog.LoadingDialogHandle

/**
 * 第二层的弹窗基元。
 *
 * 第一层那套（`XDialog` + 根层 `XDialogHost`）是为了玻璃取同一个 window 的图层才把
 * 对话框登记到根层去画；这一层是纯色卡片，用平台 `Dialog` 直接画就行，不进那套宿主。
 *
 * 两个 handle（[rememberSukiConfirmDialog] / [rememberSukiLoadingDialog]）**实现的是
 * 第一层的接口**：那是行为契约（`awaitConfirm` / `withLoading`），不是视觉令牌，
 * 页面代码可以一对一换掉，画面却完全是这一层的。
 */

/** 一张弹层卡片：大圆角 + 纸色底 + 可选标题。 */
@Composable
fun SukiDialog(
    show: Boolean,
    onDismissRequest: () -> Unit,
    title: String? = null,
    dismissible: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!show) return
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnBackPress = dismissible,
            dismissOnClickOutside = dismissible,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Suki.shapes.sheet))
                .background(Suki.colors.paper)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (title != null) {
                Text(
                    text = title,
                    fontSize = SukiType.subtitle,
                    fontWeight = FontWeight.Bold,
                    color = Suki.colors.ink,
                )
            }
            content()
        }
    }
}

/** 弹层按钮：主操作走强调色，次操作走内嵌灰。 */
@Composable
fun SukiDialogAction(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = Suki.colors
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(Suki.shapes.pill))
            .background(if (primary) colors.accent else colors.muted)
            .sukiClickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = SukiType.body,
            fontWeight = FontWeight.SemiBold,
            color = if (primary) Color.White else colors.ink,
        )
    }
}

/**
 * 极简 markdown：**加粗** 与 `行内代码`。
 *
 * 第一层的确认框支持完整 markdown；这里只认这两个记号 —— 现有文案里用到的也只有它们，
 * 不为一个装饰性能力把整条 markdown 渲染链搬进来。
 */
private fun sukiMarkdown(text: String): AnnotatedString = buildAnnotatedString {
    val pattern = Regex("""\*\*(.+?)\*\*|`([^`]+)`""")
    var last = 0
    for (match in pattern.findAll(text)) {
        append(text.substring(last, match.range.first))
        val bold = match.groupValues[1]
        if (bold.isNotEmpty()) {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
        } else {
            withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(match.groupValues[2]) }
        }
        last = match.range.last + 1
    }
    append(text.substring(last))
}

@Parcelize
private data class SukiConfirmVisuals(
    override val title: String,
    override val content: String?,
    override val isMarkdown: Boolean,
    override val isHtml: Boolean,
    override val confirm: String?,
    override val dismiss: String?,
) : ConfirmDialogVisuals

private class SukiConfirmHandle(
    private val visible: MutableState<Boolean>,
    private val scope: CoroutineScope,
    private val visualsState: MutableState<ConfirmDialogVisuals>,
    private val onConfirm: () -> Unit,
    private val onDismiss: () -> Unit,
) : ConfirmDialogHandle {

    private var awaitContinuation: CancellableContinuation<ConfirmResult>? = null

    override val isShown: Boolean get() = visible.value
    override val dialogType: String get() = "SukiConfirmDialog"
    override val visuals: ConfirmDialogVisuals get() = visualsState.value

    override fun show() {
        scope.launch { visible.value = true }
    }

    override fun hide() {
        scope.launch { visible.value = false }
    }

    override fun showConfirm(
        title: String,
        content: String?,
        markdown: Boolean,
        html: Boolean,
        confirm: String?,
        dismiss: String?,
    ) {
        scope.launch {
            visualsState.value = SukiConfirmVisuals(title, content, markdown, html, confirm, dismiss)
            visible.value = true
        }
    }

    override suspend fun awaitConfirm(
        title: String,
        content: String?,
        markdown: Boolean,
        html: Boolean,
        confirm: String?,
        dismiss: String?,
    ): ConfirmResult {
        showConfirm(title, content, markdown, html, confirm, dismiss)
        return suspendCancellableCoroutine { continuation ->
            awaitContinuation = continuation
            continuation.invokeOnCancellation { visible.value = false }
        }
    }

    /** 按钮/返回键都走这里：先收掉弹层，再把结果交回去。 */
    fun deliver(result: ConfirmResult) {
        val continuation = awaitContinuation
        awaitContinuation = null
        visible.value = false
        when (result) {
            ConfirmResult.Confirmed -> onConfirm()
            ConfirmResult.Canceled -> onDismiss()
        }
        if (continuation != null && continuation.isActive) {
            continuation.resume(result)
        }
    }
}

/** 确认框。接口与第一层的 `rememberConfirmDialog` 一致，画面是这一层的。 */
@Composable
fun rememberSukiConfirmDialog(
    onConfirm: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
): ConfirmDialogHandle {
    val visible = remember { mutableStateOf(false) }
    val visualsState = remember {
        mutableStateOf<ConfirmDialogVisuals>(
            SukiConfirmVisuals("", null, isMarkdown = false, isHtml = false, confirm = null, dismiss = null),
        )
    }
    val scope = rememberCoroutineScope()
    val currentOnConfirm by rememberUpdatedState(onConfirm)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val handle = remember {
        SukiConfirmHandle(
            visible = visible,
            scope = scope,
            visualsState = visualsState,
            onConfirm = { currentOnConfirm?.invoke() },
            onDismiss = { currentOnDismiss?.invoke() },
        )
    }
    val current = visualsState.value
    SukiDialog(
        show = visible.value,
        onDismissRequest = { handle.deliver(ConfirmResult.Canceled) },
        title = current.title.ifBlank { null },
    ) {
        val body = current.content
        if (!body.isNullOrBlank()) {
            Text(
                text = if (current.isMarkdown) sukiMarkdown(body) else AnnotatedString(body),
                fontSize = SukiType.body,
                color = Suki.colors.secondary,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val dismissText = current.dismiss
            if (dismissText != null) {
                SukiDialogAction(
                    text = dismissText,
                    modifier = Modifier.weight(1f),
                    onClick = { handle.deliver(ConfirmResult.Canceled) },
                )
            }
            SukiDialogAction(
                text = current.confirm ?: stringResource(android.R.string.ok),
                primary = true,
                modifier = Modifier.weight(1f),
                onClick = { handle.deliver(ConfirmResult.Confirmed) },
            )
        }
    }
    return handle
}

private class SukiLoadingHandle(
    private val visible: MutableState<Boolean>,
    private val scope: CoroutineScope,
) : LoadingDialogHandle {

    override val isShown: Boolean get() = visible.value
    override val dialogType: String get() = "SukiLoadingDialog"

    override fun show() {
        scope.launch { visible.value = true }
    }

    override fun hide() {
        scope.launch { visible.value = false }
    }

    override fun showLoading() = show()

    override suspend fun <R> withLoading(block: suspend () -> R): R {
        visible.value = true
        return try {
            block()
        } finally {
            visible.value = false
        }
    }
}

/** 加载框：不可关，只能等操作结束。 */
@Composable
fun rememberSukiLoadingDialog(): LoadingDialogHandle {
    val visible = remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val handle = remember { SukiLoadingHandle(visible, scope) }
    SukiDialog(
        show = visible.value,
        onDismissRequest = { },
        dismissible = false,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                color = Suki.colors.accent,
                strokeWidth = 2.dp,
            )
            Text(
                text = stringResource(R.string.processing),
                fontSize = SukiType.body,
                color = Suki.colors.ink,
            )
        }
    }
    return handle
}
