package me.weishu.kernelsu.ui.design.sukisu

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 当前用哪一层 UI。
 *
 * - [MIUIX]：现有的扁平 Xc8 面板那一层，默认值，覆盖全部页面。
 * - [SUKI]：**实验性第二层**（浅色卡片 + SukiSU 信息架构），目前只覆盖首页、设置页与
 *   手机底栏（含转场）；超级用户、模块、工具与所有二级页仍是 MIUIX。见 `artifacts/sukisu-layer-*.png`。
 *
 * 两层是**并行**的：第二层没有覆盖第一层的能力，也没有改写它的令牌；
 * 切换只决定渲染时走哪条路径，所以任何一层出问题都能立刻切回去。
 */
enum class UiLayer {
    MIUIX,
    SUKI,
    ;

    companion object {
        fun fromName(value: String?): UiLayer =
            entries.firstOrNull { it.name == value } ?: MIUIX
    }
}

/**
 * 层的持久化。
 *
 * 单独放一个 prefs 文件，不挤进 `settings` 那份 —— 设置页的键有 CI 门禁在盯
 * （`scripts/check_package_identity.py` 一类），新键混进去会让门禁跟着改。
 *
 * 进程内用 [StateFlow] 缓存：切换要立刻生效，不能等一次磁盘读。
 */
object UiLayerStore {
    private const val PREFS = "ui_layer"
    private const val KEY = "layer"

    private val flow = MutableStateFlow(UiLayer.MIUIX)
    private var loaded = false

    fun state(context: Context): StateFlow<UiLayer> {
        ensureLoaded(context)
        return flow.asStateFlow()
    }

    fun read(context: Context): UiLayer {
        ensureLoaded(context)
        return flow.value
    }

    fun write(context: Context, layer: UiLayer) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, layer.name)
            .apply()
        flow.value = layer
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        flow.value = UiLayer.fromName(
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY, null),
        )
    }
}
