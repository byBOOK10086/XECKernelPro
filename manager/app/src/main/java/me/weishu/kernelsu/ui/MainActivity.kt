package me.weishu.kernelsu.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.animation.togetherWith
import androidx.navigation3.ui.NavDisplayTransitionEffects
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.key
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.Natives
import me.weishu.kernelsu.R
import me.weishu.kernelsu.BuildConfig
import me.weishu.kernelsu.ui.component.bottombar.MainPagerState
import me.weishu.kernelsu.ui.component.bottombar.NavigationBadgeState
import me.weishu.kernelsu.ui.component.bottombar.SideRail
import me.weishu.kernelsu.ui.component.bottombar.rememberMainPagerState
import me.weishu.kernelsu.ui.component.bottombar.useNavigationRail
import me.weishu.kernelsu.ui.component.dialog.LocalXDialogBackdrop
import me.weishu.kernelsu.ui.component.dialog.LocalXDialogHost
import me.weishu.kernelsu.ui.component.dialog.XDialogHost
import me.weishu.kernelsu.ui.component.dialog.XDialogHostState
import me.weishu.kernelsu.ui.design.clear.LocalWallpaperBackdrop
import me.weishu.kernelsu.ui.design.clear.LocalHomeBackdrop
import me.weishu.kernelsu.ui.design.clear.LocalHomePanelAlpha
import me.weishu.kernelsu.ui.design.sukisu.DockWallpaper
import me.weishu.kernelsu.ui.design.sukisu.LocalDockWallpaper
import me.weishu.kernelsu.ui.design.liquid.XDropletHost
import me.weishu.kernelsu.ui.design.panel.Xc8Dock
import me.weishu.kernelsu.ui.design.token.Xc
import me.weishu.kernelsu.ui.design.token.XcTheme
import me.weishu.kernelsu.ui.design.token.xcPageEnter
import me.weishu.kernelsu.ui.design.token.xcPageExit
import me.weishu.kernelsu.ui.design.sukisu.SukiNavBar
import me.weishu.kernelsu.ui.design.sukisu.SukiTab
import me.weishu.kernelsu.ui.design.sukisu.SukiTheme
import me.weishu.kernelsu.ui.design.sukisu.UiLayer
import me.weishu.kernelsu.ui.design.sukisu.UiLayerStore
import me.weishu.kernelsu.ui.design.sukisu.sukiPopEnter
import me.weishu.kernelsu.ui.design.sukisu.sukiPopExit
import me.weishu.kernelsu.ui.design.sukisu.sukiPushEnter
import me.weishu.kernelsu.ui.design.sukisu.sukiPushExit
import me.weishu.kernelsu.ui.navigation3.IntentDispatcher
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.navigation3.Navigator
import me.weishu.kernelsu.ui.navigation3.Route
import me.weishu.kernelsu.ui.navigation3.rememberNavigator
import me.weishu.kernelsu.ui.screen.about.AboutScreen
import me.weishu.kernelsu.ui.screen.appprofile.AppProfileScreen
import me.weishu.kernelsu.ui.screen.colorpalette.ColorPaletteScreen
import me.weishu.kernelsu.ui.screen.executemoduleaction.ExecuteModuleActionScreen
import me.weishu.kernelsu.ui.screen.flash.FlashScreen
import me.weishu.kernelsu.ui.screen.hmaoss.HmaOssScreen
import me.weishu.kernelsu.ui.screen.detect.DetectScreen
import me.weishu.kernelsu.ui.screen.home.HomeCanvasEditorScreen
import me.weishu.kernelsu.ui.screen.home.HomePager
import me.weishu.kernelsu.ui.screen.remote.RemoteAssistantScreen
import me.weishu.kernelsu.ui.screen.susfs.SusfsScreen
import me.weishu.kernelsu.ui.screen.tools.ToolsScreen
import me.weishu.kernelsu.ui.screen.theme.ThemeScreen
import me.weishu.kernelsu.ui.screen.install.InstallScreen
import me.weishu.kernelsu.ui.screen.module.ModuleActionSheet
import me.weishu.kernelsu.ui.screen.module.ModulePager
import me.weishu.kernelsu.ui.screen.module.ModuleSheetState
import me.weishu.kernelsu.ui.screen.modulerepo.ModuleRepoDetailScreen
import me.weishu.kernelsu.ui.screen.modulerepo.ModuleRepoScreen
import me.weishu.kernelsu.ui.screen.settings.SettingPager
import me.weishu.kernelsu.ui.screen.sulog.SulogScreen
import me.weishu.kernelsu.ui.screen.superuser.SuperUserPager
import me.weishu.kernelsu.ui.screen.template.AppProfileTemplateScreen
import me.weishu.kernelsu.ui.screen.templateeditor.TemplateEditorScreen
import me.weishu.kernelsu.ui.screen.wallpaper.WallpaperScreen
import me.weishu.kernelsu.ui.theme.KernelSUTheme
import me.weishu.kernelsu.ui.theme.isInDarkTheme

import me.weishu.kernelsu.ui.theme.LocalColorMode
import me.weishu.kernelsu.ui.theme.LocalEnableBlur
import me.weishu.kernelsu.ui.theme.LocalEnableFloatingBottomBar
import me.weishu.kernelsu.ui.theme.LocalEnableFloatingBottomBarBlur
import me.weishu.kernelsu.ui.theme.LocalEnableNavigationBadge
import me.weishu.kernelsu.ui.util.getSuperuserCount
import me.weishu.kernelsu.ui.util.install
import me.weishu.kernelsu.ui.util.KsuCli
import me.weishu.kernelsu.ui.util.rememberBlurBackdrop
import me.weishu.kernelsu.ui.util.BoxBlur
import me.weishu.kernelsu.ui.util.rememberContentReady
import me.weishu.kernelsu.ui.util.WallpaperStore
import me.weishu.kernelsu.ui.util.GlobalBackgroundStore
import me.weishu.kernelsu.ui.viewmodel.MainActivityViewModel
import me.weishu.kernelsu.ui.viewmodel.MainPagerConfig
import me.weishu.kernelsu.ui.viewmodel.ModuleViewModel
import me.weishu.kernelsu.ui.viewmodel.SuperUserViewModel
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.layerBackdrop

open class MainActivity : ComponentActivity() {
    private var themeTextResources: me.weishu.kernelsu.data.theme.ThemeTextResources? = null
    override fun getResources(): android.content.res.Resources {
        val original = super.getResources()
        return themeTextResources?.takeIf { it.source === original && it.configuration == original.configuration }
            ?: me.weishu.kernelsu.data.theme.ThemeTextResources(original, live = true).also { themeTextResources = it }
    }


    private val intentChannel = Channel<Intent>(capacity = Channel.BUFFERED)
    private var contentReady = false
    private var splashStartedAt = 0L
    private val splashAnimationDurationMs = 300L


    @SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        splashStartedAt = SystemClock.uptimeMillis()
        super.onCreate(savedInstanceState)
        me.weishu.kernelsu.data.theme.ThemeTextRuntime.refresh(applicationContext)
        // 自定义背景的解码只用到应用上下文：拿 Activity 会让 produceState 的闭包
        // 跨重组持有 Activity 引用，转屏时白留一份窗口。
        val appContext = applicationContext
        // 隐身入口自愈：第一版曾误停基础 MainActivity 组件（图标点击弹回桌面、
        // 内部重启流程全断），这里无条件拉回 ENABLED。XecMainActivity 继承本类，
        // 从图标打开也会走到这里。PackageManager 查询/改写放后台线程，不占冷启动
        // 主线程。
        Thread(
            { runCatching { me.weishu.kernelsu.privilege.StealthEntrance.repair(appContext) } },
            "xec-stealth-repair",
        ).apply { isDaemon = true }.start()
        splashScreen.setKeepOnScreenCondition {
            !contentReady || SystemClock.uptimeMillis() - splashStartedAt < splashAnimationDurationMs
        }

        val isManager = Natives.isManager
        // 2026-11-18 bugreport 的 ANR 根因之一：install() 会创建/探测 root shell 并同步
        // exec `xudc install`，全是阻塞调用；放在 onCreate 主线程上，冷启动一旦等 shell
        // （su 授权/驱动就绪慢）就超过 5s 判 ANR。这里挪到后台线程，首帧不再等它。
        if (isManager && Natives.kernelUAPIVersion == Natives.managerUAPIVersion) {
            Thread { runCatching { install() } }.start()
        }

        if (savedInstanceState == null) intent?.let { intentChannel.trySend(it) }

        setContent {
            var showBootSplash by rememberSaveable { mutableStateOf(true) }
            LaunchedEffect(Unit) {
                if (showBootSplash) {
                    delay(450)
                    showBootSplash = false
                }
            }
            val viewModel = viewModel<MainActivityViewModel>()
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val selectedMainPage by viewModel.selectedMainPage.collectAsStateWithLifecycle()
            val appSettings = uiState.appSettings
            val globalBackgroundStore = remember { GlobalBackgroundStore.get(appContext) }
            val globalBackground by globalBackgroundStore.settings.collectAsStateWithLifecycle()
            // Keep the decoded image keyed by name: reset/replacement cannot display stale pixels.
            val globalBitmap by produceState<Pair<String, ImageBitmap?>?>(null, globalBackground.image) {
                value = globalBackground.image to globalBackgroundStore.decode(globalBackground.image)?.asImageBitmap()
            }
            val activeGlobalBitmap = globalBitmap?.takeIf { it.first == globalBackground.image }?.second
            val globalBackgroundActive = activeGlobalBitmap != null
            val darkMode = appSettings.colorMode.isDark || (appSettings.colorMode.isSystem && isSystemInDarkTheme())
            // XEC 组件一直读固定 Xc.colors.accent，导致 keyColor / Monet 只改了
            // miuix 的少数容器槽位。这里把同一颗种子算成运行期强调色，交给
            // XcTheme 覆盖默认外观；自定义主题仍然使用主题自己的 accent。
            val dynamicAccent = remember(appSettings.keyColor, appSettings.colorMode, darkMode) {
                when {
                    appSettings.keyColor != 0 -> Color(appSettings.keyColor)
                    appSettings.colorMode.isMonet -> if (darkMode) {
                        dynamicDarkColorScheme(appContext).primary
                    } else {
                        dynamicLightColorScheme(appContext).primary
                    }
                    else -> null
                }
            }

            DisposableEffect(darkMode) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    ) { darkMode },
                    navigationBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    ) { darkMode },
                )
                window.isNavigationBarContrastEnforced = false
                onDispose { }
            }

            val navigator = rememberNavigator(Route.Main)
            val context = LocalContext.current
            val uriHandler = LocalUriHandler.current
            val systemDensity = LocalDensity.current
            val density = remember(systemDensity, uiState.pageScale) {
                Density(systemDensity.density * uiState.pageScale, systemDensity.fontScale)
            }

            CompositionLocalProvider(
                LocalUriHandler provides object : UriHandler {
                    override fun openUri(uri: String) {
                        try {
                            uriHandler.openUri(uri)
                        } catch (_: IllegalArgumentException) {
                            Toast.makeText(context, R.string.external_link_open_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                LocalNavigator provides navigator,
                LocalDensity provides density,
                LocalColorMode provides appSettings.colorMode.value,
                // 其它页面仍使用纸质面板。首页和底栏通过独立的壁纸源控制。
                LocalEnableBlur provides false,
                LocalEnableFloatingBottomBar provides uiState.enableFloatingBottomBar,
                LocalEnableFloatingBottomBarBlur provides uiState.enableFloatingBottomBarBlur,
                LocalEnableNavigationBadge provides uiState.enableNavigationBadge,
            ) {
                // XcTheme 必须包在 KernelSUTheme 外面：miuix 主题内部会重新下发
                // 一次 LocalIndication，圆角高光只有在它之内才覆盖得住。
                val activeDark = isInDarkTheme()
                val activeWallpaper = if (activeDark) uiState.wallpaperDark else uiState.wallpaperLight
                // 「背后有没有图可透」只看用户自己给的图：默认无图、纯色档、文件缺失都算没有。
                val wallpaperFilePresent = remember(activeWallpaper) {
                    activeWallpaper.isNotEmpty() &&
                        !WallpaperStore.isSolid(activeWallpaper) &&
                        WallpaperStore.fileOf(appContext, activeWallpaper).isFile
                }
                XcTheme(
                    isDark = activeDark,
                    isAmoled = appSettings.colorMode.isAmoled,
                    theme = uiState.theme,
                    accentOverride = dynamicAccent,
                    // 旧主题未写入透明度时沿用原有遮罩。首页另取手动设置的原始值。
                    componentAlpha = if (uiState.componentTransparent) 0f else (uiState.panelOpacity ?: 0) / 100f,
                    backdropPresent = globalBackgroundActive || wallpaperFilePresent,
                ) {
                    // 窗口底色跟"应用解析后的主题"走，不能交给 values / values-night：
                    // 资源里的那套只认系统深浅，而本应用的主题是用户在设置里单独选的。
                    // 系统深色 + 应用浅色时，窗口底会停在 values-night 的近黑
                    // (#0B0B0E)，页面转场、首帧、任何一层没被 Compose 盖住的边角
                    // 露出来就是一圈黑边——这是淡入淡出转场看起来"黑框"的根源。
                    // 这里每次重组都把窗口底刷成当前档的纸色，资源值只当兜底。
                    val windowBackdrop = Xc.colors.backdrop
                    SideEffect {
                        window.setBackgroundDrawable(ColorDrawable(windowBackdrop.toArgb()))
                    }
                    KernelSUTheme(appSettings = appSettings, globalBackgroundActive = globalBackgroundActive) {
                        // 对话框的玻璃要采"整个窗口"的图层，所以 backdrop 只能建在根层：
                        // 各页自己的 rememberBlurBackdrop 只覆盖那一页，而对话框宿主是
                        // 5 个 nav entry（Main / Home / SuperUser / Module / Settings）
                        // 共用的，拿不到任何单独一页的采样源。
                        // MIUI 8 换装后玻璃消费方已全部置 null（`LocalXDialogBackdrop` / `LocalWallpaperBackdrop`），
                        // 再按用户开关建 backdrop 只会白录一层帧。这里直接关掉，省掉每次重绘的录制开销。
                        val dialogBackdrop = rememberBlurBackdrop(false)
                        // 背景：**默认安装后没有任何背景图**，只有主题纸色。设计稿里的预览图
                        // 只是画给开发看的参考画面，不随包下发、也不作为默认外观。
                        // 只有用户自己导入的图片（`wallpaper_light/dark`）、纯色档或全局背景
                        // 才参与绘制；这三者与内核状态卡图完全独立。
                        val customWallpaperName = activeWallpaper
                        // 纯色档（纯白 / 纯黑）：不落盘也不解码，直接铺一层纯色。
                        val solidWallpaper = remember(customWallpaperName) {
                            WallpaperStore.solidArgb(customWallpaperName)?.let { Color(it) }
                        }
                        // 背景模糊：百分比 → 解码最长边（见 WallpaperStore.displayEdgeFor）。
                        // 刻意不用 Modifier.blur：根层壁纸是全应用玻璃的采样源，RenderEffect
                        // 会让每次采样都重跑全屏模糊，滚动直接掉帧；降采样只在换图/松手时算一次。
                        val wallpaperEdge = WallpaperStore.displayEdgeFor(uiState.wallpaperBlur)
                        // 预柔化半径：解码时就把模糊烘进小图，绘制时零成本。
                        // 低百分比时像素量超过预算会自动跳过（见 WallpaperStore.soften）。
                        val wallpaperSoften = BoxBlur.softenRadius(uiState.wallpaperBlur)
                        // 没选图、选了纯色档、文件缺失或解码失败，一律是"无图"：根层只画纸色。
                        // 换图时先清空上一帧，避免把旧图当成新图；同一张图调柔化强度时保留上一帧，
                        // 否则拖动滑杆会闪回纸色。
                        val lastFrame = remember { mutableStateOf<ImageBitmap?>(null) }
                        val lastFrameName = remember { mutableStateOf("") }
                        val wallpaperBitmap = if (solidWallpaper != null || customWallpaperName.isEmpty()) {
                            null
                        } else {
                            val decoded by produceState<ImageBitmap?>(
                                initialValue = if (lastFrameName.value == customWallpaperName) {
                                    lastFrame.value
                                } else {
                                    null
                                },
                                customWallpaperName,
                                wallpaperEdge,
                                wallpaperSoften,
                            ) {
                                val bitmap = withContext(Dispatchers.IO) {
                                    WallpaperStore.decode(
                                        WallpaperStore.fileOf(appContext, customWallpaperName),
                                        wallpaperEdge,
                                        wallpaperSoften,
                                    )?.asImageBitmap()
                                }
                                lastFrameName.value = customWallpaperName
                                lastFrame.value = bitmap
                                value = bitmap
                            }
                            decoded
                        }
                        val uiLayer by remember(context) { UiLayerStore.state(context) }
                            .collectAsStateWithLifecycle()
                        val sukiLayer = uiLayer == UiLayer.SUKI
                        val wallpaperBackdrop = rememberBlurBackdrop(sukiLayer || uiState.enableBlur)
                        val homePanelAlpha = when {
                            sukiLayer -> null
                            uiState.componentTransparent -> 0f
                            else -> uiState.panelOpacity?.let { it / 100f * (uiState.theme?.glass?.surfaceAlpha ?: 1f) }
                        }
                        val globalAlpha = globalBackground.opacity / 100f
                        val veil = Xc.colors.backdrop.copy(alpha = globalBackground.readability / 100f)
                        // 全局图片沿用原有纸色底和可读性遮罩，录制与显示共用同一份背景。
                        val globalPaper = globalBackgroundActive && customWallpaperName.isEmpty()
                        // 底栏采样的底：没图时就是主题纸色本身（默认安装后的常态），不是 null。
                        val dockBaseSolid = when {
                            globalPaper -> Xc.colors.backdrop
                            solidWallpaper != null -> solidWallpaper
                            wallpaperBitmap != null -> null
                            else -> Xc.colors.backdrop
                        }
                        val dockWallpaper = if (sukiLayer && wallpaperBackdrop != null) {
                            DockWallpaper(
                                bitmap = if (globalPaper) null else wallpaperBitmap,
                                solid = dockBaseSolid,
                                overlay = activeGlobalBitmap,
                                overlayAlpha = globalAlpha,
                                veil = veil,
                            )
                        } else null
                        val dialogHostState = remember { XDialogHostState() }

                        CompositionLocalProvider(
                            LocalXDialogHost provides dialogHostState,
                            LocalXDialogBackdrop provides null,
                            LocalWallpaperBackdrop provides if (sukiLayer) wallpaperBackdrop else null,
                            LocalHomeBackdrop provides if (sukiLayer) null else wallpaperBackdrop,
                            LocalHomePanelAlpha provides homePanelAlpha,
                            LocalDockWallpaper provides dockWallpaper,
                        ) {
                            XDropletHost {
                                IntentDispatcher(intentChannel = intentChannel)

                                val mainScreenEntry = @Composable {
                                    MainScreen(
                                        initialPage = selectedMainPage,
                                        onPageChanged = viewModel::setSelectedMainPage,
                                    )
                                }
                                // 主分页继续透出壁纸；独立子页面只铺一层轻遮罩。
                                // 根层已经画了用户自定义背景（含背景模糊/全局背景），
                                // 这里不再用 92% 实色盖死它；轻遮罩只负责让上一页不要
                                // 完全透出来，自定义背景的模糊仍然可见。
                                val pageSurface: @Composable (@Composable () -> Unit) -> Unit = { content ->
                                    Box(
                                        Modifier
                                            .fillMaxSize()
                                            .background(Xc.colors.backdrop.copy(alpha = 0.35f)),
                                    ) {
                                        content()
                                    }
                                }

                                val navDisplay = @Composable {
                                    // 转场只能在这里先算好：transitionSpec 的 lambda 不是
                                    // @Composable，里面调不了 xcPageEnter()（它要读 density
                                    // 才能把 8dp 换算成像素）。外层捕获是唯一干净的接法。
                                    val pageEnter = if (sukiLayer) sukiPushEnter() else xcPageEnter()
                                    val pageExit = if (sukiLayer) sukiPushExit() else xcPageExit()
                                    val popEnter = if (sukiLayer) sukiPopEnter() else xcPageEnter()
                                    val popExit = if (sukiLayer) sukiPopExit() else xcPageExit()
                                    NavDisplay(
                                        backStack = navigator.backStack,
                                        // 2026-11-11 第三轮：显式接管转场。
                                        // 不传的话走 miuix-navigation3-ui 的默认值 ——
                                        // 500ms 横向滑动 + 背景压暗 0.5 + 圆角裁切，
                                        // 三个数都不是我们的设计稿。设计要求是
                                        // 220–300ms + 6–10dp 的**纵向**位移。
                                        transitionSpec = { pageEnter togetherWith pageExit },
                                        popTransitionSpec = { popEnter togetherWith popExit },
                                        // 2026-11-11：必须显式关掉库默认的转场特效。
                                        //
                                        // `NavDisplayTransitionEffects.Default` 的四个默认值
                                        // （字节码实证，见 NavDisplayTransitionEffects 的
                                        // 掩码构造器）是：
                                        //   enableCornerClip = true
                                        //   dimAmount = 0.5f   ← 一层 50% 的黑纱
                                        //   blockInputDuringTransition = true
                                        //   popDirectionFollowsSwipeEdge = false
                                        // 这层黑纱的边界 = NavDisplay 的场景容器 = 页面内容区，
                                        // 生命周期 = 转场时长。用户报的「每次切页都出现、
                                        // 黑色区域跟随内容区、不到 1 秒自己消失」就是它。
                                        //
                                        // 之前库默认还是 500ms 横滑，黑纱被"内容在横向移动"
                                        // 掩盖成景深；换成 260ms 淡入淡出之后没有任何位移线索，
                                        // 它就显形为一块静止的黑矩形 + 旧页残影。
                                        //
                                        // 只关黑纱与圆角裁切，**保留** blockInputDuringTransition：
                                        // 转场期间挡输入是正确行为，去掉会让快速连点穿透到新页面。
                                        // 第一层：只关黑纱与圆角裁切（原因见上面的长注释）。
                                        // 第二层：打开圆角裁切（横向推入时新页左缘是圆的），
                                        // 但**不开压暗** —— SukiSU 那套 0.5 的黑纱在这里会变成
                                        // 旧页上一块黑影，真机上看得很清楚。
                                        transitionEffects = if (sukiLayer) {
                                            NavDisplayTransitionEffects(
                                                enableCornerClip = true,
                                                dimAmount = 0f,
                                                blockInputDuringTransition = true,
                                                popDirectionFollowsSwipeEdge = true,
                                            )
                                        } else {
                                            NavDisplayTransitionEffects(
                                                enableCornerClip = false,
                                                dimAmount = 0f,
                                                blockInputDuringTransition = true,
                                            )
                                        },
                                        entryDecorators = listOf(
                                            rememberSaveableStateHolderNavEntryDecorator(),
                                            rememberViewModelStoreNavEntryDecorator()
                                        ),
                                        onBack = {
                                            when (val top = navigator.current()) {
                                                is Route.TemplateEditor -> {
                                                    if (!top.readOnly) {
                                                        navigator.setResult("template_edit", true)
                                                    } else {
                                                        navigator.pop()
                                                    }
                                                }

                                                else -> navigator.pop()
                                            }
                                        },
                                        entryProvider = entryProvider {
                                            entry<Route.Main> { mainScreenEntry() }
                                            entry<Route.About> { pageSurface { AboutScreen() } }
                                            entry<Route.Sulog> { pageSurface { SulogScreen() } }
                                            entry<Route.ColorPalette> { pageSurface { ColorPaletteScreen() } }
                                            entry<Route.Wallpaper> { pageSurface { WallpaperScreen() } }
                                            entry<Route.HomeCanvasEditor> { pageSurface { HomeCanvasEditorScreen(onDismissRequest = navigator::pop) } }
                                            entry<Route.Themes> { pageSurface { ThemeScreen() } }
                                            entry<Route.AppProfileTemplate> { pageSurface { AppProfileTemplateScreen() } }
                                            entry<Route.TemplateEditor> { key -> pageSurface { TemplateEditorScreen(key.template, key.readOnly) } }
                                            entry<Route.AppProfile> { key -> pageSurface { AppProfileScreen(key.uid) } }
                                            entry<Route.ModuleRepo> { pageSurface { ModuleRepoScreen() } }
                                            entry<Route.ModuleRepoDetail> { key -> pageSurface { ModuleRepoDetailScreen(key.module) } }
                                            entry<Route.Install> { pageSurface { InstallScreen() } }
                                            entry<Route.Flash> { key -> pageSurface { FlashScreen(key.flashIt) } }
                                            entry<Route.ExecuteModuleAction> { key -> pageSurface { ExecuteModuleActionScreen(key.moduleId, key.fromShortcut) } }
                                            entry<Route.RemoteAssistant> { pageSurface { RemoteAssistantScreen() } }
                                            entry<Route.Detect> { pageSurface { DetectScreen() } }
                                            entry<Route.Tools> { pageSurface { ToolsScreen() } }
                                            entry<Route.HmaOss> { pageSurface { HmaOssScreen() } }
                                            entry<Route.Susfs> { pageSurface { SusfsScreen() } }
                                            entry<Route.Home> { mainScreenEntry() }
                                            entry<Route.SuperUser> { mainScreenEntry() }
                                            entry<Route.Module> { mainScreenEntry() }
                                            entry<Route.Settings> { mainScreenEntry() }
                                        }
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        // 根层 backdrop 的采样源 = 壁纸 + 全部导航内容。
                                        // 对话框**不**放进这个 Box，免得把自己也采进采样源、
                                        // 出现自采样把背景糊成一团。
                                        .then(
                                            if (dialogBackdrop != null) {
                                                Modifier.layerBackdrop(dialogBackdrop)
                                            } else {
                                                Modifier
                                            }
                                        ),
                                ) {
                                    // 只录制背景，导航和面板始终是兄弟节点，不能被采样进自身。
                                    val wallpaperModifier = Modifier.fillMaxSize().then(
                                        if (wallpaperBackdrop != null) Modifier.layerBackdrop(wallpaperBackdrop)
                                        else Modifier,
                                    )
                                    Box(wallpaperModifier) {
                                        if (globalPaper || wallpaperBitmap == null) {
                                            Box(Modifier.fillMaxSize().background(solidWallpaper ?: Xc.colors.backdrop))
                                        } else {
                                            Image(
                                                bitmap = wallpaperBitmap,
                                                contentDescription = null,
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Crop,
                                            )
                                        }
                                        if (activeGlobalBitmap != null) {
                                            Image(
                                                bitmap = activeGlobalBitmap,
                                                contentDescription = null,
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Crop,
                                                alpha = globalAlpha,
                                            )
                                            Box(Modifier.fillMaxSize().background(veil))
                                        }
                                    }
                                    // 默认没有任何背景图，根层画的就是主题纸色；只有用户自己给了
                                    // 图（自定义背景 / 纯色档 / 全局背景）才需要把容器放开成透明。
                                    val showWallpaper = globalBackgroundActive || customWallpaperName.isNotEmpty()
                                    Scaffold(
                                        containerColor = if (showWallpaper) Color.Transparent else Xc.colors.backdrop,
                                    ) {
                                        navDisplay()
                                    }
                                }

                                // 同窗口浮层靠绘制顺序盖住内容，所以必须排在 Box 之后；
                                // 排在这里才有意义——此时根层 backdrop 里已经录好了
                                // "对话框背后的那一帧"。
                                //
                                // 模块长按操作面板也挂在根层（视口固定）：它此前渲染在
                                // pager 第 2 页的子树里，会被翻页几何带走/错位——表现为
                                // "长按后不出现、切到相邻页才冒出来、按钮点不中"。
                                // 根层渲染保证面板永远盖在"当前可见的模块页"上。
                                ModuleActionSheet(
                                    module = ModuleSheetState.module,
                                    updateUrl = ModuleSheetState.updateUrl,
                                    // MIUI 8：面板改成实色 + 1px 描边，不再采玻璃
                                    backdrop = null,
                                    bottomInnerPadding = bottomBarClearPadding(),
                                    onDismissRequest = { ModuleSheetState.hide() },
                                    onExecuteAction = {
                                        ModuleSheetState.onExecuteAction?.invoke()
                                        ModuleSheetState.hide()
                                    },
                                    onOpenWebUi = {
                                        ModuleSheetState.onOpenWebUi?.invoke()
                                        ModuleSheetState.hide()
                                    },
                                    onUpdate = {
                                        ModuleSheetState.onUpdate?.invoke()
                                        ModuleSheetState.hide()
                                    },
                                    onUninstall = {
                                        ModuleSheetState.onUninstall?.invoke()
                                        ModuleSheetState.hide()
                                    },
                                    onUndoUninstall = {
                                        ModuleSheetState.onUndoUninstall?.invoke()
                                        ModuleSheetState.hide()
                                    },
                                    onAddActionShortcut = { type ->
                                        ModuleSheetState.onAddActionShortcut?.invoke(type)
                                    },
                                )
                                XDialogHost(
                                    state = dialogHostState,
                                    // MIUI 8：对话框实色，不采背景
                                    backdrop = null,
                                )
                                XecBootSplash(visible = showBootSplash)
                                SideEffect { contentReady = true }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intentChannel.trySend(intent)
    }
}

val LocalMainPagerState = staticCompositionLocalOf<MainPagerState> { error("LocalMainPagerState not provided") }

@SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
@Composable
fun MainScreen(
    initialPage: Int = 0,
    onPageChanged: (Int) -> Unit = {},
) {
    val navController = LocalNavigator.current
    val context = LocalContext.current
    val uiLayer by remember(context) { UiLayerStore.state(context) }.collectAsStateWithLifecycle()
    val enableFloatingBottomBar = LocalEnableFloatingBottomBar.current
    // Root 探测在冷启动首帧还没落定（主线程拿不到 root shell）：直接取
    // Natives.isFullFeatured() 会得到 false，底部导航只剩「设备 / 设置」两项，
    // 直到切页触发重组才补出超级用户和模块。订阅探测状态流后，后台探到 root
    // 会立刻重组；探测落定前保持乐观（按 manager/UAPI 匹配），避免"先 2 项再弹"。
    val rootReady by KsuCli.rootReady.collectAsStateWithLifecycle()
    val probeSettled by KsuCli.probeSettled.collectAsStateWithLifecycle()
    val isFullFeatured = remember(rootReady, probeSettled) {
        BuildConfig.PREVIEW_UNLOCK_ALL ||
            Natives.isFullFeatured() ||
            (!probeSettled && Natives.isManager &&
                Natives.kernelUAPIVersion == Natives.managerUAPIVersion)
    }
    val useNavigationRail = useNavigationRail(enableFloatingBottomBar) && isFullFeatured
    // 无 root / 驱动未应答时隐藏超级用户与模块两页；已保存的 1/2 页码不能
    // 让首屏落在不可达的页面里。
    val safeInitialPage = when {
        isFullFeatured -> initialPage
        initialPage == MainPagerConfig.LAST_PAGE_INDEX -> initialPage
        else -> 0
    }
    // 旧版本存过的 selected_main_page 可能越界（7 页时代存了 5/6），读出侧夹回。
    val pagerState = rememberPagerState(
        initialPage = safeInitialPage.coerceIn(0, MainPagerConfig.LAST_PAGE_INDEX),
        pageCount = { MainPagerConfig.PAGE_COUNT },
    )
    val mainPagerState = rememberMainPagerState(
        pagerState = pagerState,
        animatePageChanges = !useNavigationRail,
    )
    var userScrollEnabled by remember(isFullFeatured) { mutableStateOf(isFullFeatured) }

    val enableNavigationBadge = LocalEnableNavigationBadge.current
    val badgeEnabled = enableNavigationBadge && isFullFeatured
    val moduleViewModel = viewModel<ModuleViewModel>()
    val moduleUiState by moduleViewModel.uiState.collectAsStateWithLifecycle()

    val superUserViewModel = viewModel<SuperUserViewModel>()
    val grantedUidCount by remember(superUserViewModel) {
        superUserViewModel.uiState
            .map { state -> state.groupedApps.count { it.anyAllowSu } }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(0)

    var startupPreloadStarted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(isFullFeatured) {
        if (!isFullFeatured || startupPreloadStarted) {
            return@LaunchedEffect
        }

        // 首帧先让首页完成组合与绘制，再开始后台预载：开机同时起 root shell、模块列表
        // 与更新检查会和首页自己的探测互相争抢，表现为进管理器很久才出内容。
        delay(800)
        // 受限授权（exec 白名单）与 per-app uname 身份开机重放：内核表重启
        // 即空，从持久层推回。幂等；失败（老内核不认识 ioctl）不阻塞启动流程。
        // ksuApp：此处上下文不是 Activity 接收者，applicationContext 解析不到。
        withContext(Dispatchers.IO) {
            runCatching { me.weishu.kernelsu.privilege.ExecPolicyStore.pushAll(me.weishu.kernelsu.ksuApp) }
            runCatching { me.weishu.kernelsu.privilege.UtsSpoofStore.pushAll(me.weishu.kernelsu.ksuApp) }
        }

        moduleViewModel.initializePreferences()
        val moduleState = moduleViewModel.uiState.value
        if (!moduleState.hasLoaded) {
            if (!moduleState.isRefreshing) moduleViewModel.fetchModuleList()
            moduleViewModel.uiState.first { it.hasLoaded }
        }
        moduleViewModel.syncModuleUpdateInfo(moduleViewModel.uiState.value.modules)
        startupPreloadStarted = true
        // 超级用户应用列表不再在冷启动时全量扫描（KsuService 绑定 + 遍历所有包 + 读图标/
        // profile，且曾经 waitRootShell 20s × 3 次重试）；底栏徽标走内核 allowlist 的
        // getSuperuserCount()，页面本身在切到超级用户页时由 SuperUserPager 按需加载。
    }

    // Loading the app list just for a badge is too expensive; read the kernel allowlist instead.
    var superuserCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(badgeEnabled, grantedUidCount) {
        superuserCount = if (badgeEnabled) withContext(Dispatchers.IO) { getSuperuserCount() } else 0
    }

    val navigationBadge = if (badgeEnabled) {
        NavigationBadgeState(
            superuserCount = superuserCount,
            moduleEnabledCount = moduleUiState.modules.count { it.enabled },
            moduleUpdatableCount = moduleUiState.updateInfo.count { it.value.downloadUrl.isNotBlank() },
        )
    } else {
        NavigationBadgeState()
    }
    val settledPage = mainPagerState.pagerState.settledPage
    LaunchedEffect(settledPage) {
        onPageChanged(settledPage)
    }

    val currentPage = mainPagerState.pagerState.currentPage
    LaunchedEffect(currentPage) {
        mainPagerState.syncPage()
    }

    // 底栏实测高度（px）。见下方 pagerContent 处的说明：内容区底部余量要用它兜底。
    var dockHeightPx by remember { mutableIntStateOf(0) }


    MainScreenBackHandler(mainPagerState, navController)

    CompositionLocalProvider(
        LocalMainPagerState provides mainPagerState
    ) {
        val contentReady = rememberContentReady()
        val pagerContent = @Composable { bottomInnerPadding: Dp ->
            // 旧的底栏/玻璃采样链已删除：不再为不存在的消费者录制整页 layer。
            HorizontalPager(
                modifier = Modifier,
                state = mainPagerState.pagerState,
                // 冷启动只预组合相邻一页；3 会把 4 个主分页一次性全部组合（每个都是重
                // 布局 + 大量半透明面板），首帧 composition 被拖长、splash 迟迟不撤。
                beyondViewportPageCount = if (contentReady) 1 else 0,
                overscrollEffect = null,
                userScrollEnabled = userScrollEnabled && !mainPagerState.isGestureLocked,
            ) { page ->
                Box(Modifier) {
                    val isCurrentPage = page == settledPage
                    when (page) {
                        0 -> if (contentReady || isCurrentPage) HomePager(navController, bottomInnerPadding, isCurrentPage)
                        1 -> if (contentReady || isCurrentPage) SuperUserPager(navController, bottomInnerPadding, isCurrentPage)
                        2 -> if (contentReady || isCurrentPage) ModulePager(bottomInnerPadding, isCurrentPage)
                        3 -> if (contentReady || isCurrentPage) SettingPager(navController, bottomInnerPadding, isCurrentPage)
                    }
                }
            }
        }

        if (useNavigationRail) {
            val startInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Start)
            val navBarBottomPadding = WindowInsets.systemBars.asPaddingValues().calculateBottomPadding()

            Scaffold(containerColor = Color.Transparent) { _ ->
                Row {
                    SideRail(navigationBadge)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .consumeWindowInsets(startInsets)
                    ) {
                        pagerContent(navBarBottomPadding)
                    }
                }
            }
        } else {
            // 第二层：底栏换成第二层自己的胶囊导航，四个主分页共用一根；
            // 第一层那根 Xc8Dock 整根让开 —— 两根叠在一起真机上就是这么露出来的。
            val navBarBottomPadding = WindowInsets.systemBars.asPaddingValues().calculateBottomPadding()
            val sukiTabs = remember(isFullFeatured) {
                if (isFullFeatured) SukiTab.entries else listOf(SukiTab.Device, SukiTab.Settings)
            }
            val bottomBar = @Composable {
                if (uiLayer == UiLayer.SUKI) {
                    SukiTheme(isDark = isInDarkTheme()) {
                        SukiNavBar(
                            selected = when (currentPage) {
                                1 -> SukiTab.SuperUser
                                2 -> SukiTab.Module
                                3 -> SukiTab.Settings
                                else -> SukiTab.Device
                            },
                            onSelect = { tab ->
                                // 主 pager 只有 4 页（设备 / 超级用户 / 模块 / 设置）；
                                // BottomBarDestination 里还留着已降级成二级页的 Detect，
                                // 用它的 ordinal 会把「设置」指到不存在的第 5 页。
                                mainPagerState.animateToPage(
                                    when (tab) {
                                        SukiTab.Device -> 0
                                        SukiTab.SuperUser -> 1
                                        SukiTab.Module -> 2
                                        SukiTab.Settings -> MainPagerConfig.LAST_PAGE_INDEX
                                    },
                                )
                            },
                            tabs = sukiTabs,
                            modifier = Modifier
                                .padding(bottom = navBarBottomPadding + 12.dp)
                                .onSizeChanged { dockHeightPx = it.height },
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        // 2026-11-08：五格等宽 tab → 两席 + 控制台（见 Xc8Dock）。
                        // 页面索引不动，所以超级用户 / 检测 / 设置仍然可达，只是入口收进控制台。
                        Xc8Dock(
                            selectedPage = mainPagerState.selectedPage,
                            onSelectPage = { page -> mainPagerState.animateToPage(page) },
                            moduleBadge = navigationBadge.moduleUpdatableCount
                                .takeIf { it > 0 } ?: navigationBadge.moduleEnabledCount,
                            superuserCount = navigationBadge.superuserCount,
                            fullFeatured = isFullFeatured,
                            floating = enableFloatingBottomBar,
                            // V3 柔雾托盘：MainScreen 是 NavEntry，拿不到合成处那个局部变量，
                            // 走根层下发的 LocalHomeBackdrop（非 Suki 层才有值）。
                            backdrop = LocalHomeBackdrop.current,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .onSizeChanged { dockHeightPx = it.height },
                        )
                    }
                }
            }

            Scaffold(
                bottomBar = bottomBar,
                containerColor = Color.Transparent,
            ) { innerPadding ->
                // 2026-11-11 第三轮：内容区底部安全余量取「Scaffold 给的值」与
                // 「底栏实测高度」的**较大者**。
                //
                // 悬浮底栏是自绘的：理论上 Scaffold 的 bottomBar 槽已经把它算进
                // innerPadding，但这条链只要有一环不成立（Scaffold 实现差异、
                // bottomBar 里套了 align/offset 之类的装饰），最后一行就会被压在
                // 托盘下面 —— 而且**从代码上看不出来是哪儿算错了**。真机反馈的
                // 「安全状态列表被挡」就是这一类。直接把高度量一次，依赖就断了。
                val measured = with(LocalDensity.current) { dockHeightPx.toDp() }
                pagerContent(maxOf(innerPadding.calculateBottomPadding(), measured))
            }
        }
    }
}


/** 模块操作面板贴底时为底栏让位：导航栏 inset + 底栏高度（含悬浮 margin）的安全余量。 */
@Composable
private fun bottomBarClearPadding(): Dp =
    // 2026-11-11：96dp 在悬浮底栏下会让最后一行被压在导航条上（安全状态列表被挡）。
    // 悬浮栏本体 56–64dp + 上下留白，112dp 才能保证滚到底时最后一项完整可见。
    WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 112.dp

@Composable
private fun MainScreenBackHandler(
    mainState: MainPagerState,
    navController: Navigator,
) {    val isPagerBackHandlerEnabled by remember {
        derivedStateOf {
            navController.current() is Route.Main && navController.backStackSize() == 1 && mainState.selectedPage != 0
        }
    }

    val navEventState = rememberNavigationEventState(NavigationEventInfo.None)

    NavigationBackHandler(
        state = navEventState,
        isBackEnabled = isPagerBackHandlerEnabled,
        onBackCompleted = {
            mainState.animateToPage(0)
        }
    )
}
