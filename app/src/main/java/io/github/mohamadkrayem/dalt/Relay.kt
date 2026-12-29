package io.github.mohamadkrayem.dalt

import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

/**
 * Handles the packets that arrive in the tunnel.
 *
 * - DNS queries are answered "not found" for blocked sites, and forwarded otherwise.
 * - With [relayAll], all other traffic arrives here too. It is dropped for blocked
 *   apps and relayed for the rest. For TCP, packets are bounced to a server socket
 *   on this device, so that Android's own TCP stack does the hard work.
 */
class Relay(
    private val vpn: VpnService,
    private val tunnel: ParcelFileDescriptor,
    /** This tunnel's own address, as given to the VPN builder. */
    private val local: InetAddress,
    private val relayAll: Boolean,
    private val dnsServers: () -> List<InetAddress>,
    private val traffic: Traffic,
    private val onFailure: () -> Unit,
) {
    /** Decides what may pass, and hears what happens. Called on the relay's threads. */
    interface Traffic {
        class Verdict(val allowed: Boolean, val log: LiveEntry? = null)

        /** A new connection: may it pass, and should its data be counted? */
        fun connect(protocol: Int, localPort: Int, remote: InetSocketAddress): Verdict

        /** Whether this lookup is refused. */
        fun refuses(localPort: Int, site: String): Boolean

        fun answered(localPort: Int, message: ByteArray, length: Int)
    }

    private val localIp = Packets.i32(local.address, 0)
    private class Session(val port: Int, val log: LiveEntry?) {
        @Volatile var lastUsed = now()
        @Volatile var closed = false
    }

    private data class FlowKey(val localPort: Int, val ip: Int, val port: Int)
    private class Flow(val key: FlowKey, val channel: DatagramChannel, val targets: List<InetSocketAddress>, val dns: Boolean, val log: LiveEntry?) {
        @Volatile var lastUsed = now()
    }

    private class Side(val channel: SocketChannel, val isApp: Boolean) {
        val received: ByteBuffer = ByteBuffer.allocate(32 * 1024)
        var ended = false
        var outputClosed = false
        lateinit var key: SelectionKey
        lateinit var peer: Side
        lateinit var session: Session
    }

    private val sessions = ConcurrentHashMap<Long, Session>()
    private val flows = ConcurrentHashMap<FlowKey, Flow>()
    private val registrations = ConcurrentLinkedQueue<Flow>()
    private val output = FileOutputStream(tunnel.fileDescriptor)
    private val selector = Selector.open()
    private val wakePipe = Os.pipe()
    private val server: ServerSocketChannel?
    private val serverPort: Int
    @Volatile private var running = true
    private val threads: List<Thread>

    init {
        server = if (relayAll) ServerSocketChannel.open().apply {
            configureBlocking(false)
            socket().bind(InetSocketAddress(local, 0), 256)
            register(selector, SelectionKey.OP_ACCEPT)
        } else null
        serverPort = server?.socket()?.localPort ?: -1
        threads = listOf(
            thread(name = "tunnel-reader") { guard { readTunnel() } },
            thread(name = "tunnel-sockets") { guard { runSockets() } },
        )
    }

    /** Stops both threads. Call before closing the tunnel. */
    fun stop() {
        running = false
        try {
            Os.write(wakePipe[1], byteArrayOf(1), 0, 1)
        } catch (_: ErrnoException) {
        }
        selector.wakeup()
        threads.forEach { it.join(2000) }
        selector.keys().toList().forEach { closeQuietly(it.channel()) }
        flows.values.forEach { it.log?.close(); closeQuietly(it.channel) }
        sessions.values.forEach { it.log?.close() }
        closeQuietly(selector)
        wakePipe.forEach { runCatching { Os.close(it) } }
    }

    private fun guard(block: () -> Unit) = try {
        block()
    } catch (e: Exception) {
        if (running) {
            Log.e(TAG, "Relay stopped", e)
            onFailure()
        }
        Unit
    }

    // ---- Tunnel side ----

    private fun readTunnel() {
        val packet = ByteArray(32 * 1024)
        val polls = arrayOf(
            StructPollfd().apply { fd = tunnel.fileDescriptor; events = OsConstants.POLLIN.toShort() },
            StructPollfd().apply { fd = wakePipe[0]; events = OsConstants.POLLIN.toShort() },
        )
        while (running) {
            try {
                Os.poll(polls, -1)
                if (!running) return
                val events = polls[0].revents.toInt()
                if (events and OsConstants.POLLIN != 0) {
                    val length = Os.read(tunnel.fileDescriptor, packet, 0, packet.size)
                    if (length > 0) handle(packet, length)
                } else if (events != 0) {
                    return // The tunnel was taken down by Android.
                }
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.EAGAIN && e.errno != OsConstants.EINTR) throw e
            } catch (e: IOException) {
                Log.w(TAG, "Packet dropped: $e")
            }
        }
    }

    private fun handle(p: ByteArray, length: Int) {
        if (length < 20 || Packets.u8(p, 0) ushr 4 != 4) return
        val start = (Packets.u8(p, 0) and 0x0F) * 4
        val total = Packets.u16(p, 2)
        if (start < 20 || total > length || Packets.u16(p, 6) and 0x3FFF != 0) return // malformed or fragment
        when (Packets.u8(p, 9)) {
            Packets.UDP -> if (total >= start + 8) handleUdp(p, start, total)
            Packets.TCP -> if (relayAll && total >= start + 20) handleTcp(p, start, total)
        }
    }

    private fun handleTcp(p: ByteArray, tcp: Int, total: Int) {
        val dst = Packets.i32(p, 16)
        val srcPort = Packets.u16(p, tcp)
        val dstPort = Packets.u16(p, tcp + 2)
        if (srcPort == serverPort) {
            // Our server answering: make it look like it came from the real remote.
            val session = sessions[sessionKey(dst, dstPort)] ?: return
            session.lastUsed = now()
            Packets.reflectTcp(p, tcp, 0, session.port)
        } else {
            if (dst == DNS_IP) return
            val key = sessionKey(dst, srcPort)
            var session = sessions[key]
            val isSyn = Packets.u8(p, tcp + 13) and 0x12 == 0x02
            if (isSyn && (session == null || session.closed || session.port != dstPort)) {
                val verdict = traffic.connect(Packets.TCP, srcPort, address(dst, dstPort))
                if (!verdict.allowed) return
                session = Session(dstPort, verdict.log).also { sessions.put(key, it)?.log?.close() }
            }
            if (session == null || session.port != dstPort) return
            session.lastUsed = now()
            Packets.reflectTcp(p, tcp, 2, serverPort)
        }
        output.write(p, 0, total)
    }

    private fun handleUdp(p: ByteArray, udp: Int, total: Int) {
        val dst = Packets.i32(p, 16)
        val srcPort = Packets.u16(p, udp)
        val dstPort = Packets.u16(p, udp + 2)
        val payload = p.copyOfRange(udp + 8, total)
        val isDns = dstPort == 53
        if (isDns) {
            val name = Dns.queryName(payload, payload.size)
            if (name != null && traffic.refuses(srcPort, name)) {
                val reply = Dns.notFound(payload, payload.size)
                output.write(Packets.buildUdp(dst, dstPort, localIp, srcPort, reply, reply.size))
                return
            }
        }
        if (dst == DNS_IP && !isDns) return
        if (dst ushr 28 == 0xE || dst == -1) return // multicast and broadcast

        val key = FlowKey(srcPort, dst, dstPort)
        val flow = flows[key] ?: openFlow(key, isDns) ?: return
        flow.lastUsed = now()
        flow.log?.sent(payload.size)
        var sent = false
        for (target in flow.targets) {
            try {
                flow.channel.send(ByteBuffer.wrap(payload), target)
                sent = true
            } catch (e: IOException) {
                // For DNS, e.g. an IPv6 server that can't be reached; the other one may work.
            }
        }
        if (!sent) removeFlow(flow)
    }

    private fun openFlow(key: FlowKey, dns: Boolean): Flow? {
        var log: LiveEntry? = null
        val targets = if (key.ip == DNS_IP) {
            dnsServers().take(2).map { InetSocketAddress(it, 53) }
        } else {
            val target = address(key.ip, key.port)
            val verdict = traffic.connect(Packets.UDP, key.localPort, target)
            if (!verdict.allowed) return null
            log = verdict.log
            listOf(target)
        }
        if (targets.isEmpty()) return null
        if (flows.size >= MAX_FLOWS) flows.values.minByOrNull { it.lastUsed }?.let(::removeFlow)
        val channel = DatagramChannel.open()
        channel.configureBlocking(false)
        if (!vpn.protect(channel.socket())) {
            channel.close()
            log?.close()
            return null
        }
        val flow = Flow(key, channel, targets, dns, log)
        flows[key] = flow
        registrations.add(flow)
        selector.wakeup()
        return flow
    }

    private fun removeFlow(flow: Flow) {
        flows.remove(flow.key, flow)
        flow.log?.close()
        closeQuietly(flow.channel)
    }

    // ---- Real network side ----

    private fun runSockets() {
        val datagram = ByteBuffer.allocate(64 * 1024)
        var nextSweep = now() + SWEEP_MS
        while (running) {
            selector.select(SWEEP_MS)
            while (true) {
                val flow = registrations.poll() ?: break
                if (flow.channel.isOpen) flow.channel.register(selector, SelectionKey.OP_READ, flow)
            }
            val ready = selector.selectedKeys().iterator()
            while (ready.hasNext()) {
                val key = ready.next()
                ready.remove()
                if (!key.isValid) continue
                when (val owner = key.attachment()) {
                    null -> accept()
                    is Flow -> receive(owner, datagram)
                    is Side -> try {
                        transfer(owner, key)
                    } catch (_: IOException) {
                        reset(owner)
                    }
                }
            }
            if (now() >= nextSweep) {
                sweep()
                nextSweep = now() + SWEEP_MS
            }
        }
    }

    private fun receive(flow: Flow, buffer: ByteBuffer) {
        try {
            while (true) {
                buffer.clear()
                val from = flow.channel.receive(buffer) ?: return
                if (from !in flow.targets) continue
                flow.lastUsed = now()
                var data = buffer.array()
                var length = buffer.position()
                flow.log?.received(length)
                if (flow.dns) {
                    traffic.answered(flow.key.localPort, data, length)
                    Dns.clampTtl(data, length, DNS_CACHE_SECONDS)
                    if (length > MTU - 28) {
                        data = Dns.truncated(data, length)
                        length = data.size
                    }
                }
                if (length > MTU - 28) continue
                output.write(Packets.buildUdp(flow.key.ip, flow.key.port, localIp, flow.key.localPort, data, length))
            }
        } catch (_: IOException) {
            removeFlow(flow)
        }
    }

    private fun accept() {
        while (true) {
            val client = server?.accept() ?: return
            var remote: SocketChannel? = null
            var log: LiveEntry? = null
            try {
                val from = client.socket().remoteSocketAddress as InetSocketAddress
                val session = sessions[sessionKey(Packets.i32(from.address.address, 0), from.port)]
                    ?: throw IOException("unknown connection")
                log = session.log
                client.configureBlocking(false)
                client.socket().tcpNoDelay = true
                remote = SocketChannel.open()
                remote.configureBlocking(false)
                remote.socket().tcpNoDelay = true
                if (!vpn.protect(remote.socket())) throw IOException("protect failed")
                val near = Side(client, isApp = true)
                val far = Side(remote, isApp = false)
                near.peer = far
                far.peer = near
                near.session = session
                far.session = session
                val connected = remote.connect(InetSocketAddress(from.address, session.port))
                near.key = client.register(selector, 0, near)
                far.key = remote.register(selector, if (connected) 0 else SelectionKey.OP_CONNECT, far)
                if (connected) updateInterest(near)
            } catch (_: IOException) {
                log?.close()
                runCatching { client.socket().setSoLinger(true, 0) }
                closeQuietly(client)
                remote?.let(::closeQuietly)
            }
        }
    }

    private fun transfer(side: Side, key: SelectionKey) {
        if (key.isConnectable) side.channel.finishConnect()
        if (key.isReadable) {
            val start = side.received.position()
            val count = side.channel.read(side.received)
            if (count < 0) side.ended = true
            else if (side.isApp) side.session.log?.sent(side.received.array(), start, count)
            else side.session.log?.received(count)
        }
        flush(side)
        flush(side.peer)
        if (side.outputClosed && side.peer.outputClosed) close(side) else updateInterest(side)
    }

    /** Passes on what [from] received, then its end-of-stream. */
    private fun flush(from: Side) {
        val to = from.peer
        if (from.received.position() > 0) {
            from.received.flip()
            to.channel.write(from.received)
            from.received.compact()
        }
        if (from.ended && from.received.position() == 0 && !to.outputClosed) {
            to.channel.socket().shutdownOutput()
            to.outputClosed = true
        }
    }

    private fun updateInterest(side: Side) {
        for (s in listOf(side, side.peer)) {
            var ops = 0
            if (!s.ended && s.received.hasRemaining()) ops = ops or SelectionKey.OP_READ
            if (s.peer.received.position() > 0) ops = ops or SelectionKey.OP_WRITE
            s.key.interestOps(ops)
        }
    }

    private fun close(side: Side) {
        side.session.lastUsed = now()
        side.session.closed = true
        side.session.log?.close()
        closeQuietly(side.channel)
        closeQuietly(side.peer.channel)
    }

    /** Closes with an error, so the app notices the failure immediately. */
    private fun reset(side: Side) {
        for (s in listOf(side, side.peer)) runCatching { s.channel.socket().setSoLinger(true, 0) }
        close(side)
    }

    private fun sweep() {
        val time = now()
        for (flow in flows.values) {
            if (time - flow.lastUsed > if (flow.dns) 10_000 else 90_000) removeFlow(flow)
        }
        for (key in selector.keys()) {
            val side = key.attachment() as? Side ?: continue
            val idle = time - side.session.lastUsed
            val halfClosed = side.ended || side.peer.ended
            if (key.isValid && idle > if (halfClosed) 5 * 60_000 else 2 * 3600_000) reset(side)
        }
        // Closed sessions linger briefly for the final packets; the rest is a
        // handshake that never completed.
        val live = selector.keys().mapNotNullTo(HashSet()) { k -> (k.attachment() as? Side)?.session?.takeIf { k.isValid } }
        sessions.entries.removeAll { (_, s) -> (s !in live && time - s.lastUsed > 60_000).also { if (it) s.log?.close() } }
    }

    companion object {
        private const val TAG = "Dalt"
        private const val SWEEP_MS = 5_000L
        private const val MAX_FLOWS = 400
        private const val DNS_CACHE_SECONDS = 30
        const val MTU = 1500
        const val DNS = "10.1.10.2"
        val DNS_ADDRESS = InetSocketAddress(InetAddress.getByName(DNS), 53)
        private const val DNS_IP = 0x0A010A02

        private fun now() = System.nanoTime() / 1_000_000
        private fun sessionKey(ip: Int, port: Int) = (ip.toLong() shl 16) or port.toLong()
        private fun address(ip: Int, port: Int) = InetSocketAddress(InetAddress.getByAddress(Packets.ipBytes(ip)), port)
        private fun closeQuietly(c: java.io.Closeable) {
            try {
                c.close()
            } catch (_: IOException) {
            }
        }
    }
}
