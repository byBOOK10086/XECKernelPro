package me.weishu.kernelsu.ui.screen.home

import androidx.annotation.StringRes
import me.weishu.kernelsu.R

/** A running kernel and a usable root shell are independent observations. */
internal class HomeStatusPresentation(
    ksuVersion: Int?,
    externalKernelSu: Boolean,
    externalRoot: Boolean = false,
    isRootAvailable: Boolean,
    rootProbeSettled: Boolean,
) {
    val probing = !rootProbeSettled
    val active = !probing && isRootAvailable
    val warningTone = !probing && (externalRoot || externalKernelSu) && (ksuVersion == null)
    val running = !warningTone && (ksuVersion != null || externalKernelSu)
    val canInstall = !probing && ksuVersion == null && (active || externalRoot || externalKernelSu)

    @get:StringRes
    val titleRes = when {
        warningTone && externalRoot && !externalKernelSu -> R.string.home_hero_external_root_title
        externalKernelSu -> R.string.home_hero_external_title
        running -> R.string.home_hero_running
        canInstall -> R.string.home_hero_ready_title
        probing -> R.string.home8_tag_unknown
        else -> R.string.home_hero_inactive
    }

    @get:StringRes
    val statusRes = when {
        probing -> R.string.home_hero_probing
        warningTone -> R.string.home_hero_external_root_status
        !active -> R.string.home_hero_idle
        else -> R.string.home_hero_ready
    }

    @get:StringRes
    val subtitleRes = when {
        warningTone && externalKernelSu && active -> R.string.home_hero_external_subtitle
        warningTone && externalRoot && !externalKernelSu && active -> R.string.home_hero_external_root_subtitle
        warningTone -> null
        canInstall -> R.string.home_hero_ready_subtitle
        else -> null
    }
}
