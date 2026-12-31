package io.github.mohamadkrayem.dalt

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.system.OsConstants
import android.util.Log
import androidx.core.content.ContextCompat
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keeps a local VPN tunnel that matches the rules for the current connection:
 *
 * - Only apps blocked: just those apps enter the tunnel, which nobody reads.
 * - Only sites blocked: just DNS lookups enter the tunnel and are filtered.
 * - Both: Android can't route per app and per destination at once, so all
 *   traffic enters the tunnel and [Relay] sorts it out.
 * - Logged apps enter the tunnel too, and [Relay] passes on and counts their traffic.
 *
 * Tunnel changes run one at a time on [worker].
 */
class BlockVpnService : VpnService() {
    /** What the running tunnel does. Uids are included as a reinstall changes them. */
    private data class Plan(
        val apps: Map<String, Int>,
        val filterSites: Boolean,
        val logged: Map<String, Int>,
        /** Lookups pass through Dalt, which is how it learns the names of sites. */
        val seesLookups: Boolean,
    )

    private lateinit var prefs: Prefs
    private lateinit var worker: Handler
    private lateinit var monitor: NetworkMonitor
    private lateinit var owner: ConnectionOwner

    private var tunnel: ParcelFileDescriptor? = null
    private var relay: Relay? = null
    private var plan: Plan? = null
    private var lastStart = 0
    @Volatile private var connection = Connection()
    @Volatile private var domains = emptySet<String>()
    /** The rules that apply now, or none while the main switch is off. */
    @Volatile private var rules = emptyList<Rule>()
    private val siteNames = SiteNames()
    @Volatile private var blockedToday = 0
    @Volatile private var countPending = false

    private val packageAdded = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            worker.post(::update)
        }
    }

    /** Asleep, the phone doesn't run our timer, so it is late then. An alarm limits that, and this ends it. */
    private val clock = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            worker.post(::update)
        }
    }
    private val nextChange = Runnable(::update)
    private val nextLook = Runnable(::update)

    override fun onCreate() {
        super.onCreate()
        running = true
        prefs = Prefs(this)
        owner = ConnectionOwner(this)
        worker = Handler(HandlerThread("dalt").apply { start() }.looper)
        monitor = NetworkMonitor(this, worker) {
            connection = it
            update()
        }
        monitor.start()
        registerReceiver(packageAdded, IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addDataScheme("package") })
        val clockEvents = IntentFilter(Intent.ACTION_SCREEN_ON).apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(RULE_CHANGES)
        }
        ContextCompat.registerReceiver(this, clock, clockEvents, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        // Every start must reach startForeground, even when we stop right after.
        showNotification()
        // Android's "Always-on VPN" (possible up to Android 8.0) starts the service itself, with this action.
        if (intent?.action == SERVICE_INTERFACE) prefs.enabled = true

        if (!prefs.active) {
            shutDown()
            return START_NOT_STICKY
        }
        ResumeJob.schedule(this)
        worker.post(::update)
        return START_STICKY
    }

    private fun shutDown() {
        if (!prefs.active) ResumeJob.cancel(this)
        forget { true }
        worker.post(::closeTunnel)
        stopForeground(STOP_FOREGROUND_REMOVE)
        // Does nothing if blocking was turned on again in the meantime.
        stopSelf(lastStart)
    }

    /** Another VPN took over, or the user disconnected us in system settings. */
    override fun onRevoke() {
        prefs.enabled = false
        prefs.logging = false
        shutDown()
    }

    override fun onDestroy() {
        running = false
        unregisterReceiver(packageAdded)
        unregisterReceiver(clock)
        getSystemService(AlarmManager::class.java).cancel(changeAlarm())
        monitor.stop()
        worker.post(::closeTunnel)
        worker.looper.quitSafely()
        super.onDestroy()
    }

    // ---- On the worker thread ----

    private fun update() {
        if (!prefs.active) return
        val now = System.currentTimeMillis()
        val all = if (prefs.enabled) prefs.rules else emptyList()
        if (prefs.enabled) checkLimits(now) else {
            worker.removeCallbacks(nextLook)
            forget { true }
        }
        val temporary = prefs.temporary
        val extra = if (prefs.enabled) temporary.rules(this, now, all) else emptyList()
        rules = all.appliedAt(now) + extra
        val ends = if (extra.isEmpty()) emptyList() else listOfNotNull(temporary.focusEnd(now), Limits.midnight(now, 1))
        waitFor((all.mapNotNull { it.nextChange(now) } + ends).minOrNull(), now)
        val blocked = Rules.combine(rules)
        domains = blocked.sites
        fun uids(names: Set<String>) = names.mapNotNull { name -> uidOf(name)?.let { name to it } }.toMap()
        // A fixed private DNS provider would be unreachable through our filter,
        // which would cut off all internet. The app shows a warning instead.
        val next = Plan(
            apps = uids(blocked.apps(connection.type)),
            filterSites = domains.isNotEmpty() && connection.privateDns == null,
            logged = uids(prefs.loggedNow),
            seesLookups = connection.privateDns == null,
        )
        if (next != plan) {
            if (next.apps.isEmpty() && next.logged.isEmpty() && !next.filterSites) {
                closeTunnel()
                plan = next
            } else if (!openTunnel(next)) {
                prefs.enabled = false
                prefs.logging = false
                Handler(mainLooper).post(::shutDown)
                return
            }
        }
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION, notification())
    }

    /** Looks at the rules again at [time], when one of them starts or stops. */
    private fun waitFor(time: Long?, now: Long) {
        worker.removeCallbacks(nextChange)
        val alarms = getSystemService(AlarmManager::class.java)
        if (time == null) return alarms.cancel(changeAlarm())
        worker.postDelayed(nextChange, time - now)
        // Android may delay this one, but it also comes while the phone sleeps.
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, changeAlarm())
    }

    /**
     * Finds the apps that have used up their time. Looks again when the next one could have,
     * but not while the screen is off, as no time passes for them then.
     */
    private fun checkLimits(now: Long) {
        worker.removeCallbacks(nextLook)
        val day = Limits.day(now)
        val limits = prefs.limits
        if (limits.isEmpty() || !Use.allowed(this)) {
            forget { true }
            return prefs.setUsedUp(day, emptySet())
        }
        val use = Use.read(this, Limits.midnight(now), now)
        val extra = prefs.extraMinutes(day)
        val apps = prefs.rules.let { rules -> limits.keys.associateWith { Limits.apps(it, rules) } }
        val left = limits.mapValues { (app, minutes) -> (minutes + (extra[app] ?: 0)) * Limits.MINUTE - apps.getValue(app).sumOf { use.times[it] ?: 0 } }
        prefs.setUsedUp(day, left.filterValues { it <= 0 }.keys)

        forget { app -> left[app].let { it == null || it > Limits.WARNING } }
        val told = prefs.limitNotes.filter { it.startsWith("$day|") }.toMutableSet()
        for ((app, rest) in left) {
            val total = limits.getValue(app) + (extra[app] ?: 0)
            if (rest <= 0) { if (told.add("$day|$app|$total|up")) tell(app, R.string.limit_reached, R.string.limit_reached_text) }
            // Not right after five minutes were added.
            else if (rest <= Limits.WARNING && total > Limits.EXTRA_MINUTES && app !in extra && told.add("$day|$app|$total|soon")) tell(app, R.string.limit_soon, R.string.limit_soon_text)
        }
        if (told != prefs.limitNotes) prefs.limitNotes = told

        if (!getSystemService(PowerManager::class.java).isInteractive) return
        left.mapNotNull { (app, rest) -> Limits.nextLook(rest, apps.getValue(app).any { it in use.inFront }) }.minOrNull()?.let { worker.postDelayed(nextLook, it) }
    }

    private fun changeAlarm() = PendingIntent.getBroadcast(this, 3, Intent(RULE_CHANGES).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE)

    /** Recovers from an unexpected relay failure. */
    private fun reopen() {
        plan = null
        update()
    }

    private fun openTunnel(next: Plan): Boolean {
        // Also makes us the current VPN app, e.g. when Android restarted this service.
        if (prepare(this) != null) return false
        // Every tunnel gets a fresh address: when Android removes the old tunnel it
        // kills all sockets on that address, which would include the new relay's.
        val local = InetAddress.getByAddress(byteArrayOf(10, 1, (100 + tunnelCount.getAndIncrement() % 100).toByte(), 1))
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(Relay.MTU)
            .addAddress(local, 32)
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false) // i.e. same as the real network
        // Logged apps must be able to look up names. A fixed private DNS provider can't be
        // reached through the relay; without a server of ours, Android asks it directly.
        if (next.logged.isEmpty() || next.seesLookups) builder.addDnsServer(Relay.DNS)
        if (next.filterSites) {
            if (next.apps.isEmpty() && next.logged.isEmpty()) {
                builder.addRoute(Relay.DNS, 32)
                // Everything that isn't DNS keeps using the real network.
                builder.allowFamily(OsConstants.AF_INET)
                builder.allowFamily(OsConstants.AF_INET6)
            } else {
                // IPv6 has no route here, so apps fall back to IPv4, which we relay.
                builder.addRoute("0.0.0.0", 0)
            }
        } else if (next.logged.isNotEmpty()) {
            builder.addRoute("0.0.0.0", 0)
            // Including Dalt: the relay answers these apps through the tunnel.
            (next.apps.keys + next.logged.keys + packageName).forEach { builder.addAllowedApplication(it) }
        } else {
            builder.addAddress("fd00:1:fd00:1::1", 128)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
            // Never empty here: with no allowed app, EVERY app would be captured.
            next.apps.keys.forEach { builder.addAllowedApplication(it) }
        }

        return try {
            // Null means that VPN permission is missing.
            val opened = builder.establish() ?: return false
            // The old tunnel is replaced only now, leaving no gap.
            closeTunnel()
            tunnel = opened
            plan = next
            if (next.filterSites || next.logged.isNotEmpty()) relay = startRelay(opened, local, next)
            true
        } catch (e: Exception) {
            Log.e("Dalt", "Could not open the tunnel", e)
            closeTunnel()
            false
        }
    }

    private fun startRelay(tunnel: ParcelFileDescriptor, local: InetAddress, plan: Plan): Relay {
        if (plan.logged.isNotEmpty()) countBlockedSoon()
        return Relay(
            vpn = this,
            tunnel = tunnel,
            local = local,
            relayAll = plan.apps.isNotEmpty() || plan.logged.isNotEmpty(),
            dnsServers = { connection.dnsServers },
            traffic = TrafficRules(local, plan),
            onFailure = { worker.postDelayed(::reopen, 1000) },
        )
    }

    /** Sorts the traffic of one tunnel, and logs that of the chosen apps. */
    private inner class TrafficRules(private val local: InetAddress, plan: Plan) : Relay.Traffic {
        private val blockedUids = plan.apps.values.toSet()
        // Apps that share an identity can't be told apart, so one stands for all.
        private val logged = plan.logged.entries.associate { (name, uid) -> uid to name }
        private val store = if (logged.isEmpty()) null else LogStore.get(this@BlockVpnService)
        private val connections = Attempts(40_000, sliding = true)
        private val lookups = Attempts(2_000, sliding = false)
        private val allowed = Relay.Traffic.Verdict(true)
        private val refused = Relay.Traffic.Verdict(false)

        override fun connect(protocol: Int, localPort: Int, remote: InetSocketAddress): Relay.Traffic.Verdict {
            val uid = owner.uidOf(protocol, local, localPort, remote)
            // Unknown owner: drop this packet. The app resends, and we look again.
            if (uid < 0) return refused
            val blocked = uid in blockedUids
            val app = logged[uid] ?: return if (blocked) refused else allowed
            if (blocked && !connections.isNew(listOf(protocol, localPort, remote), now())) return refused
            val site = siteNames.find(uid, Packets.i32(remote.address.address, 0))
            val entry = store!!.add(LogEntry(
                app, now(), site?.name, site?.uncertain ?: false, if (protocol == Packets.TCP) "TCP" else "UDP",
                remote.address.hostAddress, remote.port, if (blocked) blockers(app) else emptyList(), blocked = blocked,
            ))
            if (!blocked) return Relay.Traffic.Verdict(true, entry)
            entry.close()
            countBlockedSoon()
            return refused
        }

        override fun refuses(localPort: Int, site: String): Boolean {
            val siteBlocked = Rules.isDomainBlocked(site, domains)
            if (store == null) return siteBlocked
            val uid = owner.uidOf(Packets.UDP, local, localPort, Relay.DNS_ADDRESS)
            val appBlocked = uid in blockedUids
            if (!siteBlocked && !appBlocked) return false
            val app = logged[uid] ?: return true
            if (!lookups.isNew(uid to site, now())) return true
            countBlockedSoon()
            store.add(LogEntry(
                app, now(), site, false, "DNS", null, 53,
                ((if (appBlocked) blockers(app) else emptyList()) + Rules.blockingSite(rules, site).map(::nameOf)).distinct(), blocked = true,
            )).close()
            return true
        }

        override fun answered(localPort: Int, message: ByteArray, length: Int) {
            if (store == null) return
            val (site, addresses) = Dns.answer(message, length) ?: return
            if (addresses.isNotEmpty()) siteNames.learn(owner.uidOf(Packets.UDP, local, localPort, Relay.DNS_ADDRESS), site, addresses)
        }

        private fun blockers(app: String) = Rules.blockingApp(rules, app, connection.type).map(::nameOf)
        private fun nameOf(rule: Rule) = rule.name.ifBlank { getString(R.string.unnamed) }
        private fun now() = System.currentTimeMillis()
    }

    private fun closeTunnel() {
        relay?.stop()
        relay = null
        tunnel?.close()
        tunnel = null
        plan = null
    }

    private fun uidOf(name: String): Int? = try {
        packageManager.getApplicationInfo(name, 0).uid
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    // ---- Notification ----

    private fun showNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(NOTIFICATION, notification())
        }
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        val logged = prefs.loggedNow.size
        val text = listOfNotNull(
            if (prefs.enabled) summary(this, prefs.rules, prefs.temporary, connection, System.currentTimeMillis()) else null,
            if (logged > 0) resources.getQuantityString(R.plurals.apps_logged, logged, logged) else null,
        ).joinToString(" · ")
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle(getString(connectionName(connection.type)))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .apply { if (logged > 0 && blockedToday > 0) addAction(blockedAction()) }
            .build()
    }

    /** Says that an app is about to run out of time, or just did. */
    private fun tell(app: String, title: Int, text: Int) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
            NotificationChannel(LIMITS_CHANNEL, getString(R.string.limits), NotificationManager.IMPORTANCE_DEFAULT)
        )
        val label = prefs.rules.find { Limits.key(it) == app }?.run { name.ifBlank { getString(R.string.unnamed) } } ?: runCatching { packageManager.getApplicationInfo(app, 0).loadLabel(packageManager).toString() }.getOrDefault(app)
        val intent = Intent(this, MainActivity::class.java).putExtra(MainActivity.OPEN_LIMITS, true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, LIMITS_CHANNEL)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        manager.notify(app, LIMIT_NOTIFICATION, builder
            .setSmallIcon(R.drawable.ic_hourglass)
            .setContentTitle(getString(title, label))
            .setContentText(getString(text))
            .setContentIntent(PendingIntent.getActivity(this, 4, intent, PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build())
    }

    /** Removes what [tell] said about an app when it is no longer true. */
    private fun forget(outdated: (String) -> Boolean) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        for (note in manager.activeNotifications) {
            val app = note.tag
            if (note.id == LIMIT_NOTIFICATION && app != null && outdated(app)) manager.cancel(app, LIMIT_NOTIFICATION)
        }
    }

    /** "57 blocked today" leads to the list. */
    private fun blockedAction(): Notification.Action {
        val intent = Intent(this, MainActivity::class.java).putExtra(MainActivity.OPEN_BLOCKED, true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(this, 2, intent, PendingIntent.FLAG_IMMUTABLE)
        val text = resources.getQuantityString(R.plurals.blocked_today, blockedToday, blockedToday)
        return Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_shield), text, open).build()
    }

    /** Brings that number up to date a little later, however many requests are blocked until then. */
    private fun countBlockedSoon() {
        if (countPending) return
        countPending = true
        worker.postDelayed({
            countPending = false
            blockedToday = LogStore.get(this).blockedCount(startOfToday())
            if (prefs.active) getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION, notification())
        }, 5_000)
    }

    companion object {
        private const val CHANNEL = "blocking"
        private const val NOTIFICATION = 1
        private const val LIMITS_CHANNEL = "limits"
        private const val LIMIT_NOTIFICATION = 2
        private const val RULE_CHANGES = "io.github.mohamadkrayem.dalt.RULE_CHANGES"

        /** Whether the service exists. Only used on the main thread. */
        private var running = false

        /** Counts on when the service restarts, as its old tunnel may still be closing. */
        private val tunnelCount = AtomicInteger()

        fun connectionName(type: NetworkType?) = when (type) {
            NetworkType.WIFI -> R.string.on_wifi
            NetworkType.MOBILE -> R.string.on_mobile
            null -> R.string.offline
        }

        /** For example "2 apps and 1 site blocked", as it applies on [connection]. */
        fun summary(context: Context, rules: List<Rule>, temporary: Temporary, connection: Connection, now: Long): String {
            val res = context.resources
            val applied = rules.appliedAt(now) + temporary.rules(context, now, rules)
            if (applied.isEmpty()) return ScheduleText.nextRule(context, rules, now) ?: res.getString(R.string.no_active_rules)
            val blocked = Rules.combine(applied)
            val apps = blocked.apps(connection.type).size
            val sites = if (connection.privateDns == null) blocked.sites.size else 0
            val text = res.getString(
                R.string.summary,
                res.getQuantityString(R.plurals.apps, apps, apps),
                res.getQuantityString(R.plurals.sites, sites, sites),
            )
            val focus = temporary.focusEnd(now)?.takeIf { temporary.focusApps.isNotEmpty() || temporary.focusRules.isNotEmpty() } ?: return text
            return "$text · ${res.getString(R.string.focus_until, ScheduleText.time(context, focus))}"
        }

        /** Turns blocking on or off. For on, VPN permission must already be granted. */
        fun switch(context: Context, on: Boolean) {
            Prefs(context).enabled = on
            sync(context)
        }

        /** The same for logging. */
        fun switchLogging(context: Context, on: Boolean) {
            Prefs(context).logging = on
            sync(context)
        }

        /** Applies the current [Prefs] unless there is nothing to apply them to. */
        fun syncIfRunning(context: Context) {
            if (running || Prefs(context).active) sync(context)
        }

        /**
         * Makes the main switch true to its word: resumes blocking if Android ended the service
         * (reboot, app update, force stop), and turns the switch off if permission is gone.
         */
        fun resume(context: Context) {
            val prefs = Prefs(context)
            when {
                !prefs.active -> return
                // prepare() is only asked while enabled: it would push out another active VPN.
                prepare(context) != null -> {
                    prefs.enabled = false
                    prefs.logging = false
                    if (running) sync(context) // Lets the service end itself.
                }
                !running -> sync(context)
            }
        }

        /** Applies the current [Prefs]. */
        fun sync(context: Context) {
            val intent = Intent(context, BlockVpnService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        }
    }
}
