package io.github.mohamadkrayem.dalt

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
import android.content.res.Resources
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import android.util.Log
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keeps a local VPN tunnel that matches the rules for the current connection:
 *
 * - Only apps blocked: just those apps enter the tunnel, which nobody reads.
 * - Only sites blocked: just DNS lookups enter the tunnel and are filtered.
 * - Both: Android can't route per app and per destination at once, so all
 *   traffic enters the tunnel and [Relay] sorts it out.
 *
 * Tunnel changes run one at a time on [worker].
 */
class BlockVpnService : VpnService() {
    /** What the running tunnel does. Uids are included as a reinstall changes them. */
    private data class Plan(val apps: Map<String, Int>, val filterSites: Boolean)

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

    private val packageAdded = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            worker.post(::update)
        }
    }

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
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        // Every start must reach startForeground, even when we stop right after.
        showNotification()
        // Android's "Always-on VPN" (possible up to Android 8.0) starts the service itself, with this action.
        if (intent?.action == SERVICE_INTERFACE) prefs.enabled = true

        if (!prefs.enabled) {
            shutDown()
            return START_NOT_STICKY
        }
        worker.post(::update)
        return START_STICKY
    }

    private fun shutDown() {
        worker.post(::closeTunnel)
        stopForeground(STOP_FOREGROUND_REMOVE)
        // Does nothing if blocking was turned on again in the meantime.
        stopSelf(lastStart)
    }

    /** Another VPN took over, or the user disconnected us in system settings. */
    override fun onRevoke() {
        prefs.enabled = false
        shutDown()
    }

    override fun onDestroy() {
        running = false
        unregisterReceiver(packageAdded)
        monitor.stop()
        worker.post(::closeTunnel)
        worker.looper.quitSafely()
        super.onDestroy()
    }

    // ---- On the worker thread ----

    private fun update() {
        if (!prefs.enabled) return
        val blocked = Rules.combine(prefs.rules)
        domains = blocked.sites
        val apps = blocked.apps(connection.type).mapNotNull { name -> uidOf(name)?.let { name to it } }.toMap()
        // A fixed private DNS provider would be unreachable through our filter,
        // which would cut off all internet. The app shows a warning instead.
        val next = Plan(apps, filterSites = domains.isNotEmpty() && connection.privateDns == null)
        if (next != plan) {
            if (next.apps.isEmpty() && !next.filterSites) {
                closeTunnel()
                plan = next
            } else if (!openTunnel(next)) {
                prefs.enabled = false
                Handler(mainLooper).post(::shutDown)
                return
            }
        }
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION, notification())
    }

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
            .addDnsServer(Relay.DNS)
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false) // i.e. same as the real network
        if (next.filterSites) {
            if (next.apps.isEmpty()) {
                builder.addRoute(Relay.DNS, 32)
                // Everything that isn't DNS keeps using the real network.
                builder.allowFamily(OsConstants.AF_INET)
                builder.allowFamily(OsConstants.AF_INET6)
            } else {
                // IPv6 has no route here, so apps fall back to IPv4, which we relay.
                builder.addRoute("0.0.0.0", 0)
            }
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
            if (next.filterSites) relay = startRelay(opened, local, next)
            true
        } catch (e: Exception) {
            Log.e("Dalt", "Could not open the tunnel", e)
            closeTunnel()
            false
        }
    }

    private fun startRelay(tunnel: ParcelFileDescriptor, local: InetAddress, plan: Plan): Relay {
        val blockedUids = plan.apps.values.toSet()
        return Relay(
            vpn = this,
            tunnel = tunnel,
            local = local,
            relayAll = blockedUids.isNotEmpty(),
            dnsServers = { connection.dnsServers },
            domains = { domains },
            isAllowed = { protocol: Int, port: Int, remote ->
                val uid = owner.uidOf(protocol, local, port, remote)
                // Unknown owner: drop this packet. The app resends, and we look again.
                uid >= 0 && uid !in blockedUids
            },
            onFailure = { worker.postDelayed(::reopen, 1000) },
        )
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
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val blocked = Rules.combine(prefs.rules)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle(getString(connectionName(connection.type)))
            .setContentText(summary(resources, blocked, connection))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "blocking"
        private const val NOTIFICATION = 1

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
        fun summary(res: Resources, blocked: Blocked, connection: Connection): String {
            val apps = blocked.apps(connection.type).size
            val sites = if (connection.privateDns == null) blocked.sites.size else 0
            return res.getString(
                R.string.summary,
                res.getQuantityString(R.plurals.apps, apps, apps),
                res.getQuantityString(R.plurals.sites, sites, sites),
            )
        }

        /** Turns blocking on or off. For on, VPN permission must already be granted. */
        fun switch(context: Context, on: Boolean) {
            Prefs(context).enabled = on
            sync(context)
        }

        /**
         * Makes the main switch true to its word: resumes blocking if Android ended the service
         * (reboot, app update, force stop), and turns the switch off if permission is gone.
         */
        fun resume(context: Context) {
            val prefs = Prefs(context)
            when {
                !prefs.enabled -> return
                // prepare() is only asked while enabled: it would push out another active VPN.
                prepare(context) != null -> {
                    prefs.enabled = false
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
