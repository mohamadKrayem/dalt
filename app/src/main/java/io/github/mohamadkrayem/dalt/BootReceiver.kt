package io.github.mohamadkrayem.dalt

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService

/** Resumes blocking after a reboot or an app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return
        // prepare() returns null when VPN permission is already granted.
        if (Prefs(context).enabled && VpnService.prepare(context) == null) {
            BlockVpnService.sync(context)
        }
    }
}
