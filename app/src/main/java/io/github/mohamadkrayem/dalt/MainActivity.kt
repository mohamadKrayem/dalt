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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.concurrent.thread

class AppItem(val name: String, val label: String, val isSystem: Boolean)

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

    // Sorting notifications; see the same names in [Prefs].
    var noteAccess by mutableStateOf(false)
        private set
    var noteSorting by mutableStateOf(false)
        private set
    var noteBatched by mutableStateOf(emptySet<String>())
        private set
    var noteNever by mutableStateOf(emptySet<String>())
        private set
    var noteTimes by mutableStateOf(emptySet<Int>())
        private set
    var noteHistory by mutableStateOf(false)
        private set
    var notesActive by mutableStateOf(false)
        private set
    var noteUnsaved by mutableStateOf(emptySet<String>())
        private set
    var noteDays by mutableIntStateOf(7)
        private set
    val noteStore by lazy { NoteStore.get(this) }

    val logStore by lazy { LogStore.get(this) }

    /** Set when the user arrives from the notification's button. */
    var openBlocked by mutableStateOf(false)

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
        noteAccess = NoteService.allowed(this)
        if (noteAccess) NoteService.sync(this) // It may have been allowed just now.
    }

    override fun readPrefs() {
        super.readPrefs()
        accepted = prefs.accepted
        noteSorting = prefs.noteSorting
        noteBatched = prefs.noteBatched
        noteNever = prefs.noteNever
        noteTimes = prefs.noteTimes
        noteHistory = prefs.noteHistory
        notesActive = prefs.notesActive
        noteUnsaved = prefs.noteUnsaved
        noteDays = prefs.noteDays
    }

    /** The tile sends the user here when VPN permission is missing, the notification to see what was blocked. */
    private fun readIntent(intent: Intent) {
        if (intent.getBooleanExtra(ASK_AND_TURN_ON, false)) askThenTurnOn()
        if (intent.getBooleanExtra(OPEN_BLOCKED, false)) openBlocked = true
    }

    /** Lists the installed apps, and then what they may use. */
    private fun loadApps() = thread {
        val pm = packageManager
        val packages = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
        val (online, offline) = packages.filter { it.packageName != packageName }
            .partition { it.requestedPermissions?.contains(Manifest.permission.INTERNET) == true }
        fun items(infos: List<PackageInfo>) = infos.mapNotNull { info ->
            val app = info.applicationInfo ?: return@mapNotNull null
            val preinstalled = app.flags and ApplicationInfo.FLAG_SYSTEM != 0
            // Preinstalled apps with an icon (browser, mail...) count as normal apps.
            val isSystem = preinstalled && pm.getLaunchIntentForPackage(info.packageName) == null
            AppItem(info.packageName, app.loadLabel(pm).toString(), isSystem)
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

    fun deleteRule(id: Int) = saveRules(rules.filter { it.id != id })

    // ---- Logs ----

    fun labelOf(app: String) = (installed ?: apps)?.find { it.name == app }?.label ?: app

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
    fun openAppInfo() = openSettings(appInfo(packageName))

    // ---- Notifications ----

    fun allowNotes() = openSettings(
        if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, NoteService.component(this).flattenToString())
        else Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    )

    fun delivery(app: String) = when (app) {
        in noteNever -> Delivery.NEVER
        in noteBatched -> Delivery.BATCH
        else -> Delivery.NOW
    }

    /** The first choice for an app also turns sorting on. */
    fun deliver(app: String, delivery: Delivery) = changeNotes {
        val first = prefs.noteBatched.isEmpty() && prefs.noteNever.isEmpty()
        prefs.noteBatched = if (delivery == Delivery.BATCH) prefs.noteBatched + app else prefs.noteBatched - app
        prefs.noteNever = if (delivery == Delivery.NEVER) prefs.noteNever + app else prefs.noteNever - app
        if (first && delivery != Delivery.NOW) prefs.noteSorting = true
    }

    fun switchSorting(on: Boolean) = changeNotes { prefs.noteSorting = on }
    fun switchHistory(on: Boolean) = changeNotes { prefs.noteHistory = on }
    fun changeTimes(times: Set<Int>) = changeNotes { prefs.noteTimes = times }
    fun saveNotesOf(app: String, on: Boolean) = changeNotes { prefs.noteUnsaved = if (on) prefs.noteUnsaved - app else prefs.noteUnsaved + app }

    fun keepNotesFor(days: Int) {
        changeNotes { prefs.noteDays = days }
        noteStore.cleanUpSoon()
    }

    private fun changeNotes(change: () -> Unit) {
        change()
        readPrefs()
        NoteService.sync(this)
    }

    fun openApp(app: String) {
        openSettings(packageManager.getLaunchIntentForPackage(app) ?: appInfo(app))
    }

    companion object {
        const val OPEN_BLOCKED = "openBlocked"
        const val ASK_AND_TURN_ON = "askAndTurnOn"
    }
}
