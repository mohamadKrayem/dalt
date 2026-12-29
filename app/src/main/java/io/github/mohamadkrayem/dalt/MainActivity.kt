package io.github.mohamadkrayem.dalt

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import kotlin.concurrent.thread

class AppItem(val name: String, val label: String, val isSystem: Boolean)

/** The app itself: the list of rules and the editor for one rule. */
class MainActivity : DaltActivity() {
    var apps by mutableStateOf<List<AppItem>?>(null)
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        loadApps()
    }

    /** The tile sends the user here when VPN permission is missing. */
    private fun readIntent(intent: Intent) {
        if (intent.getBooleanExtra(ASK_AND_TURN_ON, false)) askThenTurnOn()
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

    companion object {
        const val ASK_AND_TURN_ON = "askAndTurnOn"
    }
}
