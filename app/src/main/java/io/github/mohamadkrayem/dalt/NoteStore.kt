package io.github.mohamadkrayem.dalt

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.Executors

/** One notification, and what Dalt did with it. */
class Note(val app: String, val time: Long, val title: String, val text: String, val delivery: Delivery, val id: Long = 0, val due: Long = 0)

/** The history of notifications, in the app's private storage. Changes run one after the other on [writer]. */
class NoteStore private constructor(context: Context) : SQLiteOpenHelper(context, "notes.db", null, 1) {
    private val prefs = Prefs(context)
    private val writer = Executors.newSingleThreadExecutor()

    /** Goes up with every change, so that open screens can refresh. */
    val changes = MutableStateFlow(0)

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        // Deleted entries are overwritten, and the file shrinks.
        db.rawQuery("PRAGMA secure_delete = ON", null).use { it.moveToFirst() }
        db.execSQL("PRAGMA auto_vacuum = FULL")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE notes (id INTEGER PRIMARY KEY AUTOINCREMENT, app TEXT NOT NULL, time INTEGER NOT NULL,
            title TEXT NOT NULL, text TEXT NOT NULL, delivery TEXT NOT NULL, source TEXT NOT NULL)"""
        )
        // When Android will show the notifications that Dalt held back. Their contents aren't in here.
        db.execSQL("CREATE TABLE held (source TEXT PRIMARY KEY, due INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX by_time ON notes (time)")
        db.execSQL("CREATE INDEX by_source ON notes (source)")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    /** Saves a notification, unless it only repeats the last one with the same [source]. */
    fun add(note: Note, source: String) = change {
        val repeated = rawQuery("SELECT title, text FROM notes WHERE source = ? ORDER BY id DESC LIMIT 1", arrayOf(source)).use {
            it.moveToFirst() && it.getString(0) == note.title && it.getString(1) == note.text
        }
        if (repeated) return@change
        insert("notes", null, ContentValues().apply {
            put("app", note.app)
            put("time", note.time)
            put("title", note.title)
            put("text", note.text)
            put("delivery", note.delivery.name)
            put("source", source)
        })
        removeOld()
    }

    /** Remembers that the notification [source] is held back until [due]. */
    fun hold(source: String, due: Long) = change {
        delete("held", "due < ?", arrayOf((System.currentTimeMillis() - LogStore.DAY_MS).toString()))
        replace("held", null, ContentValues().apply { put("source", source); put("due", due) })
    }

    /** The held notifications and when each arrives. */
    fun held(): Map<String, Long> = readableDatabase.rawQuery("SELECT source, due FROM held", null).use { c ->
        HashMap<String, Long>().apply { while (c.moveToNext()) put(c.getString(0), c.getLong(1)) }
    }

    fun cleanUpSoon() = change { removeOld() }
    fun delete(note: Note) = change { delete("notes", "id = ?", arrayOf(note.id.toString())) }

    /** Deletes the history of [app], or all of it. */
    fun delete(app: String?) = change { delete("notes", app?.let { "app = ?" }, app?.let { arrayOf(it) }) }

    private fun SQLiteDatabase.removeOld() {
        delete("notes", "time < ?", arrayOf(oldestKept().toString()))
        delete("notes", "id <= (SELECT MAX(id) FROM notes) - ?", arrayOf(MAX_NOTES.toString()))
    }

    private fun change(block: SQLiteDatabase.() -> Unit) = writer.execute {
        runCatching {
            writableDatabase.block()
            // Nothing deleted stays behind in SQLite's second file.
            writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        }
        changes.value++
    }

    private fun oldestKept() = System.currentTimeMillis() - prefs.noteDays * LogStore.DAY_MS

    /** The newest first. Never shows what is due to be removed. */
    fun find(app: String?, search: String, limit: Int): List<Note> {
        val text = "%" + search.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        return readableDatabase.rawQuery(
            """SELECT app, time, title, text, delivery, id FROM notes WHERE time >= ? AND (? = '' OR app = ?)
            AND (title LIKE ? ESCAPE '\' OR text LIKE ? ESCAPE '\') ORDER BY time DESC, id DESC LIMIT $limit""",
            arrayOf(oldestKept().toString(), app.orEmpty(), app.orEmpty(), text, text),
        ).use { c ->
            ArrayList<Note>(c.count).apply {
                while (c.moveToNext()) add(Note(c.getString(0), c.getLong(1), c.getString(2), c.getString(3), Delivery.valueOf(c.getString(4)), c.getLong(5)))
            }
        }
    }

    fun apps(): List<String> = readableDatabase.rawQuery("SELECT DISTINCT app FROM notes WHERE time >= ?", arrayOf(oldestKept().toString())).use { c ->
        ArrayList<String>(c.count).apply { while (c.moveToNext()) add(c.getString(0)) }
    }

    companion object {
        const val MAX_NOTES = 20_000

        @Volatile private var instance: NoteStore? = null
        fun get(context: Context): NoteStore = instance ?: synchronized(this) {
            instance ?: NoteStore(context.applicationContext).also { instance = it }
        }
    }
}
