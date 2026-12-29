package io.github.mohamadkrayem.dalt

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.concurrent.thread

class AppItem(val name: String, val label: String, val isSystem: Boolean)

/** Holds the state shown by [MainScreen] and carries out what the user taps. */
class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private lateinit var monitor: NetworkMonitor

    var apps by mutableStateOf<List<AppItem>?>(null)
        private set
    var enabled by mutableStateOf(false)
        private set
    var wifi by mutableStateOf(emptySet<String>())
        private set
    var mobile by mutableStateOf(emptySet<String>())
        private set
    var domains by mutableStateOf(emptySet<String>())
        private set
    var connection by mutableStateOf(Connection())
        private set

    // Must stay referenced: Android holds this listener only weakly. It also
    // catches the service turning itself off when another VPN takes over.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> readPrefs() }

    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) turnOn()
        else Toast.makeText(this, R.string.vpn_denied, Toast.LENGTH_LONG).show()
    }
    private val notificationConsent = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        monitor = NetworkMonitor(this, Handler(mainLooper)) { connection = it }
        setContent { DaltTheme { MainScreen(this) } }
    }

    override fun onStart() {
        super.onStart()
        // prepare() is only asked while enabled: it would push out another active VPN.
        if (prefs.enabled && VpnService.prepare(this) != null) prefs.enabled = false
        prefs.addListener(prefsListener)
        readPrefs()
        monitor.start()
        loadApps()
    }

    override fun onStop() {
        monitor.stop()
        prefs.removeListener(prefsListener)
        super.onStop()
    }

    private fun readPrefs() {
        enabled = prefs.enabled
        wifi = prefs.blocked(NetworkType.WIFI)
        mobile = prefs.blocked(NetworkType.MOBILE)
        domains = prefs.domains
    }

    /** Lists every installed app that can use the internet, except this one. */
    private fun loadApps() = thread {
        val pm = packageManager
        val loaded = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
            .filter { it.packageName != packageName }
            .filter { it.requestedPermissions?.contains(Manifest.permission.INTERNET) == true }
            .mapNotNull { info ->
                val app = info.applicationInfo ?: return@mapNotNull null
                val preinstalled = app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0
                // Preinstalled apps with an icon (browser, mail...) count as normal apps.
                val isSystem = preinstalled && pm.getLaunchIntentForPackage(info.packageName) == null
                AppItem(info.packageName, app.loadLabel(pm).toString(), isSystem)
            }
            .sortedBy { it.label.lowercase() }
        runOnUiThread { apps = loaded }
    }

    fun switchBlocking(on: Boolean) {
        if (on) turnOn()
        else if (prefs.enabled) {
            prefs.enabled = false
            BlockVpnService.sync(this)
        }
    }

    private fun turnOn() {
        // Null means permission was granted earlier; otherwise show Android's dialog.
        val request: Intent? = VpnService.prepare(this)
        if (request != null) {
            vpnConsent.launch(request)
            return
        }
        prefs.enabled = true
        BlockVpnService.sync(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notificationConsent.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    fun setBlocked(names: Collection<String>, onWifi: Boolean? = null, onMobile: Boolean? = null) {
        fun change(set: Set<String>, block: Boolean?) = when (block) {
            true -> set + names
            false -> set - names.toSet()
            null -> set
        }
        prefs.setBlocked(change(wifi, onWifi), change(mobile, onMobile))
        applyRules()
    }

    /** Returns false if [input] isn't a site. */
    fun addSite(input: String): Boolean {
        val domain = Rules.normalizeDomain(input) ?: return false
        prefs.domains = domains + domain
        applyRules()
        return true
    }

    fun removeSite(domain: String) {
        prefs.domains = domains - domain
        applyRules()
    }

    private fun applyRules() {
        readPrefs()
        if (prefs.enabled) BlockVpnService.sync(this)
    }
}
