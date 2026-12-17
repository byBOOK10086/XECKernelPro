package com.xecpro.kernel

import android.content.Context
import android.content.Intent
import android.util.Log
import me.weishu.kernelsu.magica.BootCompletedReceiver
import me.weishu.kernelsu.privilege.BootReplay
import me.weishu.kernelsu.privilege.StealthEntrance

/**
 * Restores the hidden launcher without requiring RECEIVE_BOOT_COMPLETED.
 *
 * USER_UNLOCKED is delivered after CE storage is ready and does not need the
 * boot permission; MY_PACKAGE_REPLACED covers manager updates. Declaring a
 * BOOT_COMPLETED receiver here used to be a detector signature
 * (risk_app_components [gpi,receiver]) that this project had deliberately
 * removed, so do not add it back.
 */
class XecBootReceiver : BootCompletedReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_USER_UNLOCKED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                if (!StealthEntrance.restoreIcon(context)) {
                    Log.e("StealthRecovery", "Could not restore launcher")
                }
                // M-2: replay the persisted exec-policy / UTS-spoof tables.
                // USER_UNLOCKED covers a reboot (BootCompletedReceiver also
                // schedules it; BootReplay coalesces duplicates) and
                // MY_PACKAGE_REPLACED covers manager updates.
                BootReplay.replayFromReceiver(this, context)
            }
        }
        super.onReceive(context, intent)
    }
}
