package me.weishu.kernelsu.ui.screen.home

import android.content.Intent
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.R
import com.xecpro.kernel.XecMagicaService
import me.weishu.kernelsu.data.cloud.CloudAnnouncementRepository
import me.weishu.kernelsu.data.home.HomeCanvasStore
import me.weishu.kernelsu.ui.component.bottombar.BottomBarDestination
import me.weishu.kernelsu.ui.component.dialog.rememberLoadingDialog
import me.weishu.kernelsu.ui.navigation3.Navigator
import me.weishu.kernelsu.ui.navigation3.Route
import me.weishu.kernelsu.ui.LocalMainPagerState
import me.weishu.kernelsu.ui.screen.tools.KeyboxAutoUpdater
import me.weishu.kernelsu.ui.viewmodel.HomeViewModel
import me.weishu.kernelsu.ui.viewmodel.MainPagerConfig
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun HomePager(
    navigator: Navigator,
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    val viewModel = viewModel<HomeViewModel>()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val mainPagerState = LocalMainPagerState.current
    val loadingDialog = rememberLoadingDialog()
    val scope = rememberCoroutineScope()
    val latestIsCurrentPage by rememberUpdatedState(isCurrentPage)
    val initialResumeHandled = rememberSaveable { mutableStateOf(false) }
    var announcement by remember { mutableStateOf<CloudAnnouncementRepository.Announcement?>(null) }
    val customCanvas by remember(context) { HomeCanvasStore.state(context) }.collectAsStateWithLifecycle()

    // 云端公告 + 自动下拉最新 Yurikey：都只在本进程首次进入首页时做一次，
    // 失败静默（公告/密钥箱不能影响首页可用性）。
    LaunchedEffect(Unit) {
        CloudAnnouncementRepository.fetchPending()?.let { item ->
            CloudAnnouncementRepository.markSeen(item.id)
            announcement = item
        }
        KeyboxAutoUpdater.maybeUpdate(context)
    }

    var hasActivated by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(isCurrentPage) {
        if (isCurrentPage && !hasActivated) {
            hasActivated = true
            viewModel.refresh()
        }
    }

    LifecycleResumeEffect(Unit) {
        if (initialResumeHandled.value && latestIsCurrentPage) {
            viewModel.refresh()
        }
        initialResumeHandled.value = true
        onPauseOrDispose { }
    }

    val actions = HomeActions(
        onInstallClick = { navigator.push(Route.Install) },
        onOpenUrl = uriHandler::openUri,
        onJailbreakClick = {
            loadingDialog.showLoading()
            context.startService(Intent(context, XecMagicaService::class.java))
            // Manager will be force-stopped and restarted by late-load on success.
            // If that doesn't happen within timeout, jailbreak likely failed.
            scope.launch(Dispatchers.IO) {
                delay(30_000.milliseconds)
                withContext(Dispatchers.Main) {
                    loadingDialog.hide()
                    Toast.makeText(context, R.string.jailbreak_timeout, Toast.LENGTH_LONG).show()
                }
            }
        },
        // 底栏第 0 页 → 第 1 页（超级用户）。用分页状态而不是 push 一条路由：
        // 超级用户不是一个能"返回"的独立页面，它就是底栏那一页。
        onOpenSuperuser = { mainPagerState.animateToPage(1) },
        onOpenSulog = { navigator.push(Route.Sulog) },
        onRefresh = { viewModel.refresh() },
    )

    HomePagerMiuix(
        state = uiState,
        actions = actions,
        bottomInnerPadding = bottomInnerPadding,
        customCanvas = customCanvas,
        onOpenModules = { mainPagerState.animateToPage(BottomBarDestination.Module.ordinal) },
    )

    announcement?.let { item ->
        CloudAnnouncementDialog(
            announcement = item,
            onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
            onDismiss = { announcement = null },
        )
    }
}
