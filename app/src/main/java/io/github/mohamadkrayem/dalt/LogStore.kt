package io.github.mohamadkrayem.dalt

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AppTotals(val app: String, val sent: Long, val received: Long, val sites: Int, val blocked: Int)
/** Everything between one app and one site; without a known site, one server. */
class SiteTotals(val site: String?, val ip: String?, val uncertain: Boolean, val bytes: Long, val allowed: Int, val blocked: Int, val last: Long)
class BlockedTotals(val app: String, val site: String?, val ip: String?, val count: Int, val last: Long, val rules: List<String>)
class SavedLog(val app: String, val first: Long, val last: Long, val count: Int)

/**
 * The saved logs, in the app's private storage. All changes run one after the other on
 * [writer]; the queries may run on any thread except the main one.
 */
class LogStore private constructor(context: Context) : SQLiteOpenHelper(context, "log.db", null, 1) {
    private val file = context.getDatabasePath("log.db")
    private val prefs = Prefs(context)
    private val writer = Executors.newSingleThreadScheduledExecutor()
    private val live = CopyOnWriteArrayList<LiveEntry>()
    private var lastCleanup = 0L

    /** Goes up with every change, so that open screens can refresh. */
    val changes = MutableStateFlow(0)

    init {
        setWriteAheadLoggingEnabled(true)
        writer.scheduleWithFixedDelay({ runCatching(::save) }, FLUSH_MS, FLUSH_MS, TimeUnit.MILLISECONDS)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        // Deleted entries are overwritten, and the file shrinks.
        db.rawQuery("PRAGMA secure_delete = ON", null).use { it.moveToFirst() }
        db.execSQL("PRAGMA auto_vacuum = FULL")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE entries (id INTEGER PRIMARY KEY AUTOINCREMENT, app TEXT NOT NULL, time INTEGER NOT NULL,
            site TEXT, uncertain INTEGER NOT NULL, protocol TEXT NOT NULL, ip TEXT, port INTEGER NOT NULL, rules TEXT NOT NULL,
            sent INTEGER NOT NULL, received INTEGER NOT NULL, duration INTEGER NOT NULL, blocked INTEGER NOT NULL)"""
        )
        db.execSQL("CREATE INDEX by_app ON entries (app, time)")
        db.execSQL("CREATE INDEX by_time ON entries (time)")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    // ---- Writing ----

    fun add(entry: LogEntry) = LiveEntry(entry).also(live::add)

    private fun save() {
        val now = System.currentTimeMillis()
        if (now - lastCleanup > CLEANUP_MS) {
            lastCleanup = now
            cleanUp()
        }
        if (live.isEmpty()) return
        val db = writableDatabase
        var changed = false
        val finished = ArrayList<LiveEntry>()
        db.beginTransaction()
        try {
            for (item in live) {
                if (item.closed) finished += item // Checked first, so the last bytes are saved below.
                val totals = item.update() ?: continue
                changed = true
                val e = item.entry
                val row = ContentValues().apply {
                    put("sent", totals.sent)
                    put("received", totals.received)
                    put("duration", totals.durationMs)
                    put("site", item.site)
                    put("uncertain", item.siteUncertain)
                }
                if (e.id != 0L) db.update("entries", row, "id = ?", arrayOf(e.id.toString()))
                else e.id = db.insert("entries", null, row.apply {
                    put("app", e.app)
                    put("time", e.time)
                    put("protocol", e.protocol)
                    put("ip", e.ip)
                    put("port", e.port)
                    put("rules", e.rules.joinToString("\n"))
                    put("blocked", e.blocked)
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        live.removeAll(finished.toSet())
        if (changed) changes.value++
    }

    /** Removes what is too old or too much. */
    private fun cleanUp() {
        val db = writableDatabase
        var removed = db.delete("entries", "time < ?", arrayOf(oldestKept().toString()))
        val extra = count(db) - MAX_ENTRIES
        if (extra > 0) {
            removed += db.delete("entries", "id IN (SELECT id FROM entries ORDER BY time LIMIT ?)", arrayOf((extra + MAX_ENTRIES / 10).toString()))
            prefs.logWasFull = true
        }
        if (removed > 0) finishDelete()
    }

    private fun oldestKept() = System.currentTimeMillis() - prefs.logDays * DAY_MS

    fun cleanUpSoon() = writer.execute { runCatching(::cleanUp) }

    /** Deletes the entries of [app] (null: of all apps), or only those with one site or server, or before a time. */
    fun delete(app: String?, site: SiteTotals? = null, before: Long? = null) = writer.execute {
        runCatching {
            save() // So that nothing still waiting is written afterwards.
            val where = ArrayList<String>()
            val args = ArrayList<String>()
            app?.let { where += "app = ?"; args += it }
            site?.let {
                where += if (it.site != null) "site = ?" else "site IS NULL AND ip = ?"
                args += it.site ?: it.ip.orEmpty()
            }
            before?.let { where += "time < ?"; args += it.toString() }
            writableDatabase.delete("entries", where.joinToString(" AND ").ifEmpty { null }, args.toTypedArray())
            if (where.isEmpty()) prefs.logWasFull = false
            finishDelete()
        }
    }

    private fun finishDelete() {
        writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        changes.value++
    }

    // ---- Reading. Never shows entries that are due to be removed. ----

    private fun <T> read(sql: String, vararg args: Any, row: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { c ->
            ArrayList<T>(c.count).apply { while (c.moveToNext()) add(row(c)) }
        }

    private fun count(db: SQLiteDatabase) = db.rawQuery("SELECT COUNT(*) FROM entries", null).use { it.moveToFirst(); it.getInt(0) }

    fun apps(since: Long): List<AppTotals> = read(
        """SELECT app, SUM(sent), SUM(received), COUNT(DISTINCT COALESCE(site, ip)), SUM(blocked) FROM entries
        WHERE time >= ? GROUP BY app ORDER BY SUM(sent + received) DESC, COUNT(*) DESC""", since(since),
    ) { AppTotals(it.getString(0), it.getLong(1), it.getLong(2), it.getInt(3), it.getInt(4)) }

    fun sites(app: String, since: Long): List<SiteTotals> = read(
        """SELECT site, MAX(ip), MIN(uncertain), SUM(sent + received), SUM(1 - blocked), SUM(blocked), MAX(time) FROM entries
        WHERE app = ? AND time >= ? GROUP BY COALESCE(site, ip) ORDER BY SUM(sent + received) DESC, COUNT(*) DESC""", app, since(since),
    ) { SiteTotals(it.getString(0), it.getString(1), it.getInt(2) != 0, it.getLong(3), it.getInt(4), it.getInt(5), it.getLong(6)) }

    fun blocked(since: Long): List<BlockedTotals> = read(
        """SELECT app, site, MAX(ip), COUNT(*), MAX(time), GROUP_CONCAT(DISTINCT rules || char(10)) FROM entries
        WHERE blocked = 1 AND time >= ? GROUP BY app, COALESCE(site, ip) ORDER BY MAX(time) DESC""", since(since),
    ) { c ->
        // The groups arrive joined by commas, each ending with a line break.
        val rules = c.getString(5).split("\n,", "\n").distinct().filter { it.isNotEmpty() }
        BlockedTotals(c.getString(0), c.getString(1), c.getString(2), c.getInt(3), c.getLong(4), rules)
    }

    fun blockedCount(since: Long): Int = read("SELECT COUNT(*) FROM entries WHERE blocked = 1 AND time >= ?", since(since)) { it.getInt(0) }.first()

    /** The newest entries first. [blocked] null means both; [search] looks at the site and the address. */
    fun entries(app: String, since: Long, blocked: Boolean? = null, search: String = "", limit: Int = -1): List<LogEntry> {
        val text = "%" + search.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        return read(
            """SELECT id, time, site, uncertain, protocol, ip, port, rules, sent, received, duration, blocked FROM entries
            WHERE app = ? AND time >= ? AND blocked IN (${when (blocked) { null -> "0, 1"; true -> "1"; false -> "0" }})
            AND (COALESCE(site, '') LIKE ? ESCAPE '\' OR COALESCE(ip, '') LIKE ? ESCAPE '\') ORDER BY time DESC, id DESC LIMIT ?""",
            app, since(since), text, text, limit,
        ) { c ->
            LogEntry(
                app, c.getLong(1), c.getString(2), c.getInt(3) != 0, c.getString(4), c.getString(5), c.getInt(6),
                c.getString(7).split('\n').filter { it.isNotEmpty() }, c.getLong(8), c.getLong(9), c.getLong(10), c.getInt(11) != 0, c.getLong(0),
            )
        }
    }

    /** Data per hour of the day, for hours 0 to 23. */
    fun hours(app: String, since: Long): LongArray = LongArray(24).also { hours ->
        read(
            "SELECT CAST(strftime('%H', time / 1000, 'unixepoch', 'localtime') AS INTEGER), SUM(sent + received) FROM entries WHERE app = ? AND time >= ? GROUP BY 1",
            app, since(since),
        ) { hours[it.getInt(0)] = it.getLong(1) }
    }

    fun saved(): List<SavedLog> = read(
        "SELECT app, MIN(time), MAX(time), COUNT(*) FROM entries WHERE time >= ? GROUP BY app ORDER BY COUNT(*) DESC", since(0),
    ) { SavedLog(it.getString(0), it.getLong(1), it.getLong(2), it.getInt(3)) }

    fun sizeOnDisk() = file.length() + java.io.File(file.path + "-wal").length()

    private fun since(time: Long) = maxOf(time, oldestKept())

    companion object {
        private const val FLUSH_MS = 2_000L
        private const val CLEANUP_MS = 3600_000L
        const val MAX_ENTRIES = 200_000
        const val DAY_MS = 24 * 3600_000L

        @Volatile private var instance: LogStore? = null
        fun get(context: Context): LogStore = instance ?: synchronized(this) {
            instance ?: LogStore(context.applicationContext).also { instance = it }
        }
    }
}
