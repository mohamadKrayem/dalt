package io.github.mohamadkrayem.dalt

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** The Quick Settings tile. A tap turns blocking on or off; a long press opens [PanelActivity]. */
class DaltTile : TileService() {
    private lateinit var prefs: Prefs
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> show() }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
    }

    override fun onTileAdded() {
        prefs.tileAdded = true
    }

    override fun onTileRemoved() {
        prefs.tileAdded = false
    }

    override fun onStartListening() {
        BlockVpnService.resume(this)
        prefs.addListener(prefsListener)
        show()
    }

    override fun onStopListening() = prefs.removeListener(prefsListener)

    // On a locked phone, only its owner may change the blocking.
    override fun onClick() = if (isLocked) unlockAndRun(::toggle) else toggle()

    private fun toggle() {
        when {
            prefs.lockPassword != null -> open(Intent(this, UnlockActivity::class.java).putExtra(UnlockActivity.TURN_ON, !prefs.enabled))
            prefs.enabled -> BlockVpnService.switch(this, false)
            VpnService.prepare(this) == null -> BlockVpnService.switch(this, true)
            else -> open(Intent(this, MainActivity::class.java).putExtra(MainActivity.ASK_AND_TURN_ON, true))
        }
        show()
    }

    private fun show() {
        val tile = qsTile ?: return
        tile.state = if (prefs.enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.app_name)
        if (Build.VERSION.SDK_INT >= 29) {
            val now = System.currentTimeMillis()
            val rules = prefs.rules
            val active = rules.appliedAt(now).size
            val temporary = prefs.temporary.rules(this, now, rules)
            tile.subtitle = when {
                !prefs.enabled -> getString(R.string.tile_off)
                active == 0 -> if (temporary.isEmpty()) getString(R.string.no_active_rules) else temporary.joinToString { it.name }
                else -> resources.getQuantityString(R.plurals.active_rules, active, active)
            }
        }
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated") // The replacement needs Android 14.
    private fun open(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
