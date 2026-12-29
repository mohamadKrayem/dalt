package io.github.mohamadkrayem.dalt

/** Minimal IPv4/TCP/UDP field access on raw packets (IP header at offset 0). */
object Packets {
    const val TCP = 6
    const val UDP = 17

    fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    fun u16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)
    fun i32(b: ByteArray, i: Int) = (u16(b, i) shl 16) or u16(b, i + 2)
    fun put16(b: ByteArray, i: Int, v: Int) {
        b[i] = (v ushr 8).toByte()
        b[i + 1] = v.toByte()
    }
    fun put32(b: ByteArray, i: Int, v: Int) {
        put16(b, i, v ushr 16)
        put16(b, i + 2, v)
    }

    fun ipBytes(ip: Int) = ByteArray(4).also { put32(it, 0, ip) }

    /** Sums 16-bit words; feed the result back in as [start] to continue a sum. */
    fun sum(b: ByteArray, from: Int, length: Int, start: Long = 0): Long {
        var total = start
        var i = from
        val end = from + length
        while (i + 1 < end) {
            total += u16(b, i)
            i += 2
        }
        if (i < end) total += u8(b, i) shl 8
        return total
    }

    fun finish(sum: Long): Int {
        var s = sum
        while (s ushr 16 != 0L) s = (s and 0xFFFF) + (s ushr 16)
        return s.toInt().inv() and 0xFFFF
    }

    /**
     * Bounces a TCP packet back into the device: swaps the two addresses and
     * replaces one port. Swapping doesn't alter checksums, so only the port
     * change has to be folded into the TCP checksum (RFC 1624).
     */
    fun reflectTcp(b: ByteArray, tcp: Int, portOffset: Int, newPort: Int) {
        val src = i32(b, 12)
        put32(b, 12, i32(b, 16))
        put32(b, 16, src)
        val at = tcp + portOffset
        val old = u16(b, at)
        put16(b, at, newPort)
        val check = tcp + 16
        put16(b, check, finish((u16(b, check).inv() and 0xFFFF).toLong() + (old.inv() and 0xFFFF) + newPort))
    }

    fun buildUdp(src: Int, srcPort: Int, dst: Int, dstPort: Int, payload: ByteArray, length: Int): ByteArray {
        val udpLength = 8 + length
        val p = ByteArray(20 + udpLength)
        p[0] = 0x45
        put16(p, 2, p.size)
        put16(p, 6, 0x4000) // don't fragment
        p[8] = 64
        p[9] = UDP.toByte()
        put32(p, 12, src)
        put32(p, 16, dst)
        put16(p, 10, finish(sum(p, 0, 20)))
        put16(p, 20, srcPort)
        put16(p, 22, dstPort)
        put16(p, 24, udpLength)
        payload.copyInto(p, 28, 0, length)
        val check = finish(sum(p, 20, udpLength, sum(p, 12, 8) + UDP + udpLength))
        put16(p, 26, if (check == 0) 0xFFFF else check)
        return p
    }
}
