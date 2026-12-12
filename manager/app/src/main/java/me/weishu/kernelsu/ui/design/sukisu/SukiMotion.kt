package me.weishu.kernelsu.ui.design.sukisu

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import me.weishu.kernelsu.ui.design.token.LocalXcReducedMotion

/** 2π。`kotlin.math` 里没有 TAU，自己给一个。 */
private const val TAU = 6.283185307179586

/**
 * 第二 UI 层的运动令牌。
 *
 * 这一层的动效口径只有一条：**层级靠"放大/缩小"表达，方向靠"上/下"表达**。
 * 一级页与一级页之间是横向的（分页器自己负责），一级到二级是纵向的（见 [SukiTransitions]）。
 *
 * 与第一层的关系：这里不读 `XcMotion` 的任何时长/曲线，只读**系统级的"减少动态效果"开关**
 * [LocalXcReducedMotion] —— 那是一个无障碍偏好，不是视觉令牌，两层共用它才是对的。
 */
object SukiEasing {
    /** 快起慢收：落位用。 */
    val emphasized: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** 入场专用：起步就有速度，尾巴拖长。 */
    val decelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** 退场专用：先慢后快，把"离开"压进前段。 */
    val accelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /**
     * 页面转场用的落位曲线：**miuix 导航那条曲线**（SukiSU 用的就是它）。
     *
     * 一个欠阻尼弹簧的阶跃响应烘进固定时长（response 0.8 / damping 0.95）：
     * 中段很快（五分之一时长走完约 48%），尾巴拖得很长很柔，全程单调不过冲。
     * 这正是上一版"刻板"的反面 —— 之前是匀速感的淡入淡出。
     */
    val settle: Easing = SukiSettleEasing(response = 0.8f, damping = 0.95f)
}

/** 欠阻尼弹簧的阶跃响应，烘成 [Easing]（与 miuix `NavProgrammaticEasing` 同式同参）。 */
private class SukiSettleEasing(response: Float, damping: Float) : Easing {
    private val r: Float
    private val w: Float
    private val c2: Float

    init {
        val omega = TAU / response
        val k = omega * omega
        val c = damping * 2.0 * TAU / response
        w = (sqrt(4.0 * k - c * c) / 2.0).toFloat()
        r = (-c / 2.0).toFloat()
        c2 = r / w
    }

    override fun transform(fraction: Float): Float {
        val t = fraction.toDouble()
        val decay = exp(r * t)
        return (decay * (-cos(w * t) + c2 * sin(w * t)) + 1.0).toFloat()
    }
}

/** 时长（毫秒）。 */
object SukiDuration {
    /** 按压回弹。 */
    const val press = 140

    /** 行内状态切换（开关、导航选中色）。 */
    const val short = 220

    /** 卡片入场、指示器滑动。 */
    const val medium = 320

    /**
     * 页面转场：miuix 导航程序化整步的时长（500ms）。
     * 配合 [SukiEasing.settle] 一起用，才是 SukiSU 那条曲线。
     */
    const val page = 500

    /**
     * 推入时**被盖住那一页**的淡出时长。
     *
     * 这一层的页面是半透明的（要透出根层背景），被盖住的页如果还留在下面就会一直透出来
     * —— 那就是"转场残留"。所以推入时它必须很快淡到 0，返回时再淡回来。
     */
    const val coverFade = 120

    /** 数字滚动。 */
    const val count = 600

    /** 逐项入场的间隔。 */
    const val stagger = 45
}

/** 幅度常量。 */
object SukiMotion {
    /** 按下时的收缩比例。卡片是硬的，收得太狠会像橡胶。 */
    const val pressScale = 0.97f

    /** 入场时自下而上的位移（dp）。 */
    const val appearRiseDp = 16
}

/**
 * 把令牌时长翻译成这次真正该用的时长：系统要求减少动态效果时归零。
 *
 * 归零而不是缩到 1ms：`tween(0)` 在 Compose 里等于"立刻到终值"，
 * 动画仍会提交一次状态，但用户看不到中间帧。
 */
@Composable
fun sukiMillis(millis: Int): Int = if (LocalXcReducedMotion.current) 0 else millis

/** [sukiMillis] 的规格版本。 */
@Composable
fun <T> sukiSpec(
    millis: Int,
    easing: Easing = SukiEasing.emphasized,
    delayMillis: Int = 0,
): FiniteAnimationSpec<T> {
    val duration = sukiMillis(millis)
    return tween(
        durationMillis = duration,
        delayMillis = if (duration == 0) 0 else delayMillis,
        easing = easing,
    )
}

/**
 * 逐项入场：淡入 + 自下而上 [SukiMotion.appearRiseDp]。
 *
 * [index] 只用来错开时间（[SukiDuration.stagger] × index），
 * [enabled] 为 false 时**完全不挂动画层** —— 调用方在整页入场跑完后把它关掉，
 * 这样列表回滚时不会一遍遍重播。
 */
@Composable
fun Modifier.sukiAppear(index: Int = 0, enabled: Boolean = true): Modifier {
    if (!enabled) return this
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = sukiSpec(
            millis = SukiDuration.medium,
            easing = SukiEasing.decelerate,
            delayMillis = index * SukiDuration.stagger,
        ),
        label = "sukiAppear",
    )
    val rise = with(LocalDensity.current) { SukiMotion.appearRiseDp.dp.toPx() }
    return this.graphicsLayer {
        alpha = progress
        translationY = (1f - progress) * rise
    }
}

/**
 * 这一层自己的按压反馈：按下整体收缩到 [SukiMotion.pressScale]，松手回弹。
 *
 * 刻意**不**用第一层的水滴（`xWaterDropClick`）：两层要各自独立，
 * 这一层是浅色卡片，水滴那套是为深色玻璃调的反馈，混进来就又耦合了。
 */
@Composable
fun Modifier.sukiClickable(
    enabled: Boolean = true,
    onClick: () -> Unit,
): Modifier {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) SukiMotion.pressScale else 1f,
        animationSpec = sukiSpec(SukiDuration.press, SukiEasing.emphasized),
        label = "sukiPress",
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = onClick,
        )
}
