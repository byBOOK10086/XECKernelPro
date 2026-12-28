package me.weishu.kernelsu.ui.design.clear

import androidx.compose.runtime.staticCompositionLocalOf
import top.yukonga.miuix.kmp.blur.LayerBackdrop

/**
 * 壁纸采样源：挂在根层壁纸 `Image` 上的 [LayerBackdrop]，经 CompositionLocal 下发全应用。
 *
 * 这是「全部组件真液态玻璃」的拓扑基础。自采样成环的判据是
 * 「消费者位于采样源的录制子树**内部**」（详见 `XGlassSurface.xGlassBody` 的注释）：
 * 页面级 backdrop 录的是滚动内容，卡体就在里面，采它必成环 → SIGSEGV；
 * 而壁纸 Image 的录制子树里**永远只有壁纸自己**——任何组件（卡体、按钮、面板、
 * 对话框内容）采它都合法，并且所见即所得：玻璃折射的正好是每张卡片身后那段壁纸。
 *
 * 值为 `null` 表示设备不支持模糊或用户关掉了模糊，消费方应走实色降级档。
 * 生产端在 `MainActivity` 根层：`rememberBlurBackdrop(enableBlur)` 建源、
 * `Modifier.layerBackdrop(...)` 挂到壁纸 Image 上。
 */
val LocalWallpaperBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

/**
 * 首页专用采样源：MIUI 8 层的面板要不要吃玻璃，由这一条单独决定。
 *
 * 为什么不直接把 [LocalWallpaperBackdrop] 全局填上：MIUI 8 换装把全应用的玻璃消费方
 * 都置成了 null（见 `MainActivity` 里 `LocalEnableBlur provides false` 的注释），
 * 一旦全局下发，安装页、模块页、设置页所有 `Card + xGlassBody` 会同时变成玻璃，
 * 那是一次全应用换肤，不是"首页 V3"。首页要柔雾，其余页保持纸质面板——两者不冲突。
 */
val LocalHomeBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

/** 只有 MIUIX 首页消费原始不透明度，其他页面保留主题的遮罩下限。 */
internal val LocalHomePanelAlpha = staticCompositionLocalOf<Float?> { null }

/**
 * 「这棵子树里的面板吃 V3 柔雾玻璃」的开关。
 *
 * 只有 MIUI 8 首页那一棵子树会 provide `true`。不用 [LocalWallpaperBackdrop] 非空当作判据，
 * 是因为 Suki 层整棵树都拿得到采样源；那样一改，Suki 层里共用的设置页/安装页面板会跟着变——
 * 这次只落首页，别把别的页面一起换了皮。
 */
val LocalFrostPanel = staticCompositionLocalOf { false }
