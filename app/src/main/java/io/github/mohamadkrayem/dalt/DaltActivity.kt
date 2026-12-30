package io.github.mohamadkrayem.dalt

import android.Manifest
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.concurrent.thread

/** State and actions shared by the app itself and the panel behind the Quick Settings tile. */
abstract class DaltActivity : ComponentActivity() {
    protected lateinit var prefs: Prefs
    private lateinit var monitor: NetworkMonitor

    var enabled by mutableStateOf(false)
        private set
    var rules by mutableStateOf(emptyList<Rule>())
        private set
    /** The time by which screens show what applies. Moves on with every minute and every change of a rule. */
    var now by mutableLongStateOf(System.currentTimeMillis())
        private set
    private val clock = Handler(Looper.getMainLooper())
    var temporary by mutableStateOf(Temporary())
        private set
    var connection by mutableStateOf(Connection())
        private set

    var logging by mutableStateOf(false)
        private set
    var logApps by mutableStateOf(emptySet<String>())
        private set
    var logDays by mutableIntStateOf(7)
        private set
    var logWasFull by mutableStateOf(false)
        private set

    /** Whether [SetupSheet] is showing. */
    var setupOpen by mutableStateOf(false)
        private set
    var vpnAllowed by mutableStateOf(false)
        private set
    var vpnRefused by mutableStateOf(false)
        private set
    var notificationsAllowed by mutableStateOf(false)
        private set
    var tileAdded by mutableStateOf(false)
        private set
    var tileHelp by mutableStateOf(false)
        private set

    /** The app lock. */
    var lockOn by mutableStateOf(false)
        private set
    var lockFingerprint by mutableStateOf(false)
        private set
    var lockDelayed by mutableStateOf(false)
        private set
    var fingerprintAvailable by mutableStateOf(false)
        private set
    val locked get() = lockOn && !Lock.open

    /** The user turned something on, but VPN permission has to come first. */
    private enum class Waiting { BLOCKING, LOGGING }
    private var waiting: Waiting? = null

    private var fingerprintPrompt: CancellationSignal? = null

    /** We are leaving this screen by ourselves, not the user. */
    private var openingOther = false

    // Must stay referenced: Android holds this listener only weakly. It also
    // catches the service turning itself off when another VPN takes over.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> readPrefs() }

    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        vpnRefused = it.resultCode != RESULT_OK
        if (!vpnRefused) vpnGranted()
    }
    private val notificationConsent = registerForActivityResult(ActivityResultContracts.RequestPermission()) { readPermissions() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        prefs.forgetNotifications()
        monitor = NetworkMonitor(this, Handler(mainLooper)) { connection = it }
        setupOpen = savedInstanceState?.getBoolean("setupOpen") ?: false
        waiting = savedInstanceState?.getString("waiting")?.let(Waiting::valueOf)
        readPrefs()
        readPermissions()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("setupOpen", setupOpen)
        outState.putString("waiting", waiting?.name)
    }

    override fun onStart() {
        super.onStart()
        Lock.entered()
        BlockVpnService.resume(this)
        prefs.addListener(prefsListener)
        readPrefs()
        tick()
        monitor.start()
    }

    /** Home or the list of recent apps: lock at once, as onStop() can come seconds later. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!openingOther && !prefs.lockDelayed) Lock.open = false
    }

    /** Also covers every other way to start an activity, such as Android's VPN question. */
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        openingOther = true
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onResume() {
        super.onResume()
        openingOther = false
        readPermissions() // They may have changed in Android's settings.
    }

    override fun onStop() {
        closeFingerprint()
        clock.removeCallbacksAndMessages(null)
        monitor.stop()
        prefs.removeListener(prefsListener)
        Lock.left(delayed = prefs.lockDelayed, rotating = isChangingConfigurations)
        super.onStop()
    }

    private fun tick() {
        now = System.currentTimeMillis()
        clock.removeCallbacksAndMessages(null)
        val next = (rules.mapNotNull { it.nextChange(now) } + listOfNotNull(temporary.focusEnd(now)) + (now / 60_000 + 1) * 60_000).min()
        clock.postDelayed(::tick, next - now)
    }

    protected open fun readPrefs() {
        enabled = prefs.enabled
        rules = prefs.rules
        temporary = prefs.temporary
        tileAdded = prefs.tileAdded
        logging = prefs.logging
        logApps = prefs.logApps
        logDays = prefs.logDays
        logWasFull = prefs.logWasFull
        lockOn = prefs.lockPassword != null
        lockFingerprint = prefs.lockFingerprint
        lockDelayed = prefs.lockDelayed
        // Keeps the contents out of the list of recent apps.
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!lockOn)
        else window.setFlags(if (lockOn) WindowManager.LayoutParams.FLAG_SECURE else 0, WindowManager.LayoutParams.FLAG_SECURE)
    }

    protected fun saveRules(changed: List<Rule>) {
        prefs.rules = changed
        apply()
    }

    /** Shows and applies changed [Prefs]. */
    protected fun apply() {
        readPrefs()
        tick()
        if (prefs.active) BlockVpnService.sync(this)
    }

    fun switchRule(rule: Rule, on: Boolean) = saveRules(rules.map { if (it.id == rule.id) it.copy(on = on, pause = null) else it })

    /** Lets the rule take a break, or ends it if [minutes] is null. */
    fun pauseRule(rule: Rule, minutes: Int?) {
        val pause = minutes?.let(Pause::of)
        saveRules(rules.map { if (it.id == rule.id) it.copy(pause = pause) else it })
    }

    fun switchBlocking(on: Boolean) {
        when {
            !on -> if (prefs.enabled) BlockVpnService.switch(this, false)
            // Null means that permission was granted earlier.
            VpnService.prepare(this) == null -> BlockVpnService.switch(this, true)
            else -> askThenTurnOn()
        }
    }

    protected fun askThenTurnOn() = ask(Waiting.BLOCKING)

    private fun ask(turnOn: Waiting) {
        waiting = turnOn
        readPermissions()
        setupOpen = true
    }

    fun switchLogging(on: Boolean) {
        when {
            !on -> if (prefs.logging) BlockVpnService.switchLogging(this, false)
            VpnService.prepare(this) == null -> BlockVpnService.switchLogging(this, true)
            else -> ask(Waiting.LOGGING)
        }
    }

    fun logApp(name: String, on: Boolean) {
        prefs.logApps = if (on) prefs.logApps + name else prefs.logApps - name
        if (prefs.logApps.isEmpty()) prefs.logging = false
        readPrefs()
        BlockVpnService.syncIfRunning(this)
    }

    fun keepLogsFor(days: Int) {
        prefs.logDays = days
        readPrefs()
        LogStore.get(this).cleanUpSoon()
    }

    // ---- Permissions ----

    private fun readPermissions() {
        // Unlike prepare(), this only looks and doesn't push out another active VPN.
        @Suppress("DEPRECATION")
        val vpn = getSystemService(AppOpsManager::class.java).checkOpNoThrow("android:activate_vpn", Process.myUid(), packageName)
        vpnAllowed = vpn == AppOpsManager.MODE_ALLOWED
        if (vpnAllowed) vpnRefused = false
        notificationsAllowed = getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        fingerprintAvailable = when {
            Build.VERSION.SDK_INT >= 30 -> getSystemService(BiometricManager::class.java)
                .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
            Build.VERSION.SDK_INT == 29 -> {
                @Suppress("DEPRECATION")
                getSystemService(BiometricManager::class.java).canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
            }
            Build.VERSION.SDK_INT == 28 -> packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
            else -> false
        }
    }

    // ---- App lock ----

    /** Turns the lock on with a new password, or changes the password. */
    fun setPassword(password: String, onDone: () -> Unit) = thread {
        val hash = Passwords.hash(password)
        runOnUiThread {
            Lock.open = true
            prefs.lockPassword = hash
            prefs.lockFailures = 0
            readPrefs()
            onDone()
        }
    }

    fun removeLock() {
        prefs.lockPassword = null
        prefs.lockFingerprint = false
        readPrefs()
    }

    fun useFingerprint(on: Boolean) {
        prefs.lockFingerprint = on
        readPrefs()
    }

    fun delayLock(on: Boolean) {
        prefs.lockDelayed = on
        readPrefs()
    }

    /** How long the user still has to wait after too many wrong passwords. */
    fun passwordWaitMs(): Long {
        val now = SystemClock.elapsedRealtime()
        // That clock starts again with the phone, and so does the wait.
        if (now < prefs.lockFailedAt) prefs.lockFailedAt = 0
        return (prefs.lockFailedAt + Passwords.waitMs(prefs.lockFailures) - now).coerceAtLeast(0)
    }

    fun tryPassword(password: String, onResult: (Boolean) -> Unit) {
        val stored = prefs.lockPassword ?: return onResult(true)
        // Counted before checking, so ending the app in between doesn't help.
        prefs.lockFailures++
        prefs.lockFailedAt = SystemClock.elapsedRealtime()
        thread {
            val right = Passwords.matches(password, stored)
            runOnUiThread {
                // The wait starts now, however long the check took.
                if (right) prefs.lockFailures = 0 else prefs.lockFailedAt = SystemClock.elapsedRealtime()
                onResult(right)
            }
        }
    }

    /** Shows Android's fingerprint question. Its other button leads back to the password. */
    fun askFingerprint(onSuccess: () -> Unit) {
        if (Build.VERSION.SDK_INT < 28) return
        val prompt = BiometricPrompt.Builder(this)
            .setTitle(getString(R.string.fingerprint_question))
            .setNegativeButton(getString(R.string.use_password), mainExecutor) { _, _ -> }
        if (Build.VERSION.SDK_INT >= 30) prompt.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        closeFingerprint()
        val signal = CancellationSignal().also { fingerprintPrompt = it }
        prompt.build().authenticate(signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                prefs.lockFailures = 0
                onSuccess()
            }

            override fun onAuthenticationError(code: Int, message: CharSequence) {
                // For example after too many wrong fingers. Leaving the prompt needs no message.
                val left = code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED || code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                if (!left) Toast.makeText(this@DaltActivity, message, Toast.LENGTH_LONG).show()
            }
        })
    }

    /** Takes our question back; otherwise it could show up again over another screen. */
    private fun closeFingerprint() {
        fingerprintPrompt?.cancel()
        fingerprintPrompt = null
    }

    // ---- Setup pop-up ----

    fun openSetup() {
        setupOpen = true
    }

    fun closeSetup() {
        setupOpen = false
        vpnRefused = false
        tileHelp = false
        waiting = null
        prefs.welcomed = true
    }

    fun allowVpn() {
        val request = VpnService.prepare(this)
        if (request == null) vpnGranted() else vpnConsent.launch(request)
    }

    private fun vpnGranted() {
        readPermissions()
        when (waiting ?: return) {
            Waiting.BLOCKING -> BlockVpnService.switch(this, true)
            Waiting.LOGGING -> BlockVpnService.switchLogging(this, true)
        }
        waiting = null
        if (notificationsAllowed) closeSetup()
    }

    fun changeVpn() = openSettings(Intent(Settings.ACTION_VPN_SETTINGS))

    fun allowNotifications() {
        // Android stops showing its question after two refusals. Then only its settings help.
        val canAsk = Build.VERSION.SDK_INT >= 33 &&
            (!prefs.askedNotifications || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))
        if (canAsk) {
            prefs.askedNotifications = true
            openingOther = true
            notificationConsent.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else changeNotifications()
    }

    fun changeNotifications() = openSettings(
        if (Build.VERSION.SDK_INT >= 26) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
    )

    fun addTile() {
        if (Build.VERSION.SDK_INT < 33) {
            tileHelp = true
            return
        }
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, DaltTile::class.java),
            getString(R.string.app_name),
            Icon.createWithResource(this, R.drawable.ic_shield),
            mainExecutor,
        ) { result ->
            val added = result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
                result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
            if (added) prefs.tileAdded = true
            tileHelp = !added
            readPrefs()
        }
    }

    protected fun openSettings(intent: Intent) = try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}
