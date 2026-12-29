package io.github.mohamadkrayem.dalt

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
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

class AppItem(val name: String, val label: String, val isSystem: Boolean)

/** The app itself: the list of rules and the editor for one rule. */
class MainActivity : DaltActivity() {
    var apps by mutableStateOf<List<AppItem>?>(null)
        private set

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

    /** The tile sends the user here when VPN permission is missing, the notification to see what was blocked. */
    private fun readIntent(intent: Intent) {
        if (intent.getBooleanExtra(ASK_AND_TURN_ON, false)) askThenTurnOn()
        if (intent.getBooleanExtra(OPEN_BLOCKED, false)) openBlocked = true
    }

    /** Lists every installed app that can use the internet, except this one. */
    private fun loadApps() = thread {
        val pm = packageManager
        val loaded = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
            .filter { it.packageName != packageName }
            .filter { it.requestedPermissions?.contains(Manifest.permission.INTERNET) == true }
            .mapNotNull { info ->
                val app = info.applicationInfo ?: return@mapNotNull null
                val preinstalled = app.flags and ApplicationInfo.FLAG_SYSTEM != 0
                // Preinstalled apps with an icon (browser, mail...) count as normal apps.
                val isSystem = preinstalled && pm.getLaunchIntentForPackage(info.packageName) == null
                AppItem(info.packageName, app.loadLabel(pm).toString(), isSystem)
            }
            .sortedBy { it.label.lowercase() }
        runOnUiThread { apps = loaded }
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

    fun labelOf(app: String) = apps?.find { it.name == app }?.label ?: app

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

    companion object {
        const val OPEN_BLOCKED = "openBlocked"
        const val ASK_AND_TURN_ON = "askAndTurnOn"
    }
}
