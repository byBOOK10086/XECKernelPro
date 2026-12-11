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
 * 一级 → 二级的转场：**照 SukiSU 的实现做**。
 *
 * SukiSU Nova 用的是 miuix 自带导航的 `NavTransitions.MiuixDefault`，几何是：
 *
 * - 新页从**右侧整屏滑入**（translationX：`+width → 0`）；
 * - 被盖住的页**向左视差四分之一屏**，而且只掉 10% 透明度（不是淡出，是"退到后面"）；
 * - 圆角裁切与 0.5 的压暗**不在转场里**，由 NavDisplay 的 effects 层提供（见 MainActivity）；
 * - 时长 500ms，曲线是 [SukiEasing.settle] —— 弹簧阶跃烘成的固定时长，中段快、尾巴长。
 *
 * 上一版是"旧页先淡出、新页再淡入"的两段式：残影是没有了，但全程没有位移线索，
 * 看起来就是一次换页，所以刻板。这一版是手指感的横向推入。
 *
 * 四个函数都是 `@Composable`：NavDisplay 的 `transitionSpec` 不是 composable lambda，
 * 调用方必须先在外层把规格算好再传进去（第一层也是这么接的）。
 */
private const val Parallax = 0.25f
private const val CoveredAlpha = 0.9f

/** 推入时二级页的入场：从右侧整屏滑入。 */
@Composable
fun sukiPushEnter(): EnterTransition =
    slideInHorizontally(
        animationSpec = sukiSpec<IntOffset>(SukiDuration.page, SukiEasing.settle),
    ) { it }

/** 推入时一级页的退场：向左视差四分之一屏，只掉一成透明度。 */
@Composable
fun sukiPushExit(): ExitTransition =
    slideOutHorizontally(
        animationSpec = sukiSpec<IntOffset>(SukiDuration.page, SukiEasing.settle),
    ) { -(it * Parallax).roundToInt() } +
        fadeOut(
            animationSpec = sukiSpec<Float>(SukiDuration.page, SukiEasing.settle),
            targetAlpha = CoveredAlpha,
        )

/** 返回时一级页的入场：从左侧四分之一屏处滑回。 */
@Composable
fun sukiPopEnter(): EnterTransition =
    slideInHorizontally(
        animationSpec = sukiSpec<IntOffset>(SukiDuration.page, SukiEasing.settle),
    ) { -(it * Parallax).roundToInt() } +
        fadeIn(
            animationSpec = sukiSpec<Float>(SukiDuration.page, SukiEasing.settle),
            initialAlpha = CoveredAlpha,
        )

/** 返回时二级页的退场：向右整屏滑出。 */
@Composable
fun sukiPopExit(): ExitTransition =
    slideOutHorizontally(
        animationSpec = sukiSpec<IntOffset>(SukiDuration.page, SukiEasing.settle),
    ) { it }
