package io.github.mohamadkrayem.dalt

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress

/** Finds out which app (uid) a connection inside the tunnel belongs to. */
class ConnectionOwner(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)!!

    /** Returns -1 when unknown. */
    @SuppressLint("NewApi")
    fun uidOf(protocol: Int, local: InetAddress, localPort: Int, remote: InetSocketAddress): Int {
        if (Build.VERSION.SDK_INT >= 29) {
            return manager.getConnectionOwnerUid(protocol, InetSocketAddress(local, localPort), remote)
        }
        // Older versions let any app read the kernel's connection tables.
        val name = if (protocol == Packets.TCP) "tcp" else "udp"
        for (file in listOf("/proc/net/${name}6", "/proc/net/$name")) {
            val uid = try {
                File(file).useLines { findUid(it, localPort, remote, protocol == Packets.UDP) }
            } catch (_: IOException) {
                -1
            }
            if (uid >= 0) return uid
        }
        return -1
    }

    companion object {
        /** Columns: number, local address:port, remote address:port, ..., uid (8th). All in hex. */
        fun findUid(lines: Sequence<String>, localPort: Int, remote: InetSocketAddress, allowUnconnected: Boolean): Int {
            val localEnd = ":%04X".format(localPort)
            // The kernel prints the address as a little-endian number.
            val remoteEnd = remote.address.address.reversed().joinToString("") { "%02X".format(it) } + ":%04X".format(remote.port)
            for (line in lines) {
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size < 8 || !parts[1].endsWith(localEnd)) continue
                if (parts[2].endsWith(remoteEnd) || allowUnconnected && parts[2].endsWith(":0000")) {
                    return parts[7].toIntOrNull() ?: -1
                }
            }
            return -1
        }
    }
}
