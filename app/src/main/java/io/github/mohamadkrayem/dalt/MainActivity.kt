package io.github.mohamadkrayem.dalt

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.concurrent.thread

data class AppItem(
    val name: String, val label: String, val isSystem: Boolean,
    val frozen: Boolean = false,
    /** Must not be frozen. */
    val essential: Boolean = false,
)

/** The app itself: the list of rules and the editor for one rule. */
class MainActivity : DaltActivity() {
    /** Every installed app except this one, and those that can use the internet. */
    var installed by mutableStateOf<List<AppItem>?>(null)
        private set
    var apps by mutableStateOf<List<AppItem>?>(null)
        private set

    /** What each app may use, Dalt included. */
    var accesses by mutableStateOf<List<AppAccess>?>(null)
        private set
    var accepted by mutableStateOf(emptySet<String>())
        private set

    /** Time limits; see the same names in [Prefs]. */
    var limits by mutableStateOf(emptyMap<String, Int>())
        private set
    var extraMinutes by mutableStateOf(emptyMap<String, Int>())
        private set
    var usageAllowed by mutableStateOf(false)
        private set

    /** App control. The app being frozen or brought back right now, and what went wrong last. */
    var freezing by mutableStateOf<String?>(null)
        private set
    var controlProblem by mutableStateOf<AppControl.Result?>(null)
        private set
    var paired by mutableStateOf(false)
        private set
    var frozenSince by mutableStateOf(emptyMap<String, Long>())
        private set
    /** Android shows its developer options. */
    var developer by mutableStateOf(false)
        private set

    val logStore by lazy { LogStore.get(this) }

    /** Set when the user arrives from the notification's button. */
    var openBlocked by mutableStateOf(false)
    var openLimits by mutableStateOf(false)
    var openControl by mutableStateOf(false)

    /** The app whose log is being exported, while Android asks where to save it. */
    private var exporting: String? = null
    private val saveFile = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val app = exporting
        if (uri != null && app != null) writeLog(app, uri)
        exporting = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        exporting = savedInstanceState?.getString("exporting")
        if (savedInstanceState == null) {
            if (!prefs.welcomed) openSetup()
            readIntent(intent)
        }
        setContent {
            // Brings the user back to where they were before Dalt locked itself.
            val state = rememberSaveableStateHolder()
            DaltTheme { if (locked) LockScreen(this) else state.SaveableStateProvider("main") { MainScreen(this) } }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("exporting", exporting)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        loadApps()
    }

    override fun onResume() {
        super.onResume()
        developer = Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0
        val before = usageAllowed
        usageAllowed = Use.allowed(this)
        // The user may have allowed it just now, in Android's settings.
        if (usageAllowed != before && limits.isNotEmpty() && prefs.active) BlockVpnService.sync(this)
    }

    override fun readPrefs() {
        super.readPrefs()
        accepted = prefs.accepted
        limits = prefs.limits
        paired = prefs.paired
        frozenSince = prefs.frozenSince
        extraMinutes = prefs.extraMinutes(Limits.day(System.currentTimeMillis()))
    }

    /** The tile sends the user here when VPN permission is missing, the notification to see what was blocked. */
    private fun readIntent(intent: Intent) {
        if (intent.getBooleanExtra(ASK_AND_TURN_ON, false)) askThenTurnOn()
        if (intent.getBooleanExtra(OPEN_BLOCKED, false)) openBlocked = true
        if (intent.getBooleanExtra(OPEN_LIMITS, false)) openLimits = true
        if (intent.getBooleanExtra(OPEN_CONTROL, false)) openControl = true
    }

    /** Lists the installed apps, and then what they may use. */
    private fun loadApps() = thread {
        val pm = packageManager
        val packages = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
        val essentials = AppControl.Essentials(this)
        val (online, offline) = packages.filter { it.packageName != packageName }
            .partition { it.requestedPermissions?.contains(Manifest.permission.INTERNET) == true }
        fun items(infos: List<PackageInfo>) = infos.mapNotNull { info ->
            val app = info.applicationInfo ?: return@mapNotNull null
            val preinstalled = app.flags and ApplicationInfo.FLAG_SYSTEM != 0
            // Preinstalled apps with an icon (browser, mail...) count as normal apps.
            // Frozen ones have lost their icon only for now.
            val frozen = AppControl.isFrozen(pm, info.packageName)
            val isSystem = preinstalled && !frozen && pm.getLaunchIntentForPackage(info.packageName) == null
            AppItem(info.packageName, app.loadLabel(pm).toString(), isSystem, frozen, essentials.contains(app))
        }
        val loaded = items(online).sortedBy { it.label.lowercase() }
        runOnUiThread { apps = loaded }
        val all = (loaded + items(offline)).sortedBy { it.label.lowercase() }
        runOnUiThread { installed = all }
        val reader = AccessReader(this)
        val read = packages.mapNotNull { info -> info.applicationInfo?.let { reader.read(info, it) } }.sortedBy { it.label.lowercase() }
        runOnUiThread { accesses = read }
    }

    /** Adds an empty rule and returns its id. */
    fun addRule(): Int {
        val id = (rules.maxOfOrNull { it.id } ?: 0) + 1
        saveRules(rules + Rule(id, getString(R.string.default_name, id)))
        return id
    }

    fun changeRule(rule: Rule) = saveRules(rules.map { if (it.id == rule.id) rule else it })

    fun deleteRule(id: Int) {
        // A new rule may get the same id later.
        prefs.focusRules -= id
        rules.find { it.id == id }?.let { limit(Limits.key(it), null) }
        saveRules(rules.filter { it.id != id })
    }

    // ---- Focus and time limits ----

    fun focusOn(app: String, on: Boolean) {
        prefs.focusApps = if (on) prefs.focusApps + app else prefs.focusApps - app
        apply()
    }

    fun focusOn(rule: Rule, on: Boolean) {
        prefs.focusRules = if (on) prefs.focusRules + rule.id else prefs.focusRules - rule.id
        apply()
    }

    /** Also turns blocking on, as nothing is blocked without it. */
    fun startFocus(minutes: Int) {
        prefs.focus = Pause.of(minutes)
        apply()
        if (!prefs.enabled) switchBlocking(true)
    }

    fun endFocus() {
        prefs.focus = null
        apply()
    }

    /** For an app or a rule; see [Limits.key]. Null removes the limit. */
    fun limit(app: String, minutes: Int?) {
        prefs.limits = if (minutes == null) prefs.limits - app else prefs.limits + (app to minutes)
        val day = Limits.day(System.currentTimeMillis())
        prefs.setExtraMinutes(day, prefs.extraMinutes(day) - app)
        apply()
    }

    /** A few more minutes from now on, for today, after [used] milliseconds. */
    fun addMinutes(app: String, used: Long) {
        val day = Limits.day(System.currentTimeMillis())
        val limit = prefs.limits[app] ?: return
        val extra = prefs.extraMinutes(day)
        val base = maxOf(limit + (extra[app] ?: 0), ((used + Limits.MINUTE - 1) / Limits.MINUTE).toInt())
        prefs.setExtraMinutes(day, extra + (app to base - limit + Limits.EXTRA_MINUTES))
        apply()
    }

    fun allowUsage() = openSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
    fun openAppInfo() = openSettings(appInfo(packageName))

    // ---- Logs ----

    fun labelOf(app: String) = (installed ?: apps)?.find { it.name == app }?.label ?: app

    fun nameOf(rule: Rule) = rule.name.ifBlank { getString(R.string.unnamed) }

    /** Chooses all apps of a rule at once. */
    fun logRule(rule: Rule, on: Boolean) {
        prefs.logApps = if (on) prefs.logApps + rule.apps else prefs.logApps - rule.apps
        if (prefs.logApps.isEmpty()) prefs.logging = false
        readPrefs()
        BlockVpnService.syncIfRunning(this)
    }

    /** Choosing the first apps also starts logging them. */
    fun appsChosen() {
        if (logApps.isNotEmpty() && !logging) switchLogging(true)
    }

    /** Blocks a site in [rule], or in a new one. */
    fun blockSite(site: String, rule: Rule?) {
        val name = Rules.normalizeDomain(site) ?: site
        if (rule != null) changeRule(rule.copy(sites = rule.sites + name))
        else {
            val id = (rules.maxOfOrNull { it.id } ?: 0) + 1
            saveRules(rules + Rule(id, getString(R.string.default_name, id), sites = setOf(name)))
        }
    }

    fun allowApp(app: String) = saveRules(rules.map { if (it.on) it.withApps(listOf(app), onWifi = false, onMobile = false) else it })

    fun allowSite(site: String) = saveRules(rules.map { rule ->
        if (rule.on) rule.copy(sites = rule.sites.filterNot { Rules.isDomainBlocked(site, setOf(it)) }.toSet()) else rule
    })

    fun exportLog(app: String) {
        exporting = app
        try {
            saveFile.launch("dalt-$app.csv")
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.export_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun writeLog(app: String, uri: Uri) = thread {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        val saved = runCatching {
            contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use { out ->
                out.write(Csv.HEADER)
                for (entry in logStore.entries(app, 0).asReversed()) out.write(Csv.line(entry, format.format(entry.time)))
            }
        }.isSuccess
        runOnUiThread { Toast.makeText(this, if (saved) R.string.exported else R.string.export_failed, Toast.LENGTH_LONG).show() }
    }

    // ---- App control ----

    fun freeze(app: String, on: Boolean) {
        if (Build.VERSION.SDK_INT < 31 || freezing != null) return
        freezing = app
        thread {
            val result = AppControl.freeze(applicationContext, app, on)
            if (result == AppControl.Result.DONE) prefs.frozenSince = if (on) prefs.frozenSince + (app to System.currentTimeMillis()) else prefs.frozenSince - app
            if (result == AppControl.Result.NOT_PAIRED) prefs.paired = false
            runOnUiThread {
                freezing = null
                if (result == AppControl.Result.DONE) {
                    installed = installed?.map { if (it.name == app) it.copy(frozen = on) else it }
                    loadApps()
                } else controlProblem = result
                readPrefs()
            }
        }
    }

    fun closeProblem() {
        controlProblem = null
    }

    /** The user reads the code in Android's settings and types it into our notification. */
    fun startPairing() {
        PairReceiver.ask(this)
        openDebugging()
    }

    fun unpair() {
        if (Build.VERSION.SDK_INT >= 31) PhoneLink.forget()
        prefs.paired = false
        readPrefs()
    }

    fun openAbout() = openSettings(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))

    /** Scrolls to "Wireless debugging" where Android supports that. */
    fun openDebugging() = openSettings(
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
            .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", "toggle_adb_wireless") })
    )

    // ---- Permissions of other apps ----

    fun accept(app: String, findings: List<Access>) {
        prefs.accepted += findings.map { Checkup.key(app, it) }
        readPrefs()
    }

    fun forgetAccepted() {
        prefs.accepted = emptySet()
        readPrefs()
    }

    /** Only Android's own settings can change what an app may use. */
    fun changeAccess(app: String, access: Access) = openSettings(when (access) {
        Access.SCREEN -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        Access.NOTIFICATIONS -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        Access.ADMIN -> Intent(Settings.ACTION_SECURITY_SETTINGS)
        Access.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", app, null))
        Access.FILES -> if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", app, null)) else appInfo(app)
        else -> appInfo(app)
    })

    private fun appInfo(app: String) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app, null))

    fun openApp(app: String) {
        openSettings(packageManager.getLaunchIntentForPackage(app) ?: appInfo(app))
    }

    companion object {
        const val OPEN_BLOCKED = "openBlocked"
        const val OPEN_CONTROL = "openControl"
        const val OPEN_LIMITS = "openLimits"
        const val ASK_AND_TURN_ON = "askAndTurnOn"
    }
}
