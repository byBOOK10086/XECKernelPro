package me.weishu.kernelsu.magica;

import static me.weishu.kernelsu.magica.AppZygotePreload.TAG;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import me.weishu.kernelsu.privilege.BootReplay;
import me.weishu.kernelsu.ui.util.KsuCliKt;
import com.xecpro.kernel.XecMagicaService;

public class BootCompletedReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        var action = intent.getAction();
        // USER_UNLOCKED 取代 BOOT_COMPLETED：不再声明 RECEIVE_BOOT_COMPLETED，
        // 且此时 zygote / CE 存储都已就绪，自动重放拿 root 的成功率更高。
        // 2026-11-29（Maple 3.0.0 P0-1）：不再接受 me.weishu.kernelsu.magica.LAUNCH。
        // 那是 Maple root_manager_identity 已知动作表里的一项，本仓库也没有发送方
        // （ksud late-load 走 force-stop/重启，不广播），清单里已摘掉对应的 filter。
        if (!Intent.ACTION_USER_UNLOCKED.equals(action)) {
            return;
        }
        // M-2: the kernel's restricted-exec whitelist and per-app uname tables
        // are RAM-only and empty after a reboot. Replay them from the
        // persisted manager layer here, before any auto_jailbreak early
        // return, so the policy is active without opening the manager UI.
        // BootReplay runs off the main thread and keeps the receiver alive
        // with goAsync() until the push finishes.
        BootReplay.replayFromReceiver(this, context);
        // receiver 常开（隐身入口也靠它补拉守卫），自动越狱路径仍按开关自门控。
        boolean autoJailbreak = context
                .getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean("auto_jailbreak", false);
        if (!autoJailbreak) return;
        if (KsuCliKt.rootAvailable()) return;
        // 路径一：Magica（app-zygote 预载 exec ksud late-load）——内核已打
        // 补丁的设备的快路。
        try {
            context.startService(new Intent(context, XecMagicaService.class));
            Log.i(TAG, "MagicaService started from boot action: " + action);
        } catch (Throwable e) {

            Log.e(TAG, "Failed to start MagicaService from boot action: " + action, e);
        }
        // 路径二：自动重放（GhostLock 漏洞）——BL 锁定原厂内核设备。服务自己
        // 会先等 Magica 的窗口，等到了就直接收工，不会白跑漏洞。
        try {
            Intent replay = new Intent(context, me.weishu.kernelsu.privilege.AutoReplayService.class);
            context.startForegroundService(replay);
            Log.i(TAG, "AutoReplayService started from boot action: " + action);
        } catch (Throwable e) {
            Log.e(TAG, "Failed to start AutoReplayService from boot action: " + action, e);
        }
    }
}
