package dev.randylahey.seizureguard.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.randylahey.seizureguard.data.Settings

/**
 * Restart monitoring after a reboot or an app update.
 *
 * A monitoring app that silently stays off after a 3am reboot is worse than no
 * app at all, because you believe you're covered when you aren't.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        if (!Settings(context).monitorEnabled) return
        Log.i("SG/Boot", "restarting monitor after $action")
        runCatching { MonitorService.start(context) }
            .onFailure { Log.e("SG/Boot", "restart failed", it) }
    }
}
