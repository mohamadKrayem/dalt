package io.github.mohamadkrayem.dalt

import java.util.concurrent.atomic.AtomicLong

/** One connection of a logged app, or one blocked attempt. */
class LogEntry(
    val app: String,
    val time: Long,
    /** The site, if a lookup or the connection itself revealed it. */
    val site: String?,
    /** Several sites share this server, so [site] may be another one of them. */
    val siteUncertain: Boolean,
    val protocol: String,
    /** Null for a blocked lookup, which never got as far as a server. */
    val ip: String?,
    val port: Int,
    /** Names of the rules that blocked it; empty if it was allowed. */
    val rules: List<String>,
    val sent: Long = 0,
    val received: Long = 0,
    val durationMs: Long = 0,
    val blocked: Boolean = false,
    var id: Long = 0,
)

/** A connection that is still open. Counted by the relay's threads. */
class LiveEntry(val entry: LogEntry) {
    private val sent = AtomicLong()
    private val received = AtomicLong()
    @Volatile private var lastUsed = entry.time
    @Volatile private var changed = true
    @Volatile var closed = false
        private set

    /** Starts as a guess from the app's lookups, until the connection itself names its site. */
    @Volatile var site = entry.site
        private set
    @Volatile var siteUncertain = entry.siteUncertain
        private set
    private var hello: ByteArray? = ByteArray(0)

    /** The app sends [length] bytes of [data]; the first ones may name the site. */
    fun sent(data: ByteArray, from: Int, length: Int) {
        hello?.let { start ->
            val soFar = start + data.copyOfRange(from, from + length)
            val name = Hello.site(soFar)
            if (name != null) {
                site = name
                siteUncertain = false
            }
            hello = if (name == null && Hello.goesOn(soFar)) soFar else null
        }
        sent(length)
    }

    fun sent(bytes: Int) = count(sent, bytes)
    fun received(bytes: Int) = count(received, bytes)
    private fun count(counter: AtomicLong, bytes: Int) {
        if (bytes <= 0) return
        counter.addAndGet(bytes.toLong())
        lastUsed = System.currentTimeMillis()
        changed = true
    }

    fun close() {
        closed = true
    }

    /** What to save now, or null if nothing changed since the last call. */
    fun update(): Totals? {
        if (!changed) return null
        changed = false
        return Totals(sent.get(), received.get(), (lastUsed - entry.time).coerceAtLeast(0))
    }

    class Totals(val sent: Long, val received: Long, val durationMs: Long)
}

/**
 * Reads the site's name from the start of an encrypted (TLS) connection. Apps send it
 * unencrypted, so that a server with several sites knows which one is wanted.
 */
object Hello {
    private const val MAX = 16_384
    /** With "Encrypted Client Hello", Cloudflare's name stands in for the real one. */
    private const val STAND_IN = "cloudflare-ech.com"

    /** Whether this could be such a start that isn't complete yet. */
    fun goesOn(m: ByteArray) = m.size < MAX && (m.isEmpty() || m[0].toInt() == 22) && (m.size < 5 || m.size < 5 + Packets.u16(m, 3))

    fun site(m: ByteArray): String? = try {
        if (m[0].toInt() == 22 && m[5].toInt() == 1) find(m) else null
    } catch (_: IndexOutOfBoundsException) {
        null // Not all of it is here yet.
    }

    private fun find(m: ByteArray): String? {
        var i = 5 + 4 + 2 + 32 // Headers, version, random number.
        i += 1 + Packets.u8(m, i) // Session
        i += 2 + Packets.u16(m, i) // Ciphers
        i += 1 + Packets.u8(m, i) // Compression
        val end = i + 2 + Packets.u16(m, i)
        i += 2
        while (i < end) {
            val size = Packets.u16(m, i + 2)
            if (Packets.u16(m, i) == 0) { // The extension "server name": list size, type, name size, name.
                val length = Packets.u16(m, i + 7)
                if (length > 253 || length + 5 > size) return null
                val name = String(m.copyOfRange(i + 9, i + 9 + length).also { m[i + 8 + length] }, Charsets.US_ASCII).lowercase()
                return name.takeIf { it != STAND_IN && it.isNotEmpty() && it.all { c -> c in 'a'..'z' || c in '0'..'9' || c in ".-_" } }
            }
            i += 4 + size
        }
        return null
    }
}

/** Remembers which site an address belongs to, from the lookups that pass through Dalt. */
class SiteNames(private val limit: Int = 4000) {
    class Site(val name: String, val uncertain: Boolean)

    /** The app's own lookups count first; [ANYONE] helps if Android didn't say who asked. */
    private val sites = object : LinkedHashMap<Pair<Int, Int>, Site>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Pair<Int, Int>, Site>) = size > limit
    }

    @Synchronized fun learn(uid: Int, name: String, addresses: List<Int>) {
        for (ip in addresses) for (key in setOf(uid to ip, ANYONE to ip)) {
            val known = sites[key]
            sites[key] = Site(name, known != null && (known.uncertain || known.name != name))
        }
    }

    @Synchronized fun find(uid: Int, ip: Int): Site? = sites[uid to ip] ?: sites[ANYONE to ip]

    private companion object {
        const val ANYONE = -1
    }
}

/** Counts an attempt once, although Android and the app send several packets for it. */
class Attempts(
    private val windowMs: Long,
    /** Whether every repetition makes the window start again. */
    private val sliding: Boolean,
    private val limit: Int = 2000,
) {
    private val seen = object : LinkedHashMap<Any, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Any, Long>) = size > limit
    }

    /** True if [key] wasn't seen during the last moments. */
    @Synchronized fun isNew(key: Any, now: Long): Boolean {
        val last = seen[key]
        val new = last == null || now - last > windowMs
        if (new || sliding) seen[key] = now
        return new
    }
}

/** The first of the two hours in a row that hold most of the data, if they hold at least half of it. */
fun busiestHours(hours: LongArray): Int? {
    val total = hours.sum()
    // With equal sums, the one that starts with the busier hour.
    val best = hours.indices.maxWith(compareBy({ hours[it] + hours[(it + 1) % 24] }, { hours[it] }))
    return best.takeIf { total > 0 && (hours[best] + hours[(best + 1) % 24]) * 2 >= total }
}

/** The technical view as a table for other programs. */
object Csv {
    const val HEADER = "time,app,site,site_uncertain,protocol,ip,port,result,blocked_by,sent_bytes,received_bytes,duration_ms\r\n"

    fun line(e: LogEntry, time: String): String = listOf(
        time, e.app, e.site.orEmpty(), if (e.siteUncertain) "yes" else "no", e.protocol, e.ip.orEmpty(), e.port,
        if (e.blocked) "blocked" else "allowed", e.rules.joinToString("; "), e.sent, e.received, e.durationMs,
    ).joinToString(",", postfix = "\r\n") { cell(it.toString()) }

    /** A spreadsheet would run a text that starts like a formula, and apps choose these names. */
    private fun cell(text: String): String {
        val safe = if (text.isNotEmpty() && text[0] in "=+-@\t\r") "'$text" else text
        return if (safe.any { it in ",\"\r\n" }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }
}
