package me.weishu.kernelsu.ui.screen.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.weishu.kernelsu.ui.component.rebootlistpopup.RebootListPopupMiuix
import me.weishu.kernelsu.ui.component.dialog.rememberConfirmDialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.R
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import me.weishu.kernelsu.ui.design.sukisu.SukiDuration
import me.weishu.kernelsu.ui.design.sukisu.SukiEasing
import me.weishu.kernelsu.ui.design.sukisu.sukiAppear
import me.weishu.kernelsu.ui.design.sukisu.sukiClickable
import me.weishu.kernelsu.ui.design.sukisu.sukiSpec
import me.weishu.kernelsu.ui.design.sukisu.sukiSurface
import me.weishu.kernelsu.ui.design.sukisu.Suki
import me.weishu.kernelsu.ui.design.sukisu.SukiCard
import me.weishu.kernelsu.ui.design.sukisu.SukiNavBar
import me.weishu.kernelsu.ui.design.sukisu.SukiPageScaffold
import me.weishu.kernelsu.ui.design.sukisu.SukiRow
import me.weishu.kernelsu.ui.design.sukisu.SukiSectionLabel
import me.weishu.kernelsu.ui.design.sukisu.SukiSpace
import me.weishu.kernelsu.ui.design.sukisu.SukiTab
import me.weishu.kernelsu.ui.design.sukisu.SukiTag
import me.weishu.kernelsu.ui.design.sukisu.SukiTone
import me.weishu.kernelsu.ui.design.sukisu.SukiTrailing
import me.weishu.kernelsu.ui.design.sukisu.SukiType
import me.weishu.kernelsu.ui.design.sukisu.SukiWarning
import me.weishu.kernelsu.ui.util.getSuperuserCount
import me.weishu.kernelsu.ui.viewmodel.ModuleViewModel

/**
 * 第二 UI 层的首页。
 *
 * 形态照 `artifacts/sukisu-layer-01-home.png`：状态卡（药丸 + 主标题 + 副标题 + 三格统计）、
 * 设备卡（内核 / TEE 引擎 / 型号）、安全卡（SELinux / SUSFS / Seccomp / 启动状态）。
 *
 * 与 [HomePagerMiuix] 的关系：**同一份数据、同一组回调**，只是换一套呈现。
 * 这里的任何取值都不新造 —— 状态卡文案沿用 [HomeStatItem.kt] 与 hero 那套 when，
 * 设备/安全两卡直接读 [HomeUiState] 的既有字段。
 *
 * 已知边界：
 * - 自定义首页画布（[HomeCanvasStore]）只在第一层生效；调用方在有存档时不会走这一层。
 * - 底部导航暂时画在页面里，等其余主分页搬过来后应上移到壳层（见 [SukiPageScaffold]）。
 */
@Composable
fun HomePagerSuki(
    state: HomeUiState,
    actions: HomeActions,
    bottomInnerPadding: Dp,
    modifier: Modifier = Modifier,
) {
    var showSelinuxGuard by rememberSaveable { mutableStateOf(false) }

    // 整页入场只播一次：跑完就把 sukiAppear 关掉，之后列表回滚不再重播。
    var appearDone by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay((SukiDuration.medium + SukiDuration.stagger * 5 + 120).toLong())
        appearDone = true
    }

    // 统计三格的数据源与第一层完全一致：授权数问内核驱动，模块数复用 MainScreen
    // 已经预载过的那个 ModuleViewModel 实例（同一 NavEntry 的 ViewModelStore），
    // 既不起新 shell，也不会出现两份计数。hasLoaded 之前一律当"未知"，不能当 0。
    val rootGrantCount by produceState(
        initialValue = 0,
        key1 = state.ksuVersion,
        key2 = state.isRootAvailable,
    ) {
        value = if (state.ksuVersion == null) {
            0
        } else {
            withContext(Dispatchers.IO) { runCatching { getSuperuserCount() }.getOrDefault(0) }
        }
    }
    val moduleViewModel = viewModel<ModuleViewModel>()
    val moduleState by moduleViewModel.uiState.collectAsStateWithLifecycle()
    val statInputs = HomeStatInputs(
        state = state,
        rootGrantCount = rootGrantCount,
        moduleTotal = if (moduleState.hasLoaded) moduleState.modules.size else null,
        moduleEnabled = if (moduleState.hasLoaded) moduleState.modules.count { it.enabled } else null,
    )
    SukiPageScaffold(
        bottomPadding = bottomInnerPadding,
        modifier = modifier,
    ) { contentPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = SukiSpace.page),
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(SukiSpace.cardGap),
        ) {
            item {
                SukiBrandBarWithActions(
                    onRefresh = actions.onRefresh,
                    modifier = Modifier.sukiAppear(index = 0, enabled = !appearDone),
                )
            }

            // 异常态永远排在最前：它们才是这一屏唯一需要立刻处理的东西。
            item {
                Column(
                    modifier = Modifier.sukiAppear(index = 1, enabled = !appearDone),
                    verticalArrangement = Arrangement.spacedBy(SukiSpace.cardGap),
                ) {
                    if (state.showManagerPrBuildWarning) {
                        SukiWarning(stringResource(R.string.home_pr_build_warning))
                    } else if (state.showKernelPrBuildWarning) {
                        SukiWarning(stringResource(R.string.home_pr_kernel_warning))
                    }
                    if (state.showGkiWarning) {
                        SukiWarning(stringResource(R.string.home_gki_warning))
                    }
                    if (state.requiresNewKernel) {
                        SukiWarning(
                            text = stringResource(
                                if (state.lkmMode == true) {
                                    R.string.require_kernel_version
                                } else {
                                    R.string.require_kernel_version_gki
                                },
                            ),
                            tone = SukiTone.Danger,
                            onClick = if (state.lkmMode == true) actions.onInstallClick else null,
                        )
                    }
                    if (state.requiresNewManager) {
                        SukiWarning(
                            text = stringResource(R.string.require_manager_version),
                            tone = SukiTone.Danger,
                        )
                    }
                    if (state.showLkmUpdate) {
                        SukiWarning(
                            text = stringResource(R.string.home_lkm_update_available),
                            onClick = actions.onInstallClick,
                        )
                    }
                    if (state.showRootWarning) {
                        SukiWarning(
                            text = stringResource(R.string.grant_root_failed),
                            tone = SukiTone.Danger,
                        )
                    }
                    if (state.showDaemonMissingWarning) {
                        SukiWarning(
                            text = stringResource(R.string.home_daemon_missing),
                            tone = SukiTone.Danger,
                        )
                    }
                    if (state.showDaemonUnknownWarning) {
                        SukiWarning(
                            text = stringResource(R.string.home_daemon_unknown),
                            tone = SukiTone.Neutral,
                            onClick = actions.onRefresh,
                        )
                    }
                }
            }

            if (state.hasUpdate) {
                item {
                    SukiUpdateCard(
                        state = state,
                        actions = actions,
                    )
                }
            }

            item {
                SukiStatusCard(
                    state = state,
                    inputs = statInputs,
                    onInstall = actions.onInstallClick,
                    onJailbreak = actions.onJailbreakClick,
                    modifier = Modifier.sukiAppear(index = 2, enabled = !appearDone),
                )
            }

            item {
                SukiSectionLabel(
                    text = stringResource(R.string.home_section_device),
                    modifier = Modifier.sukiAppear(index = 3, enabled = !appearDone),
                )
                SukiCard(modifier = Modifier.sukiAppear(index = 3, enabled = !appearDone)) {
                    SukiRow(
                        title = stringResource(R.string.home_kernel),
                        value = if (state.kernelVersion.major >= 0) {
                            state.kernelVersion.toString()
                        } else {
                            "—"
                        },
                        leading = Icons.Rounded.DeveloperBoard,
                        divider = false,
                    )
                    // 值必须来自真实探针：无 root / 探针未落定时不能继续报「内置 · OMK」。
                    SukiRow(
                        title = stringResource(R.string.home_tee_engine),
                        value = when {
                            !state.isRootAvailable -> stringResource(R.string.home_tee_engine_unknown)
                            state.teeHealthy == true -> stringResource(R.string.home_tee_engine_value)
                            state.teeHealthy == false -> if (state.teeHealthIssues.isEmpty()) {
                                stringResource(R.string.home_tee_engine_inactive)
                            } else {
                                stringResource(R.string.home_tee_engine_unhealthy, state.teeHealthIssues.first())
                            }
                            else -> stringResource(R.string.home_tee_engine_unknown)
                        },
                        leading = Icons.Rounded.Security,
                    )
                    SukiRow(
                        title = stringResource(R.string.home_device_model),
                        value = state.systemInfo.deviceModel,
                        leading = Icons.Rounded.Smartphone,
                        trailing = SukiTrailing.None,
                        divider = false,
                    )
                }
            }

            item {
                SukiSectionLabel(
                    text = stringResource(R.string.home8_section_security),
                    modifier = Modifier.sukiAppear(index = 4, enabled = !appearDone),
                )
                SukiCard(modifier = Modifier.sukiAppear(index = 4, enabled = !appearDone)) {
                    SukiRow(
                        title = stringResource(R.string.home_selinux_status),
                        value = selinuxLabel(state.systemInfo.selinuxStatus),
                        leading = Icons.Rounded.Security,
                        trailing = when (state.systemInfo.selinuxStatus) {
                            "Enforcing" -> SukiTrailing.Dot
                            "Permissive" -> SukiTrailing.DotOff
                            else -> SukiTrailing.DotOff
                        },
                        divider = false,
                        onClick = if (state.isSELinuxPermissive) {
                            { showSelinuxGuard = true }
                        } else {
                            null
                        },
                    )
                    val susfsVersion = state.susfsVersion
                    val susfsSupported = susfsVersion != null && susfsVersion != "unsupport"
                    SukiRow(
                        title = stringResource(R.string.home_susfs_status),
                        // 2026-12-12 用户要求：版本号从标题底下的副标题挪到右边，
                        // 和 SELinux / Seccomp 一样「标签在左、真值在右」。
                        // 没问到版本的两态（未检测到 / 内核未响应）也一起走右边，
                        // 这一行不再有副标题，行高与同卡其它行一致。
                        value = when {
                            susfsVersion == null -> stringResource(R.string.home8_tag_undetected)
                            !susfsSupported -> stringResource(R.string.home_susfs_unsupported)
                            state.susfsVariant != null -> "$susfsVersion · ${state.susfsVariant}"
                            else -> susfsVersion
                        },
                        leading = Icons.Rounded.Extension,
                        trailing = if (susfsSupported) SukiTrailing.Dot else SukiTrailing.DotOff,
                    )
                    SukiRow(
                        title = stringResource(R.string.home_seccomp_status),
                        value = seccompLabel(state.systemInfo.seccompStatus),
                        leading = Icons.Rounded.FilterList,
                        trailing = if (state.systemInfo.seccompStatus == 1 || state.systemInfo.seccompStatus == 2) {
                            SukiTrailing.Dot
                        } else {
                            SukiTrailing.DotOff
                        },
                    )
                    SukiRow(
                        title = stringResource(R.string.home8_boot_state),
                        value = when {
                            !state.rootProbeSettled -> stringResource(R.string.home8_tag_unknown)
                            !state.isRootAvailable -> stringResource(R.string.home8_tag_undetected)
                            state.isSafeMode -> stringResource(R.string.safe_mode)
                            else -> stringResource(R.string.home8_tag_stable)
                        },
                        leading = Icons.Rounded.PowerSettingsNew,
                        trailing = when {
                            !state.rootProbeSettled -> SukiTrailing.DotOff
                            !state.isRootAvailable -> SukiTrailing.DotOff
                            state.isSafeMode -> SukiTrailing.DotOff
                            else -> SukiTrailing.Dot
                        },
                        divider = false,
                    )
                }
            }
        }
    }

    if (showSelinuxGuard) {
        SelinuxGuardDialog(onDismiss = { showSelinuxGuard = false })
    }
}

@Composable
private fun SukiUpdateCard(
    state: HomeUiState,
    actions: HomeActions,
) {
    val info = state.latestVersionInfo
    val changelogTitle = stringResource(R.string.module_changelog)
    val digestMissing = stringResource(R.string.home_update_sha256_missing)
    val updateLabel = stringResource(R.string.module_update)
    var pendingDownloadUrl by remember { mutableStateOf("") }
    val updateDialog = rememberConfirmDialog(
        onConfirm = {
            pendingDownloadUrl.takeIf { it.isNotEmpty() }?.let { actions.onOpenUrl(it) }
            pendingDownloadUrl = ""
        },
        onDismiss = { pendingDownloadUrl = "" },
    )
    SukiCard {
        SukiRow(
            title = stringResource(R.string.new_version_available, info.versionCode),
            subtitle = stringResource(R.string.home_update_tap_hint),
            value = stringResource(R.string.module_update),
            leading = Icons.Rounded.SystemUpdate,
            divider = false,
            onClick = {
                if (info.downloadUrl.isNotEmpty()) {
                    pendingDownloadUrl = info.downloadUrl
                    updateDialog.showConfirm(
                        title = changelogTitle,
                        content = info.changelog.ifEmpty { digestMissing },
                        markdown = true,
                        confirm = updateLabel,
                    )
                }
            },
        )
        if (info.xunleiUrl.isNotEmpty()) {
            SukiRow(
                title = stringResource(R.string.home_update_xunlei, info.xunleiCode.ifEmpty { "-" }),
                leading = Icons.Rounded.Download,
                divider = false,
                onClick = { actions.onOpenUrl(info.xunleiUrl) },
            )
        }
    }
}

/** 顶栏：品牌 + 电源 + 刷新。刷新图标点一次转一圈。 */
@Composable
private fun SukiBrandBarWithActions(
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var turns by remember { mutableIntStateOf(0) }
    val spin by animateFloatAsState(
        targetValue = turns * 360f,
        animationSpec = sukiSpec(700, SukiEasing.emphasized),
        label = "sukiRefreshSpin",
    )
    me.weishu.kernelsu.ui.design.sukisu.SukiBrandBar(
        modifier = modifier,
        trailing = {
            // 之前这个电源图标被错接成"刷新"（sukiClickable(onClick = onRefresh)），
            // nova 层根本没地方重启（2026-12-18 bugreport）。现在打开和第一层同一个
            // 重启菜单（重启 / 重启到 Bootloader / Recovery …）。
            RebootListPopupMiuix(iconTint = Suki.colors.secondary)
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = stringResource(R.string.home_refresh),
                tint = Suki.colors.secondary,
                modifier = Modifier
                    .size(22.dp)
                    .graphicsLayer { rotationZ = spin }
                    .sukiClickable {
                        turns += 1
                        onRefresh()
                    },
            )
        },
    )
}

/**
 * 状态卡：药丸（模式）+ 主标题 + 副标题 + 三格统计。
 *
 * 文案口径与 [HomeMiuix] 的 hero 完全一致 —— 这里只是换一种画法，
 * 不引入新的状态判定，否则两层会各说各话。
 */
@Composable
private fun SukiStatusCard(
    state: HomeUiState,
    inputs: HomeStatInputs,
    onInstall: () -> Unit,
    onJailbreak: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Suki.colors
    val running = state.ksuVersion != null
    val jailbreakPending = state.lateLoadSeen && !state.isLateLoadMode && !running
    val canInstall = !running && state.isRootAvailable && state.rootProbeSettled

    val tone = when {
        running || jailbreakPending -> SukiTone.Success
        !state.rootProbeSettled -> SukiTone.Neutral
        else -> SukiTone.Danger
    }
    val statusLabel = when {
        jailbreakPending -> stringResource(R.string.home_hero_jailbreak_status)
        running -> stringResource(R.string.home_hero_ready)
        !state.rootProbeSettled -> stringResource(R.string.home_hero_probing)
        else -> stringResource(R.string.home_hero_idle)
    }
    val title = when {
        jailbreakPending -> stringResource(R.string.home_hero_jailbreak_title)
        running -> stringResource(R.string.home_hero_running)
        canInstall -> stringResource(R.string.home_hero_ready_title)
        else -> stringResource(R.string.home_hero_inactive)
    }
    val modeText = when {
        state.isLateLoadMode || state.lateLoadSeen -> stringResource(R.string.jailbreak_mode)
        state.lkmMode == true -> "LKM"
        running -> stringResource(R.string.home_hero_kernel_mode)
        else -> stringResource(R.string.home_not_installed)
    }

    val cardFill = when (tone) {
        SukiTone.Success -> colors.successTint
        SukiTone.Danger -> colors.dangerTint
        else -> colors.muted
    }
    val toneColor = when (tone) {
        SukiTone.Success -> colors.success
        SukiTone.Danger -> colors.danger
        else -> colors.mutedInk
    }
    val tagFill = when (tone) {
        SukiTone.Success -> colors.successPill
        SukiTone.Danger -> colors.dangerTint
        else -> colors.divider
    }

    // transitionSpec 不是 composable lambda，规格必须先在组合里算好再传进去。
    val textEnter = sukiSpec<Float>(SukiDuration.short, SukiEasing.decelerate)
    val textExit = sukiSpec<Float>(SukiDuration.press, SukiEasing.accelerate)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Suki.shapes.cardLg))
            .background(cardFill.sukiSurface())
            .sukiClickable(onClick = if (jailbreakPending) onJailbreak else onInstall)
            .padding(horizontal = 22.dp, vertical = 22.dp),
    ) {
        SukiTag(text = modeText, fg = toneColor, bg = tagFill)
        Spacer(Modifier.height(14.dp))
        // 状态文案会变（探测中 → 已就绪 → 运行中），换字时走一次交叉淡变，
        // 不让两行字在同一位置硬切。
        AnimatedContent(
            targetState = title,
            transitionSpec = { fadeIn(textEnter) togetherWith fadeOut(textExit) },
            label = "sukiHeroTitle",
        ) { shown ->
            Text(
                text = shown,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(6.dp))
        AnimatedContent(
            targetState = statusLabel,
            transitionSpec = { fadeIn(textEnter) togetherWith fadeOut(textExit) },
            label = "sukiHeroStatus",
        ) { shown ->
            Text(
                text = shown,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = toneColor,
            )
        }
        Spacer(Modifier.height(18.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(colors.divider.sukiSurface()),
        )
        Spacer(Modifier.height(14.dp))
        SukiStatRow(inputs = inputs, line = colors.divider.sukiSurface())
    }
}

/** 三格统计：数据源与 [HomeStats] 同一个 [HomeStatStore]。 */
@Composable
private fun SukiStatRow(
    inputs: HomeStatInputs,
    line: Color,
) {
    val slots by HomeStatStore.slots.collectAsState()
    Row(modifier = Modifier.fillMaxWidth()) {
        slots.forEachIndexed { index, item ->
            if (index > 0) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(40.dp)
                        .background(line),
                )
            }
            SukiStatCell(
                item = item,
                inputs = inputs,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * 一格统计。
 *
 * 字号按实测宽度逐级收缩：24sp 是设计值，但三格等宽后内核版本（6.12.23）
 * 在 360dp 屏上会溢出，「完整显示」优先于「统一字号」—— 与第一层同一套策略。
 */
@Composable
private fun SukiStatCell(
    item: HomeStatItem,
    inputs: HomeStatInputs,
    modifier: Modifier = Modifier,
) {
    val colors = Suki.colors
    val value = item.value(inputs)
    val label = stringResource(item.label)
    val measurer = rememberTextMeasurer()
    // 只有纯整数才滚：内核版本（5.10.226）不是 int，滚起来只会闪。
    val target = value.text.toIntOrNull()
    val counted by animateIntAsState(
        targetValue = target ?: 0,
        animationSpec = sukiSpec(SukiDuration.count, SukiEasing.decelerate),
        label = "sukiStatCount",
    )
    val shownText = if (target != null) counted.toString() else value.text
    Column(
        modifier = modifier.padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BoxWithConstraints(
            modifier = Modifier.height(28.dp),
            contentAlignment = Alignment.Center,
        ) {
            val available = constraints.maxWidth
            val weight = if (value.numeric) FontWeight.SemiBold else FontWeight.Medium
            var size = if (value.numeric) 20f else 14f
            while (size > 12f) {
                val width = measurer.measure(
                    text = value.text,
                    style = androidx.compose.ui.text.TextStyle(
                        fontSize = size.sp,
                        fontWeight = weight,
                    ),
                    maxLines = 1,
                ).size.width
                if (width <= available) break
                size -= 1f
            }
            Text(
                text = shownText,
                fontSize = size.sp,
                fontWeight = weight,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            color = colors.secondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
