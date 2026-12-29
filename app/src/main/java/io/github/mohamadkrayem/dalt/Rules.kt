package io.github.mohamadkrayem.dalt

import java.net.IDN

enum class NetworkType { WIFI, MOBILE }

/** Pure decision logic, kept free of Android classes so it can be unit tested. */
object Rules {
    private val HOST = Regex("""([a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?\.)+[a-z0-9-]{2,63}""")

    /** Turns "https://www.Example.com/page?x=1" into "example.com"; null if it isn't a site. */
    fun normalizeDomain(input: String): String? {
        val host = input.trim()
            .substringAfter("://")
            .substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfterLast('@')
            .substringBefore(':')
            .removePrefix("*.")
            .trim('.')
        val ascii = try {
            IDN.toASCII(host).lowercase()
        } catch (_: IllegalArgumentException) {
            return null
        }.removePrefix("www.")
        // An all-digit last label means this is an IP address.
        if (ascii.length > 253 || !HOST.matches(ascii) || ascii.substringAfterLast('.').all { it.isDigit() }) return null
        return ascii
    }

    /** True for a listed domain and for every subdomain of it. */
    fun isDomainBlocked(name: String, domains: Set<String>): Boolean {
        var rest = name
        while (true) {
            if (rest in domains) return true
            val dot = rest.indexOf('.')
            if (dot < 0) return false
            rest = rest.substring(dot + 1)
        }
    }

    /** While offline, both lists apply, so nothing slips out as a network appears. */
    fun blockedOn(type: NetworkType?, wifi: Set<String>, mobile: Set<String>): Set<String> = when (type) {
        NetworkType.WIFI -> wifi
        NetworkType.MOBILE -> mobile
        null -> wifi + mobile
    }
}
