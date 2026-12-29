package io.github.mohamadkrayem.dalt

import io.github.mohamadkrayem.dalt.Packets.put32
import io.github.mohamadkrayem.dalt.Packets.i32
import io.github.mohamadkrayem.dalt.Packets.u16
import io.github.mohamadkrayem.dalt.Packets.u8

/** The few DNS message operations the filter needs. */
object Dns {
    private const val HEADER = 12
    private const val TYPE_A = 1
    private const val TYPE_OPT = 41

    /** The lower-case name asked for, or null when this isn't an ordinary query. */
    fun queryName(m: ByteArray, length: Int): String? =
        if (length < HEADER || u8(m, 2) and 0x80 != 0) null else question(m, length)

    /** The name that was asked for, and the IPv4 addresses found for it. */
    fun answer(m: ByteArray, length: Int): Pair<String, List<Int>>? {
        if (length < HEADER || u8(m, 2) and 0x80 == 0) return null
        val name = question(m, length) ?: return null
        val addresses = ArrayList<Int>()
        var i = skipName(m, HEADER, length) + 4
        repeat(u16(m, 6)) {
            i = skipName(m, i, length)
            if (i + 10 > length) return@repeat
            val size = u16(m, i + 8)
            if (u16(m, i) == TYPE_A && size == 4 && i + 14 <= length) addresses += i32(m, i + 10)
            i += 10 + size
        }
        return name to addresses
    }

    private fun question(m: ByteArray, length: Int): String? {
        if (u16(m, 4) != 1) return null
        val name = StringBuilder()
        var i = HEADER
        while (true) {
            if (i >= length) return null
            val size = u8(m, i++)
            if (size == 0) break
            if (size > 63 || i + size > length) return null
            if (name.isNotEmpty()) name.append('.')
            repeat(size) { name.append(u8(m, i++).toChar().lowercaseChar()) }
        }
        return name.toString()
    }

    /** "This domain does not exist." */
    fun notFound(query: ByteArray, length: Int) = emptyReply(query, length, flags = 0, code = 3)

    /** "The answer is too big for UDP." */
    fun truncated(message: ByteArray, length: Int) = emptyReply(message, length, flags = 0x02, code = 0)

    /** Echoes the header and the question, with no records. */
    private fun emptyReply(m: ByteArray, length: Int, flags: Int, code: Int): ByteArray {
        val end = (skipName(m, HEADER, length) + 4).coerceAtMost(length)
        val reply = m.copyOf(end)
        reply[2] = (0x80 or (u8(m, 2) and 0x79) or flags).toByte()
        reply[3] = (0x80 or code).toByte()
        for (i in 6 until HEADER) reply[i] = 0
        return reply
    }

    /** Shortens cache times, so a site blocked later stops working soon after. */
    fun clampTtl(m: ByteArray, length: Int, maxSeconds: Int) {
        if (length < HEADER) return
        var i = HEADER
        repeat(u16(m, 4)) { i = skipName(m, i, length) + 4 }
        repeat(u16(m, 6) + u16(m, 8) + u16(m, 10)) {
            i = skipName(m, i, length)
            if (i + 10 > length) return
            // In an OPT record these bytes are flags, not a time.
            val ttl = i32(m, i + 4)
            if (u16(m, i) != TYPE_OPT && (ttl < 0 || ttl > maxSeconds)) put32(m, i + 4, maxSeconds)
            i += 10 + u16(m, i + 8)
        }
    }

    private fun skipName(m: ByteArray, start: Int, length: Int): Int {
        var i = start
        while (i < length) {
            val size = u8(m, i)
            if (size == 0) return i + 1
            if (size and 0xC0 == 0xC0) return i + 2 // compressed: a pointer ends the name
            i += 1 + size
        }
        return length
    }
}
