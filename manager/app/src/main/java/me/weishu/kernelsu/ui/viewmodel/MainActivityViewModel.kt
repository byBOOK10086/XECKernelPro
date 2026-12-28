package me.weishu.kernelsu.ui.viewmodel

import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.weishu.kernelsu.data.repository.SettingsRepository
import me.weishu.kernelsu.data.repository.SettingsRepositoryImpl
import me.weishu.kernelsu.data.theme.ThemeRepository
import me.weishu.kernelsu.data.theme.ThemeResolver
import me.weishu.kernelsu.ksuApp
import me.weishu.kernelsu.ui.theme.ThemeController

class MainActivityViewModel(
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val prefs = ksuApp.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val settingRepo: SettingsRepository = SettingsRepositoryImpl()
    private val mainPageState = MainPageState(savedStateHandle)
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key in observedKeys) {
            _uiState.value = readUiState()
        }
    }

    private val _uiState = MutableStateFlow(readUiState())
    val uiState: StateFlow<MainActivityUiState> = _uiState.asStateFlow()
    val selectedMainPage: StateFlow<Int> = mainPageState.selectedPage

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    override fun onCleared() {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun setSelectedMainPage(page: Int) {
        mainPageState.updateSelectedPage(page)
    }

    private fun readUiState(): MainActivityUiState {
        return MainActivityUiState(
            appSettings = ThemeController.getAppSettings(),
            pageScale = settingRepo.pageScale,
            enableBlur = settingRepo.enableBlur,
            enableFloatingBottomBar = settingRepo.enableFloatingBottomBar,
            enableFloatingBottomBarBlur = settingRepo.enableFloatingBottomBarBlur,
            enableNavigationBadge = settingRepo.enableNavigationBadge,
            componentTransparent = settingRepo.componentTransparent,
            panelOpacity = settingRepo.panelOpacity.takeIf { prefs.contains("panel_opacity") },
            wallpaperLight = settingRepo.wallpaperLight,
            wallpaperDark = settingRepo.wallpaperDark,
            heroLight = settingRepo.heroLight,
            heroDark = settingRepo.heroDark,
            wallpaperBlur = settingRepo.wallpaperBlur,
            // 主题：按 id 读一次本地主题包并解析成令牌。ThemeResolver 内部有"同一个 id 不重复
            // 读盘"的缓存，所以这个监听回调（每次外观设置变化都会进来）不会反复做磁盘 IO。
            theme = ThemeResolver.active(ksuApp),
        )
    }

    private companion object {
        val observedKeys = setOf(
            "color_mode",
            "key_color",
            "color_style",
            "color_spec",
            "page_scale",
            "enable_blur",
            "enable_floating_bottom_bar",
            "enable_floating_bottom_bar_blur",
            "enable_navigation_badge",
            // 组件透明：开关一动整树立刻重组，不需要重启。
            "component_transparent",
            "panel_opacity",
            // 自定义背景：选完图要立刻换掉根层壁纸（没有图时根层就是主题纸色）。
            "wallpaper_light",
            "wallpaper_dark",
            // 内核卡图：换图要立刻换掉首屏那张卡，同样走设置监听这条线。
            "hero_light",
            "hero_dark",
            // 背景模糊拖动条：松手即生效，同样不需要重启。
            "wallpaper_blur",
            // 主题：应用/换掉/恢复默认都要立刻整树刷新。
            ThemeRepository.KEY_ACTIVE,
            ThemeRepository.KEY_REVISION,
        )
    }
}

private const val SELECTED_MAIN_PAGE_KEY = "selected_main_page"

private class MainPageState(
    private val savedStateHandle: SavedStateHandle,
) {
    val selectedPage: StateFlow<Int> = savedStateHandle.getStateFlow(SELECTED_MAIN_PAGE_KEY, 0)

    fun updateSelectedPage(page: Int) {
        savedStateHandle[SELECTED_MAIN_PAGE_KEY] = MainPagerConfig.coercePage(page)
    }
}

object MainPagerConfig {
    /**
     * 7 → 5（2026-10-06）：底栏收敛——终端并入设置页入口卡。
     * 4 → 5（2026-11-08）：检测页按 MIUI 8 原型重新立起来。
     * 5 → 4（2026-12）：检测页降级为二级页面，主 pager 只保留
     * 设备 / 超级用户 / 模块 / 设置；底栏直达设置时不再扫过检测页。
     *
     * 旧版本存过的 selected_main_page 会被 [coercePage] 夹回范围；旧索引 4
     * （设置）自动落到新索引 3，旧索引 3（检测）会落到设置页——可接受的纯 UI
     * 偏好迁移，没有数据副作用。
     */
    const val PAGE_COUNT = 4
    const val LAST_PAGE_INDEX = PAGE_COUNT - 1

    fun coercePage(page: Int): Int = page.coerceIn(0, LAST_PAGE_INDEX)
}
