package io.github.mohamadkrayem.dalt

import org.json.JSONArray
import org.json.JSONObject

/** A named set of apps and sites that can be switched on and off as one. */
data class Rule(
    val id: Int,
    val name: String = "",
    val on: Boolean = true,
    /** Package names of the apps blocked on Wi-Fi. */
    val wifi: Set<String> = emptySet(),
    /** Package names of the apps blocked on mobile data. */
    val mobile: Set<String> = emptySet(),
    val sites: Set<String> = emptySet(),
    /** When it applies; null means always. */
    val schedule: Schedule? = null,
    val pause: Pause? = null,
) {
    val apps get() = wifi + mobile
    val isEmpty get() = apps.isEmpty() && sites.isEmpty()

    /** Blocks or allows [names]; null leaves that connection as it is. */
    fun withApps(names: Collection<String>, onWifi: Boolean? = null, onMobile: Boolean? = null): Rule {
        fun change(set: Set<String>, block: Boolean?) = when (block) {
            true -> set + names
            false -> set - names.toSet()
            null -> set
        }
        return copy(wifi = change(wifi, onWifi), mobile = change(mobile, onMobile))
    }

    companion object {
        fun toJson(rules: List<Rule>): String = JSONArray(rules.map {
            JSONObject()
                .put("id", it.id).put("name", it.name).put("on", it.on)
                .put("wifi", JSONArray(it.wifi)).put("mobile", JSONArray(it.mobile)).put("sites", JSONArray(it.sites))
                .apply {
                    it.schedule?.let { s -> put("days", JSONArray(s.days)).put("start", s.start).put("end", s.end) }
                    it.pause?.let { p -> put("pausedFrom", p.from).put("pausedUntil", p.until) }
                }
        }).toString()

        fun fromJson(text: String): List<Rule> = JSONArray(text).let { list ->
            List(list.length()) { i ->
                val o = list.getJSONObject(i)
                fun set(key: String) = o.getJSONArray(key).let { a -> List(a.length()) { a.getString(it) }.toSet() }
                Rule(
                    o.getInt("id"), o.getString("name"), o.getBoolean("on"), set("wifi"), set("mobile"), set("sites"),
                    // Neither exists before version 1.5.
                    o.optJSONArray("days")?.let { d -> Schedule(List(d.length()) { d.getInt(it) }.toSet(), o.getInt("start"), o.getInt("end")) },
                    if (o.has("pausedUntil")) Pause(o.getLong("pausedFrom"), o.getLong("pausedUntil")) else null,
                )
            }
        }
    }
}

/** Everything that the active rules block together. */
data class Blocked(val wifi: Set<String>, val mobile: Set<String>, val sites: Set<String>) {
    /** While offline, both lists apply, so nothing slips out as a network appears. */
    fun apps(type: NetworkType?): Set<String> = when (type) {
        NetworkType.WIFI -> wifi
        NetworkType.MOBILE -> mobile
        null -> wifi + mobile
    }
}
