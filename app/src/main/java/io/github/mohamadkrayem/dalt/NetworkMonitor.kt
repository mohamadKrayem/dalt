package io.github.mohamadkrayem.dalt

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import java.net.InetAddress

/** The real connection underneath the VPN. [type] is null while offline. */
data class Connection(
    val type: NetworkType? = null,
    val dnsServers: List<InetAddress> = emptyList(),
    /** Set when the user chose a fixed "Private DNS" provider in Android's settings. */
    val privateDns: String? = null,
)

/** Reports the current [Connection] on [handler]'s thread, now and after each change. */
class NetworkMonitor(context: Context, private val handler: Handler, private val onChange: (Connection) -> Unit) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)!!
    private val capabilities = LinkedHashMap<Network, NetworkCapabilities>()
    private val links = HashMap<Network, LinkProperties>()
    private var last: Connection? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = update { capabilities[network] = caps }
        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) = update { links[network] = link }
        override fun onLost(network: Network) = update {
            capabilities.remove(network)
            links.remove(network)
        }
    }

    fun start() {
        // By default such a request matches real networks only, never a VPN.
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        manager.registerNetworkCallback(request, callback)
        handler.postDelayed(report, OFFLINE_DELAY_MS)
    }

    fun stop() {
        manager.unregisterNetworkCallback(callback)
        handler.removeCallbacks(report)
    }

    private val report = Runnable {
        val now = current()
        if (now != last) {
            last = now
            onChange(now)
        }
    }

    private fun update(change: () -> Unit) {
        handler.post {
            change()
            handler.removeCallbacks(report)
            // A new network reports its capabilities just before its links.
            if (capabilities.isEmpty() || capabilities.keys.any { it !in links }) handler.postDelayed(report, OFFLINE_DELAY_MS)
            else report.run()
        }
    }

    /** Same preference as Android itself: a working network first, then Wi-Fi over mobile. */
    private fun current(): Connection {
        val (network, caps) = capabilities.entries.maxByOrNull { (_, c) ->
            (if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 2 else 0) + (if (isMobile(c)) 0 else 1)
        } ?: return Connection()
        val link = links[network]
        return Connection(
            type = if (isMobile(caps)) NetworkType.MOBILE else NetworkType.WIFI,
            dnsServers = link?.dnsServers.orEmpty().toList(),
            privateDns = if (Build.VERSION.SDK_INT >= 28) link?.privateDnsServerName else null,
        )
    }

    private fun isMobile(caps: NetworkCapabilities) = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)

    private companion object {
        const val OFFLINE_DELAY_MS = 300L
    }
}
