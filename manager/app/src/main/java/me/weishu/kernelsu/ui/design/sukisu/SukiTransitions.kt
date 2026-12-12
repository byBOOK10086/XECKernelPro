package me.weishu.kernelsu.ui.design.sukisu

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

/**
 * 一级 → 二级的转场：**几何照 SukiSU 的实现做**。
 *
 * SukiSU Nova 用的是 miuix 自带导航的 `NavTransitions.MiuixDefault`：
 *
 * - 新页从**右侧整屏滑入**（translationX：`+width → 0`）；
 * - 被盖住的页**向左视差四分之一屏**；
 * - 时长 500ms，曲线是 [SukiEasing.settle] —— 弹簧阶跃烘成的固定时长，中段快、尾巴长。
 *
 * **与 miuix 默认有一处刻意的不同**：被盖住的页我们直接淡到 0，而不是只掉 10% 透明度。
 * 因为这一层的页面是半透明的（要透出根层背景），被盖住的页留在下面就会从新页里一直透出来
 * —— 真机上就是"转场残留"。SukiSU 自己在页面透明时也是这么处理的（推入时把被盖住的页隐藏）。
 *
 * 四个函数都是 `@Composable`：NavDisplay 的 `transitionSpec` 不是 composable lambda，
 * 调用方必须先在外层把规格算好再传进去（第一层也是这么接的）。
 */
private const val Parallax = 0.25f

/** 推入时二级页的入场：从右侧整屏滑入。 */
@Composable
fun sukiPushEnter(): EnterTransition =
    slideInHorizontally(
        animationSpec = sukiSpec<IntOffset>(SukiDuration.page, SukiEasing.settle),
    ) { it }

/** 推入时一级页的退场：向左视差四分之一屏，同时很快淡到 0（不留残影）。 */
@Composable
fun sukiPushExit(): ExitTransition =
    slideOutHorizontally(
        animationSpec = sukiSpec<IntOffset>(SukiDuration.page, SukiEasing.settle),
    ) { -(it * Parallax).roundToInt() } +
        fadeOut(
            animationSpec = sukiSpec<Float>(SukiDuration.coverFade, SukiEasing.accelerate),
            targetAlpha = 0f,
        )

/** 返回时一级页的入场：从左侧四分之一屏处滑回，同时从 0 淡回来。 */
@Composable
fun sukiPopEnter(): EnterTransition =
    slideInHorizontally(
        animationSpec = sukiSpec<IntOffset>(SukiDuration.page, SukiEasing.settle),
    ) { -(it * Parallax).roundToInt() } +
        fadeIn(
            animationSpec = sukiSpec<Float>(SukiDuration.coverFade, SukiEasing.decelerate),
            initialAlpha = 0f,
        )

/** 返回时二级页的退场：向右整屏滑出。 */
@Composable
fun sukiPopExit(): ExitTransition =
    slideOutHorizontally(
        animationSpec = sukiSpec<IntOffset>(SukiDuration.page, SukiEasing.settle),
    ) { it }
