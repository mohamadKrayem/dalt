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

    /** A moment in the week of Monday, 4 January 2027. */
    private fun day(day: Int, hour: Int, minute: Int = 0) = java.util.Calendar.getInstance().apply { clear(); set(2027, 0, 3 + day, hour, minute) }.timeInMillis

    @Test fun followsSchedules() {
        val work = Rule(1, schedule = Schedule.DEFAULT) // Monday to Friday, 9 to 17
        assertFalse(work.appliesAt(day(1, 8, 59)))
        assertTrue(work.appliesAt(day(1, 9)))
        assertFalse(work.appliesAt(day(1, 17)))
        assertFalse(work.appliesAt(day(6, 12)))
        assertEquals(day(1, 17), work.nextChange(day(1, 9)))
        assertEquals(day(8, 9), work.nextChange(day(5, 17)))
        assertNull(work.copy(on = false).nextChange(day(1, 9)))
        assertFalse(work.copy(on = false).appliesAt(day(1, 9)))
        assertNull(Rule(1).nextChange(day(1, 9)))

        // Friday night lasts until Saturday morning.
        val night = Rule(2, schedule = Schedule(setOf(java.util.Calendar.FRIDAY), 23 * 60, 7 * 60))
        assertFalse(night.appliesAt(day(5, 6)))
        assertTrue(night.appliesAt(day(5, 23)))
        assertTrue(night.appliesAt(day(6, 6, 59)))
        assertFalse(night.appliesAt(day(6, 7)))
        assertFalse(night.appliesAt(day(6, 23)))
        assertEquals(day(6, 7), night.nextChange(day(5, 23)))
        assertEquals(day(12, 23), night.nextChange(day(6, 7)))

        // The same time twice means a whole day, and every day together means always.
        val always = Rule(3, schedule = Schedule(Schedule.EVERY_DAY, 600, 600))
        assertTrue((0..23).all { always.appliesAt(day(3, it)) })
        assertNull(always.nextChange(day(3, 10)))
        assertEquals(work, listOf(night, work).nextToStart(day(1, 8)))
    }

    @Test fun followsSchedulesAcrossSummerTime() {
        val zone = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Berlin"))
            // On Sunday, 28 March 2027, the clock jumps from 2:00 to 3:00.
            val night = Rule(1, schedule = Schedule(Schedule.EVERY_DAY, 23 * 60, 7 * 60))
            assertEquals(day(83, 23) + 7 * 3_600_000L, night.nextChange(day(83, 23)))
            assertTrue(night.appliesAt(day(84, 6, 59)))
            assertFalse(night.appliesAt(day(84, 7)))
        } finally {
            java.util.TimeZone.setDefault(zone)
        }
    }

    @Test fun pausesRules() {
        val now = day(1, 16, 30)
        val rule = Rule(1, pause = Pause(now, now + 900_000))
        assertFalse(rule.appliesAt(now))
        assertEquals(now + 900_000, rule.nextChange(now))
        assertTrue(rule.appliesAt(now + 900_000))
        assertTrue(rule.appliesAt(now - 1)) // Setting the clock back doesn't make it longer.
        // A pause until 17:30 of a rule that ends at 17:00 lasts until the next morning.
        val work = Rule(2, schedule = Schedule.DEFAULT, pause = Pause(now, now + 3_600_000))
        assertEquals(day(2, 9), work.nextChange(now))
        assertEquals(listOf(rule, work), Rule.fromJson(Rule.toJson(listOf(rule, work))))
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

    @Test fun readsAddressesFromAnswers() {
        val q = query("a.com")
        val alias = byteArrayOf(0xC0.toByte(), 12, 0, 5, 0, 1, 0, 0, 0, 9, 0, 2, 0xC0.toByte(), 12)
        val address = byteArrayOf(0xC0.toByte(), 12, 0, 1, 0, 1, 0, 0, 0, 9, 0, 4, 1, 2, 3, 4)
        val m = q + alias + address
        m[2] = 0x81.toByte(); m[7] = 2
        assertEquals("a.com" to listOf(0x01020304), Dns.answer(m, m.size))
        assertNull(Dns.answer(q, q.size)) // a query is not an answer
        for (cut in 0..m.size) Dns.answer(m.copyOf(cut), cut) // must never crash
    }

    @Test fun remembersNamesOfServers() {
        val names = SiteNames(limit = 4)
        names.learn(1, "a.com", listOf(10))
        assertEquals("a.com", names.find(1, 10)!!.name)
        assertEquals("a.com", names.find(2, 10)!!.name) // Better than nothing for another app.
        names.learn(2, "b.com", listOf(10))
        assertEquals("a.com" to false, names.find(1, 10)!!.let { it.name to it.uncertain })
        assertEquals("b.com" to true, names.find(3, 10)!!.let { it.name to it.uncertain })
        names.learn(1, "c.com", listOf(11, 12, 13))
        assertNull(names.find(2, 10)) // The oldest make room.
        assertNull(names.find(1, 99))
    }

    @Test fun readsSiteFromConnection() {
        // Made by Java, not by the same rules as the code under test.
        val engine = javax.net.ssl.SSLContext.getDefault().createSSLEngine("www.example.com", 443)
        engine.useClientMode = true
        val out = java.nio.ByteBuffer.allocate(40_000)
        engine.wrap(java.nio.ByteBuffer.allocate(0), out)
        val hello = out.array().copyOf(out.position())
        assertEquals("www.example.com", Hello.site(hello))
        for (cut in 0 until hello.size) { // must never crash, nor return half a name
            val name = Hello.site(hello.copyOf(cut))
            assertTrue(name == null || name == "www.example.com")
            assertTrue(Hello.goesOn(hello.copyOf(cut)))
        }
        val web = "GET / HTTP/1.1".toByteArray()
        assertNull(Hello.site(web))
        assertFalse(Hello.goesOn(web))

        val live = LiveEntry(LogEntry("app", 0, "guess.com", true, "TCP", "1.2.3.4", 443, emptyList()))
        live.sent(hello, 0, 100)
        assertEquals("guess.com" to true, live.site to live.siteUncertain)
        live.sent(hello, 100, hello.size - 100)
        assertEquals("www.example.com" to false, live.site to live.siteUncertain)
        assertEquals(hello.size.toLong(), live.update()!!.sent)
    }

    @Test fun countsAttemptsOnce() {
        val sliding = Attempts(10, sliding = true)
        assertEquals(listOf(true, false, false, true), listOf(0L, 9, 18, 29).map { sliding.isNew("x", it) })
        val fixed = Attempts(10, sliding = false)
        assertEquals(listOf(true, false, true), listOf(0L, 9, 18).map { fixed.isNew("x", it) })
        assertTrue(fixed.isNew("y", 18))
    }

    @Test fun namesTheRulesThatBlock() {
        val rules = listOf(
            Rule(1, "Work", wifi = setOf("a"), sites = setOf("x.com")), Rule(2, "Night", mobile = setOf("a")),
            Rule(3, "Off", on = false, wifi = setOf("a"), sites = setOf("x.com")),
        )
        assertEquals(listOf(1), Rules.blockingApp(rules, "a", NetworkType.WIFI).map { it.id })
        assertEquals(listOf(1, 2), Rules.blockingApp(rules, "a", null).map { it.id })
        assertEquals(listOf(1), Rules.blockingSite(rules, "www.x.com").map { it.id })
    }

    @Test fun findsBusiestHours() {
        assertNull(busiestHours(LongArray(24)))
        assertNull(busiestHours(LongArray(24) { 1 }))
        assertEquals(20, busiestHours(LongArray(24).also { it[20] = 5; it[21] = 4; it[3] = 1 }))
        assertEquals(16, busiestHours(LongArray(24).also { it[16] = 5 }))
        assertEquals(23, busiestHours(LongArray(24).also { it[23] = 5; it[0] = 5 }))
    }

    @Test fun exportsSafely() {
        fun line(site: String?, rules: List<String> = emptyList()) =
            Csv.line(LogEntry("app", 0, site, false, "TCP", "1.2.3.4", 443, rules, 5, 6, 7, rules.isNotEmpty()), "T")
        assertEquals("T,app,a.com,no,TCP,1.2.3.4,443,allowed,,5,6,7\r\n", line("a.com"))
        assertEquals("T,app,,no,TCP,1.2.3.4,443,blocked,\"A, \"\"B\"\"; C\",5,6,7\r\n", line(null, listOf("A, \"B\"", "C")))
        assertTrue(line("=1+1").contains(",'=1+1,"))
        assertEquals(Csv.HEADER.count { it == ',' }, line("a.com").count { it == ',' })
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

    @Test fun findsPermissionsWorthALook() {
        fun app(label: String, vararg access: Access, preinstalled: Boolean = false, isGame: Boolean = false, isDefault: Boolean = false) =
            AppAccess("a.b", label, preinstalled, isGame, access.toSet(), isDefault)
        fun found(app: AppAccess, accepted: Set<String> = emptySet()) = Checkup.findings(app, accepted)

        assertEquals(emptyList<Access>(), found(app("Chat", Access.CAMERA, Access.MICROPHONE, Access.CONTACTS, Access.LOCATION)))
        assertEquals(listOf(Access.LOCATION_ALWAYS, Access.SMS), found(app("Chat", Access.SMS, Access.LOCATION_ALWAYS)))
        assertEquals(emptyList<Access>(), found(app("Chat", Access.SMS, preinstalled = true)))
        // The app that the user chose for messages needs them, but not everything else.
        assertEquals(listOf(Access.SCREEN), found(app("Messages", Access.SMS, Access.CALLS, Access.SCREEN, isDefault = true)))
        assertEquals(listOf(Access.CONTACTS), found(app("Run", Access.CONTACTS, Access.PHOTOS, isGame = true)))
        // A flashlight does need the camera's lamp.
        assertEquals(listOf(Access.CONTACTS), found(app("Super Flashlight", Access.CAMERA, Access.CONTACTS)))
        assertEquals(emptyList<Access>(), found(app("Torchwood News", Access.CONTACTS)))
        assertEquals(listOf(Access.SMS), found(app("Chat", Access.SMS, Access.SCREEN), setOf(Checkup.key("a.b", Access.SCREEN))))
    }

    @Test fun addsUpUse() {
        val m = Limits.MINUTE
        fun open(time: Int, app: String, name: String = "Main") = UseEvent(time * m, app, name, true)
        fun close(time: Int, app: String, name: String = "Main") = UseEvent(time * m, app, name, false)
        fun use(vararg events: UseEvent, from: Int = 0, to: Int = 100, several: Boolean = true) = Use.of(events.toList(), from * m, to * m, several)

        assertEquals(mapOf("a" to 10 * m), use(open(5, "a"), close(15, "a")).times)
        // Moving between two screens of one app counts once.
        assertEquals(mapOf("a" to 20 * m), use(open(0, "a"), open(10, "a", "Other"), close(10, "a"), close(11, "a"), close(20, "a", "Other")).times)
        // Still open now.
        val now = use(open(90, "a"))
        assertEquals(10 * m, now.times["a"])
        assertEquals(setOf("a"), now.inFront)
        // Only the part after midnight counts.
        assertEquals(mapOf("a" to 5 * m), use(open(10, "a"), close(35, "a"), from = 30).times)
        assertEquals(mapOf("a" to 5 * m), use(open(0, "b"), close(1, "b"), close(35, "a"), from = 30).times)
        // The screen went off, or the phone was shut down.
        assertEquals(mapOf("a" to 5 * m), use(open(0, "a"), UseEvent(5 * m, null, null, false), close(6, "a")).times)
        // Side by side, both count. Older versions of Android have only one app in front.
        assertEquals(mapOf("a" to 100 * m, "b" to 60 * m), use(open(0, "a"), open(40, "b")).times)
        assertEquals(mapOf("a" to 40 * m, "b" to 60 * m), use(open(0, "a"), open(40, "b"), several = false).times)
    }

    @Test fun looksAtLimitsInTime() {
        val m = Limits.MINUTE
        assertEquals(25 * m, Limits.nextLook(30 * m, inFront = true))
        assertEquals(5 * m, Limits.nextLook(5 * m, inFront = true))
        assertEquals(1_000L, Limits.nextLook(3, inFront = true))
        assertEquals(30_000L, Limits.nextLook(3, inFront = false))
        assertNull(Limits.nextLook(0, inFront = true))
        assertEquals(day(2, 0), Limits.midnight(day(1, 15), 1))
        assertEquals(day(1, 0), Limits.midnight(day(1, 0)))
        assertNotEquals(Limits.day(day(1, 23, 59)), Limits.day(day(2, 0)))
    }

    @Test fun rulesInFocusAndLimits() {
        val now = day(1, 12)
        val work = Rule(3, "Work", on = false, wifi = setOf("a"), mobile = setOf("b"), sites = setOf("x.org"), schedule = Schedule(setOf(1), 0, 1), pause = Pause(now - 1, now + 9))
        val other = Rule(4, "Other", wifi = setOf("c"))
        fun blocked(t: Temporary, time: Long = now) = Rules.combine(t.rules(time, listOf(work, other), "F", "L"))

        // Applies as it is, whatever its switch, schedule and pause say.
        val focus = Temporary(focus = Pause(now, now + 100), focusApps = setOf("z"), focusRules = setOf(3, 99))
        assertEquals(Blocked(setOf("a", "z"), setOf("b", "z"), setOf("x.org")), blocked(focus))
        assertEquals(Blocked(emptySet(), emptySet(), emptySet()), blocked(focus, now + 100))

        val limit = Temporary(usedUp = setOf("rule:3", "q"), usedUpOn = Limits.day(now))
        assertEquals(Blocked(setOf("a", "b", "q"), setOf("a", "b", "q"), setOf("x.org")), blocked(limit))
        assertEquals(emptyList<Rule>(), limit.rules(Limits.midnight(now, 1), listOf(work), "F", "L"))
        assertEquals(setOf("a", "b"), Limits.apps("rule:3", listOf(work)))
        assertEquals(emptySet<String>(), Limits.apps("rule:7", listOf(work)))
        assertEquals(setOf("a.b"), Limits.apps("a.b", listOf(work)))
    }

    @Test fun pairingAgreesOnAKey() {
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        // RFC 8032, test 1: the public key for a known secret scalar.
        val seed = "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val h = java.security.MessageDigest.getInstance("SHA-512").digest(seed).copyOf(32)
        h[0] = (h[0].toInt() and 248).toByte(); h[31] = (h[31].toInt() and 127 or 64).toByte()
        assertEquals("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a", hex((Spake2.BASE * java.math.BigInteger(1, h.reversedArray())).encode()))

        val phone = Spake2(client = false, "123456".toByteArray())
        val dalt = Spake2(client = true, "123456".toByteArray())
        assertArrayEquals(phone.key(dalt.message), dalt.key(phone.message))
        val wrong = Spake2(client = true, "123457".toByteArray())
        assertFalse(phone.key(wrong.message).contentEquals(wrong.key(phone.message)))
        assertNull(dalt.key(ByteArray(31)))
    }
}
