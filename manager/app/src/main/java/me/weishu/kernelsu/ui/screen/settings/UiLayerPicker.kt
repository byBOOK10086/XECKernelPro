package me.weishu.kernelsu.ui.screen.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.weishu.kernelsu.R
import me.weishu.kernelsu.ui.design.sukisu.UiLayer
import me.weishu.kernelsu.ui.design.sukisu.UiLayerStore
import me.weishu.kernelsu.ui.design.token.Xc
import kotlin.math.roundToInt

/**
 * 界面风格切换：**点哪儿弹哪儿**的 M3 Expressive 悬浮菜单，不再推一整页。
 *
 * 之前是一个独立页面（`MiuiXScreen`）：两层各画各的骨架，点进去整页换掉，
 * 切层时版心、字阶、卡片语言一起跳，视觉上就是"换了个 App"。
 * 现在改成在点击位置弹出的 Material 3 Expressive 浮层：
 *
 * * 位置：菜单锚在**手指落点**（[TapPopupPositionProvider]），不是行首；
 * * 形态：expressive 圆角 + 阴影的悬浮面，里面是标准 `DropdownMenuItem`；
 * * 行为：选中立刻写 [UiLayerStore]，整个树自己重画，不需要返回键。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun UiLayerPicker(content: @Composable (open: () -> Unit) -> Unit) {
    val context = LocalContext.current
    val current by remember(context) { UiLayerStore.state(context) }.collectAsStateWithLifecycle()
    var expanded by remember { mutableStateOf(false) }
    var tap by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier = Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    // Initial pass 在行自己的 clickable 之前拿到按下点；不消费事件，
                    // 行点击照常工作。Popup 锚点用这个坐标，不再用上一次的零值。
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press) {
                        tap = event.changes.first().position
                    }
                }
            }
        },
    ) {
        content { expanded = true }
        if (expanded) {
            Popup(
                popupPositionProvider = TapPopupPositionProvider(tap),
                onDismissRequest = { expanded = false },
                properties = PopupProperties(focusable = true),
            ) {
                MaterialExpressiveTheme(motionScheme = MotionScheme.expressive()) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = Xc.colors.surface,
                        tonalElevation = 0.dp,
                        shadowElevation = 12.dp,
                    ) {
                        Column(modifier = Modifier.padding(vertical = 8.dp)) {
                            UiLayer.entries.forEach { layer ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = stringResource(layer.labelRes()),
                                            color = Xc.colors.text,
                                        )
                                    },
                                    onClick = {
                                        expanded = false
                                        UiLayerStore.write(context, layer)
                                    },
                                    trailingIcon = {
                                        if (layer == current) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = Xc.colors.accent,
                                            )
                                        }
                                    },
                                    colors = MenuDefaults.itemColors(
                                        textColor = Xc.colors.text,
                                        trailingIconColor = Xc.colors.accent,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun UiLayer.labelRes(): Int = when (this) {
    UiLayer.MIUIX -> R.string.settings_miuix
    UiLayer.SUKI -> R.string.settings_suki
}

/** 把浮层钉在手指落点（锚点左上角 + 落点偏移），并保证不飞出窗口。 */
private class TapPopupPositionProvider(private val tap: Offset) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = if (tap != Offset.Zero) {
            anchorBounds.left + tap.x.roundToInt()
        } else {
            // Pointer 坐标偶发拿不到时，至少把菜单居中到被点击的那一行，而不是贴左边缘。
            anchorBounds.left + ((anchorBounds.width - popupContentSize.width) / 2)
        }
        val y = if (tap != Offset.Zero) {
            anchorBounds.top + tap.y.roundToInt()
        } else {
            anchorBounds.bottom
        }
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        return IntOffset(x.coerceIn(0, maxX), y.coerceIn(0, maxY))
    }
}
