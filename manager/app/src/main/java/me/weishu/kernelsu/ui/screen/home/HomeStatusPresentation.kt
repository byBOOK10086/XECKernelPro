package me.weishu.kernelsu.ui.screen.home

import androidx.annotation.StringRes
import me.weishu.kernelsu.R

/** A running kernel and a usable root shell are independent observations. */
internal class HomeStatusPresentation(
    ksuVersion: Int?,
    externalKernelSu: Boolean,
    isRootAvailable: Boolean,
    rootProbeSettled: Boolean,
) {
    val running = ksuVersion != null || externalKernelSu
    val probing = !rootProbeSettled
    val active = !probing && isRootAvailable
    val canInstall = !running && active

    @get:StringRes
    val titleRes = when {
        externalKernelSu -> R.string.home_hero_external_title
        running -> R.string.home_hero_running
        canInstall -> R.string.home_hero_ready_title
        probing -> R.string.home8_tag_unknown
        else -> R.string.home_hero_inactive
    }

    @get:StringRes
    val statusRes = when {
        probing -> R.string.home_hero_probing
        !active -> R.string.home_hero_idle
        externalKernelSu -> R.string.home_hero_external_status
        else -> R.string.home_hero_ready
    }

    // Both explanations explicitly promise that root works.
    @get:StringRes
    val subtitleRes = when {
        externalKernelSu && active -> R.string.home_hero_external_subtitle
        canInstall -> R.string.home_hero_ready_subtitle
        else -> null
    }
}
