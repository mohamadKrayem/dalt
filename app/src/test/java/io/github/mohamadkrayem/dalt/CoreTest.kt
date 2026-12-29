package io.github.mohamadkrayem.dalt

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress

class CoreTest {
    @Test fun normalizesUrls() {
        for (s in listOf("example.com", " HTTPS://www.Example.com/a/b?c=d#e ", "http://user:pw@example.com:8080", "*.example.com", "example.com."))
            assertEquals(s, "example.com", Rules.normalizeDomain(s))
        assertEquals("m.example.co.uk", Rules.normalizeDomain("m.example.co.uk/x"))
        assertEquals("xn--mnchen-3ya.de", Rules.normalizeDomain("münchen.de"))
        for (s in listOf("", "example", "192.168.1.1", "a b.com", "-x.com", "exa..mple.com", "https://")) assertNull(s, Rules.normalizeDomain(s))
    }

    @Test fun matchesSubdomainsOnly() {
        val list = setOf("example.com")
        assertTrue(Rules.isDomainBlocked("example.com", list))
        assertTrue(Rules.isDomainBlocked("a.b.example.com", list))
        assertFalse(Rules.isDomainBlocked("notexample.com", list))
        assertFalse(Rules.isDomainBlocked("example.com.evil.net", list))
        assertFalse(Rules.isDomainBlocked("com", list))
    }

    @Test fun combinesActiveRules() {
        val rules = listOf(
            Rule(1, wifi = setOf("a", "b"), mobile = setOf("a")),
            Rule(2, wifi = setOf("b", "c"), sites = setOf("x.com")),
            Rule(3, on = false, wifi = setOf("d"), mobile = setOf("d"), sites = setOf("y.com")),
        )
        val both = Rules.combine(rules)
        assertEquals(Blocked(setOf("a", "b", "c"), setOf("a"), setOf("x.com")), both)
        // "b" is in both active rules, so it stays blocked when one is switched off.
        assertEquals(setOf("a", "b"), Rules.combine(rules.map { if (it.id == 2) it.copy(on = false) else it }).wifi)

        assertEquals(both.wifi, both.apps(NetworkType.WIFI))
        assertEquals(both.mobile, both.apps(NetworkType.MOBILE))
        assertEquals(setOf("a", "b", "c"), both.apps(null))
        assertEquals(emptySet<String>(), Rules.combine(emptyList()).apps(null))
    }

    @Test fun changesAppsOfRule() {
        val rule = Rule(1, wifi = setOf("a")).withApps(listOf("a", "b"), onWifi = false, onMobile = true)
        assertEquals(Rule(1, mobile = setOf("a", "b")), rule)
        assertEquals(setOf("a", "b", "c"), rule.withApps(listOf("c"), onWifi = true).apps)
    }

    @Test fun savesRules() {
        val rules = listOf(Rule(1, "Work \"1\" ليل", false, setOf("a"), setOf("b", "c"), setOf("x.com")), Rule(2))
        assertEquals(rules, Rule.fromJson(Rule.toJson(rules)))
        assertEquals(emptyList<Rule>(), Rule.fromJson(Rule.toJson(emptyList())))
    }

    @Test fun checksPasswords() {
        val stored = Passwords.hash("ليل 1234")
        assertTrue(Passwords.matches("ليل 1234", stored))
        for (wrong in listOf("", "1234", "ليل 1235", "ليل 1234 ")) assertFalse(wrong, Passwords.matches(wrong, stored))
        assertFalse(stored.contains("1234:"))
        assertNotEquals(stored, Passwords.hash("ليل 1234")) // Every hash has its own salt.
    }

    @Test fun slowsDownGuessing() {
        assertEquals(listOf(0L, 0L, 30_000L, 60_000L, 120_000L, 900_000L, 900_000L), listOf(0, 4, 5, 6, 7, 10, 1000).map(Passwords::waitMs))
    }

    private fun name(n: String) = ByteArrayOutputStream().apply {
        n.split('.').forEach { write(it.length); write(it.toByteArray()) }
        write(0)
    }.toByteArray()
    private fun query(n: String) = byteArrayOf(0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0) + name(n) + byteArrayOf(0, 1, 0, 1)

    @Test fun readsAndRejectsQueries() {
        val q = query("Ads.Example.com")
        assertEquals("ads.example.com", Dns.queryName(q, q.size))
        for (cut in 0 until q.size - 4) assertNull(Dns.queryName(q, cut))
        val r = Dns.notFound(q, q.size)
        assertEquals(q.size, r.size)
        assertEquals(0x1234, Packets.u16(r, 0))
        assertEquals(0x8183, Packets.u16(r, 2)) // reply, recursion, NXDOMAIN
        assertEquals(1, Packets.u16(r, 4))
        assertNull(Dns.queryName(r, r.size)) // a reply is not a query
    }

    @Test fun clampsTtlButNotOpt() {
        val m = query("a.com") +
            byteArrayOf(0xC0.toByte(), 12, 0, 1, 0, 1, 0, 0, 0x0E, 0x10, 0, 4, 1, 2, 3, 4) +
            byteArrayOf(0, 0, 41, 4, 0, 0, 0, 0x80.toByte(), 0, 0, 0)
        m[2] = 0x81.toByte(); m[7] = 1; m[11] = 1
        val a = query("a.com").size
        Dns.clampTtl(m, m.size, 30)
        assertEquals(30, Packets.i32(m, a + 6))
        assertEquals(0x8000, Packets.i32(m, a + 16 + 5))
        for (cut in 0..m.size) Dns.clampTtl(m.copyOf(cut), cut, 30) // must never crash
    }

    private fun tcpChecksumOk(p: ByteArray) = Packets.finish(Packets.sum(p, 20, p.size - 20, Packets.sum(p, 12, 8) + 6 + p.size - 20)) == 0

    @Test fun checksumsStayValid() {
        val udp = Packets.buildUdp(0x01020304, 53, 0x0A010A01, 4000, byteArrayOf(1, 2, 3), 3)
        assertEquals(0, Packets.finish(Packets.sum(udp, 0, 20)))
        assertEquals(0, Packets.finish(Packets.sum(udp, 20, 11, Packets.sum(udp, 12, 8) + 17 + 11)))

        val random = java.util.Random(1)
        repeat(20_000) {
            val p = ByteArray(40 + random.nextInt(30)).also(random::nextBytes)
            p[0] = 0x45
            Packets.put16(p, 36, 0)
            Packets.put16(p, 36, Packets.finish(Packets.sum(p, 20, p.size - 20, Packets.sum(p, 12, 8) + 6 + p.size - 20)))
            assertTrue(tcpChecksumOk(p))
            Packets.reflectTcp(p, 20, 2 * random.nextInt(2), random.nextInt(65536))
            assertTrue(tcpChecksumOk(p))
        }
    }

    @Test fun findsOwnerInKernelTable() {
        val remote = InetSocketAddress("93.184.216.34", 443)
        val lines = """
              sl  local_address                         remote_address                        st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
               0: 0000000000000000FFFF0000010A010A:9C40 0000000000000000FFFF000022D8B85D:01BB 02 00000001:00000000 01:00000064 00000000 10123        0 1 1
        """.lines()
        assertEquals(10123, ConnectionOwner.findUid(lines.asSequence(), 0x9C40, remote, false))
        assertEquals(-1, ConnectionOwner.findUid(lines.asSequence(), 0x9C41, remote, false))
        assertEquals(-1, ConnectionOwner.findUid(lines.asSequence(), 0x9C40, InetSocketAddress("1.1.1.1", 443), true))
    }
}
