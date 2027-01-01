package app.messageapp

import android.content.ContentValues
import android.database.Cursor
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.json.JSONObject
import java.io.File

/** The type of a message that was deleted. Only when it was sent, and by whom, is left. */
const val DELETED = "deleted"

/** One person's reaction to a message. */
data class Reaction(val message: String, val mine: Boolean, val emoji: String)

enum class Status { Preparing, Waiting, Sent, Delivered, Read, Failed }

data class Photo(
    val fullId: String, val fullSha: String, val fullSize: Long,
    val thumbId: String, val thumbSha: String,
    val width: Int, val height: Int, val original: Boolean, val mime: String,
)

data class Voice(val fileId: String, val sha: String, val ms: Long, val mime: String)

/** Any other file. */
data class Doc(val fileId: String, val sha: String, val size: Long, val name: String, val mime: String) {
    val isPdf get() = mime == "application/pdf" || name.endsWith(".pdf", true)
}

data class Message(
    val id: String, val mine: Boolean, val device: String, val seq: Long, val type: String,
    val text: String, val at: Long, val status: Status, val photo: Photo?, val saved: Boolean, val unread: Boolean,
    val reactions: List<Reaction> = emptyList(), val voice: Voice? = null, val doc: Doc? = null, val hidden: String? = null,
    /** The message this one answers, and that message if it is still here. */
    val reply: String? = null, val quote: Message? = null,
) {
    /** The files that go with it, the small one first. */
    val files get() = listOfNotNull(photo?.thumbId, photo?.fullId, voice?.fileId, doc?.fileId)
}

class Outgoing(val n: Long, val id: String, val quiet: Boolean, val blobs: List<String>, val deletes: List<String>, val saved: List<String>, val data: ByteArray)

/** Everything one chat remembers on this phone, in an encrypted database. */
class Store(dir: File) {
    private val db: SQLiteDatabase

    init {
        val key = Vault.databaseKey(File(dir, "key")).joinToString("") { "%02x".format(it) }
        db = SQLiteDatabase.openOrCreateDatabase(File(dir, "chat.db"), "x'$key'".toByteArray(), null, null, null)
        db.enableWriteAheadLogging()
        db.execSQL("PRAGMA synchronous=FULL")
        db.rawQuery("PRAGMA secure_delete=ON", null).use { it.moveToFirst() }
        if (db.version == 0) tx {
            db.execSQL("CREATE TABLE kv(k TEXT PRIMARY KEY, v TEXT NOT NULL)")
            db.execSQL(
                "CREATE TABLE message(id TEXT PRIMARY KEY, mine INTEGER NOT NULL, device TEXT NOT NULL, seq INTEGER NOT NULL, " +
                    "type TEXT NOT NULL, text TEXT NOT NULL, at INTEGER NOT NULL, status TEXT NOT NULL, photo TEXT, " +
                    "saved INTEGER NOT NULL DEFAULT 0, unread INTEGER NOT NULL DEFAULT 0, gone INTEGER NOT NULL DEFAULT 0)"
            )
            db.execSQL("CREATE INDEX message_at ON message(at)")
            db.execSQL(
                "CREATE TABLE outbox(n INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL, quiet INTEGER NOT NULL, " +
                    "blobs TEXT NOT NULL, deletes TEXT NOT NULL, saved TEXT NOT NULL, data BLOB NOT NULL)"
            )
            // The last running number seen from each device, and the numbers that never came.
            db.execSQL("CREATE TABLE seen(device TEXT PRIMARY KEY, seq INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE missing(device TEXT NOT NULL, seq INTEGER NOT NULL, PRIMARY KEY(device, seq))")
            db.version = 1
        }
        if (db.version == 1) tx {
            db.execSQL(
                "CREATE TABLE reaction(message TEXT NOT NULL, person TEXT NOT NULL, mine INTEGER NOT NULL, emoji TEXT NOT NULL, " +
                    "unread INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(message, person))"
            )
            db.version = 2
        }
        if (db.version == 2) tx {
            db.execSQL("ALTER TABLE message ADD COLUMN voice TEXT")
            db.version = 3
        }
        if (db.version == 3) tx {
            db.execSQL("ALTER TABLE message ADD COLUMN doc TEXT")
            db.version = 4
        }
        if (db.version == 4) tx {
            db.execSQL("ALTER TABLE message ADD COLUMN hidden TEXT")
            db.version = 5
        }
        if (db.version == 5) tx {
            db.execSQL("ALTER TABLE message ADD COLUMN reply TEXT")
            db.version = 6
        }
        if (db.version == 6) tx {
            // For a phone that came later: the keys to older messages and files, and what it can't open yet.
            db.execSQL("CREATE TABLE old(id TEXT PRIMARY KEY, key TEXT, hidden TEXT)")
            db.execSQL("CREATE TABLE closed(id TEXT PRIMARY KEY, device TEXT NOT NULL, event TEXT NOT NULL)")
            db.version = 7
        }
    }

    fun close() = db.close()

    fun <T> tx(work: () -> T): T {
        db.beginTransaction()
        try {
            val out = work()
            db.setTransactionSuccessful()
            return out
        } finally {
            db.endTransaction()
        }
    }

    private fun <T> query(sql: String, vararg args: Any, row: (Cursor) -> T): List<T> =
        db.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { c ->
            buildList { while (c.moveToNext()) add(row(c)) }
        }

    operator fun get(key: String): String? = query("SELECT v FROM kv WHERE k=?", key) { it.getString(0) }.firstOrNull()

    operator fun set(key: String, value: String?) {
        if (value == null) db.execSQL("DELETE FROM kv WHERE k=?", arrayOf<Any>(key))
        else db.execSQL("INSERT OR REPLACE INTO kv(k,v) VALUES(?,?)", arrayOf<Any>(key, value))
    }

    fun nextSeq(): Long {
        val n = (get("seq")?.toLong() ?: 0) + 1
        set("seq", n.toString())
        return n
    }

    fun insert(m: Message, photoJson: String?, voiceJson: String? = null, docJson: String? = null) {
        db.insertWithOnConflict("message", null, ContentValues().apply {
            put("id", m.id); put("mine", m.mine); put("device", m.device); put("seq", m.seq); put("type", m.type)
            put("text", m.text); put("at", m.at); put("status", m.status.name); put("photo", photoJson); put("voice", voiceJson); put("doc", docJson); put("hidden", m.hidden); put("reply", m.reply); put("unread", m.unread)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    private fun message(c: Cursor) = Message(
        c.getString(0), c.getInt(1) == 1, c.getString(2), c.getLong(3), c.getString(4), c.getString(5), c.getLong(6),
        Status.valueOf(c.getString(7)), c.getString(8)?.let(::photoFrom), c.getInt(9) == 1, c.getInt(10) == 1,
        voice = c.getString(11)?.let(::voiceFrom), doc = c.getString(12)?.let(::docFrom), hidden = c.getString(13), reply = c.getString(14),
    )

    private val columns = "id,mine,device,seq,type,text,at,status,photo,saved,unread,voice,doc,hidden,reply"

    /** With a line for each message that was deleted ([DELETED]), unless that was before version 0.9. */
    fun messages(limit: Int): List<Message> {
        val reactions = query("SELECT message,mine,emoji FROM reaction ORDER BY mine", row = ::reaction).groupBy { it.message }
        val all = query("SELECT $columns FROM message WHERE gone IN (0,2) ORDER BY at DESC, rowid DESC LIMIT ?", limit, row = ::message)
        val byId = all.associateBy { it.id }
        return all.map { m ->
            val about = m.reply?.let { id -> byId[id]?.takeIf { it.type != DELETED } ?: message(id) }
            if (about == null && m.id !in reactions) m else m.copy(reactions = reactions[m.id].orEmpty(), quote = about)
        }
    }

    fun photos(): List<Message> = query("SELECT $columns FROM message WHERE gone=0 AND photo IS NOT NULL ORDER BY at DESC, rowid DESC", row = ::message)

    /** Goes through every text, since the database can't tell that Å and å are the same letter. */
    fun search(most: Int, fits: (String) -> Boolean): List<Message> {
        val ids = db.rawQuery("SELECT id,text,doc FROM message WHERE gone=0 AND type IN ('text','file') ORDER BY at DESC, rowid DESC", emptyArray<String>()).use { c ->
            buildList { while (size < most && c.moveToNext()) if (fits(c.getString(2)?.let { docFrom(it).name } ?: c.getString(1))) add(c.getString(0)) }
        }
        return ids.mapNotNull(::message)
    }

    /** How many messages are newer than this one. */
    fun newerThan(id: String): Int =
        query("SELECT COUNT(*) FROM message m, message x WHERE x.id=? AND m.gone IN (0,2) AND (m.at > x.at OR (m.at = x.at AND m.rowid > x.rowid))", id) { it.getInt(0) }.first()

    fun myReaction(message: String): String? = query("SELECT emoji FROM reaction WHERE message=? AND mine=1", message) { it.getString(0) }.firstOrNull()

    private fun reaction(c: Cursor) = Reaction(c.getString(0), c.getInt(1) == 1, c.getString(2))

    /** Each person has at most one reaction to a message. An empty one takes it back. */
    fun react(message: String, person: String, mine: Boolean, emoji: String, unread: Boolean) {
        if (emoji.isEmpty()) db.execSQL("DELETE FROM reaction WHERE message=? AND person=?", arrayOf<Any>(message, person))
        else db.execSQL(
            "INSERT OR REPLACE INTO reaction(message,person,mine,emoji,unread) VALUES(?,?,?,?,?)",
            arrayOf<Any>(message, person, if (mine) 1 else 0, emoji, if (unread) 1 else 0),
        )
    }

    fun unreadReactions(): List<Reaction> = query("SELECT message,mine,emoji FROM reaction WHERE unread=1 ORDER BY rowid", row = ::reaction)

    fun reactionsSeen() = db.execSQL("UPDATE reaction SET unread=0 WHERE unread=1")

    fun message(id: String): Message? = query("SELECT $columns FROM message WHERE id=? AND gone=0", id, row = ::message).firstOrNull()

    fun known(id: String) = query("SELECT 1 FROM message WHERE id=?", id) { 1 }.isNotEmpty()

    fun unread(): List<Message> = query("SELECT $columns FROM message WHERE unread=1 AND gone=0 ORDER BY at", row = ::message)

    fun markRead(ids: List<String>) = ids.forEach { db.execSQL("UPDATE message SET unread=0 WHERE id=?", arrayOf<Any>(it)) }

    fun markSaved(id: String) = db.execSQL("UPDATE message SET saved=1 WHERE id=?", arrayOf<Any>(id))

    /** Moves my own message forward, never back from Read to Delivered. */
    fun advance(id: String, to: Status) {
        val now = query("SELECT status FROM message WHERE id=? AND mine=1", id) { Status.valueOf(it.getString(0)) }.firstOrNull() ?: return
        if (to > now) db.execSQL("UPDATE message SET status=? WHERE id=?", arrayOf<Any>(to.name, id))
    }

    fun hide(id: String, text: String, hidden: String) =
        db.execSQL("UPDATE message SET text=?, hidden=? WHERE id=?", arrayOf<Any>(text, hidden, id))

    fun erase(id: String) {
        db.execSQL("UPDATE message SET gone=2, type='$DELETED', text='', reply=NULL, photo=NULL, voice=NULL, doc=NULL, hidden=NULL, unread=0 WHERE id=?", arrayOf<Any>(id))
        db.execSQL("DELETE FROM reaction WHERE message=?", arrayOf<Any>(id))
    }

    fun keepKey(id: String, key: String) = db.execSQL("INSERT INTO old(id,key) VALUES(?,?) ON CONFLICT(id) DO UPDATE SET key=excluded.key", arrayOf<Any>(id, key))
    fun keepHidden(id: String, hidden: String) = db.execSQL("INSERT INTO old(id,hidden) VALUES(?,?) ON CONFLICT(id) DO UPDATE SET hidden=excluded.hidden", arrayOf<Any>(id, hidden))
    /** The keys this phone got when it was new itself, so that they can be passed on again. */
    fun oldKeys(): List<Pair<String, String>> = query("SELECT id,key FROM old WHERE key IS NOT NULL") { it.getString(0) to it.getString(1) }
    fun keyOf(id: String): String? = query("SELECT key FROM old WHERE id=?", id) { it.getString(0) }.firstOrNull()
    fun oldHidden(id: String): String? = query("SELECT hidden FROM old WHERE id=?", id) { it.getString(0) }.firstOrNull()

    /** An event that this phone can't open until another phone has passed on the key. */
    fun putAside(id: String, device: String, event: String) = db.execSQL("INSERT OR REPLACE INTO closed(id,device,event) VALUES(?,?,?)", arrayOf<Any>(id, device, event))
    fun aside(): List<Triple<String, String, String>> = query("SELECT id,device,event FROM closed ORDER BY rowid LIMIT 1000") { Triple(it.getString(0), it.getString(1), it.getString(2)) }
    fun takeOut(id: String) = db.execSQL("DELETE FROM closed WHERE id=?", arrayOf<Any>(id))

    /** Every message with hidden text, and what is hidden in it, still locked. */
    fun allHidden(): List<Pair<String, String>> = query("SELECT id,hidden FROM message WHERE hidden IS NOT NULL AND gone=0") { it.getString(0) to it.getString(1) }

    fun queue(id: String, quiet: Boolean, blobs: List<String>, deletes: List<String>, saved: List<String>, data: ByteArray) {
        db.insertOrThrow("outbox", null, ContentValues().apply {
            put("id", id); put("quiet", quiet); put("blobs", blobs.joinToString(",")); put("deletes", deletes.joinToString(","))
            put("saved", saved.joinToString(",")); put("data", data)
        })
    }

    fun nextOutgoing(): Outgoing? = query("SELECT n,id,quiet,blobs,deletes,saved,data FROM outbox ORDER BY n LIMIT 1") {
        fun list(i: Int) = it.getString(i).split(",").filter(String::isNotEmpty)
        Outgoing(it.getLong(0), it.getString(1), it.getInt(2) == 1, list(3), list(4), list(5), it.getBlob(6))
    }.firstOrNull()

    fun waiting(): Int = query("SELECT COUNT(*) FROM outbox WHERE quiet=0") { it.getInt(0) }.first()

    fun hasOutgoing(): Boolean = query("SELECT 1 FROM outbox LIMIT 1") { 1 }.isNotEmpty()

    fun sent(n: Long) = db.execSQL("DELETE FROM outbox WHERE n=?", arrayOf<Any>(n))

    /** Notes a running number from another device, and which ones were skipped. */
    fun arrived(device: String, seq: Long) {
        val last = query("SELECT seq FROM seen WHERE device=?", device) { it.getLong(0) }.firstOrNull() ?: 0
        db.execSQL("DELETE FROM missing WHERE device=? AND seq=?", arrayOf<Any>(device, seq))
        for (s in maxOf(last + 1, seq - 1000) until seq) db.execSQL("INSERT OR IGNORE INTO missing(device,seq) VALUES(?,?)", arrayOf<Any>(device, s))
        if (seq > last) db.execSQL("INSERT OR REPLACE INTO seen(device,seq) VALUES(?,?)", arrayOf<Any>(device, seq))
    }

    fun explained(device: String, seq: Long) = db.execSQL("DELETE FROM missing WHERE device=? AND seq=?", arrayOf<Any>(device, seq))

    fun missing(): Int = query("SELECT COUNT(*) FROM missing") { it.getInt(0) }.first()
}

fun voiceFrom(json: String): Voice {
    val v = JSONObject(json)
    val f = v.getJSONObject("file")
    return Voice(f.getString("id"), f.getString("sha256"), v.getLong("ms"), v.optString("mime"))
}

fun docFrom(json: String): Doc {
    val d = JSONObject(json)
    val f = d.getJSONObject("file")
    return Doc(f.getString("id"), f.getString("sha256"), f.getLong("size"), d.getString("name"), d.optString("mime"))
}

fun photoFrom(json: String): Photo {
    val p = JSONObject(json)
    val full = p.getJSONObject("full")
    val thumb = p.getJSONObject("thumb")
    return Photo(
        full.getString("id"), full.getString("sha256"), full.getLong("size"), thumb.getString("id"), thumb.getString("sha256"),
        p.getInt("w"), p.getInt("h"), p.optBoolean("original"), p.getString("mime"),
    )
}
