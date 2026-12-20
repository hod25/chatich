package com.hod.chatarchive

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The chats kept on the phone, to read and search them without the server.
 * Media is not copied: pictures come from WhatsApp's own folder, where they still are.
 * Locked chats are never kept. Lives outside what Android backs up.
 */
class Offline(private val context: Context) : SQLiteOpenHelper(context, file(context).path, null, 1) {
    init { setWriteAheadLoggingEnabled(true) }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE chat(key TEXT PRIMARY KEY, newest INTEGER NOT NULL, reached INTEGER NOT NULL, complete INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE msg(chat TEXT NOT NULL, id TEXT NOT NULL, ts INTEGER NOT NULL, sort INTEGER NOT NULL, " +
                "type TEXT NOT NULL, path TEXT, body TEXT, json TEXT NOT NULL)"
        )
        db.execSQL("CREATE UNIQUE INDEX msg_id ON msg(chat, id)")
        db.execSQL("CREATE INDEX msg_ts ON msg(chat, ts, sort)")
        db.execSQL("CREATE TABLE file(archive TEXT PRIMARY KEY, original TEXT NOT NULL) WITHOUT ROWID")
        db.execSQL("CREATE TABLE present(path TEXT PRIMARY KEY, uri TEXT NOT NULL) WITHOUT ROWID")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    /** How far the copy of a chat goes. */
    class Kept(val newest: Long, val reached: Long, val complete: Boolean)

    fun kept(key: String): Kept? = readableDatabase.rawQuery("SELECT newest, reached, complete FROM chat WHERE key = ?", arrayOf(key)).use {
        if (it.moveToFirst()) Kept(it.getLong(0), it.getLong(1), it.getInt(2) != 0) else null
    }

    /** The whole chat is here, as it was in the last backup. */
    fun ready(chat: Chat): Boolean = !chat.locked && kept(chat.key)?.let { it.complete && it.newest == chat.ts } == true

    /** Some of the chat is here, maybe from an earlier backup. */
    fun has(chat: Chat): Boolean = !chat.locked && kept(chat.key) != null

    fun keys(): Set<String> = readableDatabase.rawQuery("SELECT key FROM chat", null).use { c ->
        HashSet<String>().apply { while (c.moveToNext()) add(c.getString(0)) }
    }

    fun counts(): Pair<Int, Int> = readableDatabase.rawQuery("SELECT COUNT(*), SUM(complete) FROM chat", null).use {
        it.moveToFirst()
        it.getInt(0) to it.getInt(1)
    }

    /** Adds a page from the server, replacing what it holds of the same messages. */
    fun save(chat: Chat, page: List<JSONObject>, files: JSONObject, kept: Kept) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val row = ContentValues()
            for (m in page) {
                row.clear()
                row.put("chat", chat.key)
                val id = m.optString("msg_id")
                row.put("id", id)
                row.put("ts", m.optLong("timestamp_ms"))
                row.put("sort", id.toLongOrNull() ?: 0)
                row.put("type", m.optString("media_type").ifEmpty { "text" })
                row.put("path", m.optString("archive_path").ifEmpty { null })
                row.put("body", searchable(m))
                row.put("json", compact(m).toString())
                db.insertWithOnConflict("msg", null, row, SQLiteDatabase.CONFLICT_REPLACE)
            }
            for (archive in files.keys()) {
                row.clear()
                row.put("archive", archive)
                row.put("original", files.getString(archive))
                db.insertWithOnConflict("file", null, row, SQLiteDatabase.CONFLICT_REPLACE)
            }
            mark(db, chat.key, kept)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun mark(key: String, kept: Kept) = mark(writableDatabase, key, kept)

    private fun mark(db: SQLiteDatabase, key: String, kept: Kept) {
        db.insertWithOnConflict("chat", null, ContentValues().apply {
            put("key", key)
            put("newest", kept.newest)
            put("reached", kept.reached)
            put("complete", if (kept.complete) 1 else 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Removes chats that are gone from the server, or were locked since. */
    fun drop(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (key in keys) {
                db.delete("msg", "chat = ?", arrayOf(key))
                db.delete("chat", "key = ?", arrayOf(key))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // -- reading, always newest first --------------------------------------------

    private fun query(chat: Chat, where: String, args: Array<String>, order: String, limit: Int): List<Msg> =
        readableDatabase.rawQuery(
            "SELECT json FROM msg WHERE chat = ? AND $where ORDER BY ts $order, sort $order LIMIT $limit", arrayOf(chat.key, *args),
        ).use { c ->
            ArrayList<Msg>(c.count).apply {
                while (c.moveToNext()) add(Msg(JSONObject(c.getString(0)).put("chat_id", chat.id).put("chat_type", chat.type)))
            }
        }.newestFirst()

    fun latest(chat: Chat, limit: Int) = query(chat, "1", emptyArray(), "DESC", limit)
    fun older(chat: Chat, than: Long, limit: Int) = query(chat, "ts <= ?", arrayOf("$than"), "DESC", limit)
    fun newer(chat: Chat, than: Long, limit: Int) = query(chat, "ts >= ?", arrayOf("$than"), "ASC", limit)
    fun around(chat: Chat, ts: Long, limit: Int) = (older(chat, ts, limit / 2) + newer(chat, ts + 1, limit / 2)).newestFirst()

    /** Pictures and videos, documents, or messages with a link, before [before]. */
    fun media(chat: Chat, types: List<String>, before: Msg?, limit: Int): List<Msg> {
        val marks = types.joinToString(",") { "?" }
        val args = ArrayList(types)
        var where = "type IN ($marks) AND path IS NOT NULL"
        if (before != null) {
            where += " AND (ts < ? OR ts = ? AND sort < ?)"
            args += listOf("${before.ts}", "${before.ts}", "${before.id.toLongOrNull() ?: 0}")
        }
        return query(chat, where, args.toTypedArray(), "DESC", limit)
    }

    fun links(chat: Chat, before: Msg?, limit: Int): List<Msg> {
        val args = ArrayList<String>()
        var where = "json LIKE '%\"link_url\":%'"
        if (before != null) {
            where += " AND (ts < ? OR ts = ? AND sort < ?)"
            args += listOf("${before.ts}", "${before.ts}", "${before.id.toLongOrNull() ?: 0}")
        }
        return query(chat, where, args.toTypedArray(), "DESC", limit)
    }

    /** Every word of [text] must appear, as a part of a word too: Hebrew joins words to their prefix. */
    fun search(text: String, chats: Map<String, Chat>, only: Chat?, limit: Int): List<Msg> {
        val words = text.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val where = words.joinToString(" AND ") { "body LIKE ? ESCAPE '\\'" }
        val args = words.map { "%" + it.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%" }.toMutableList()
        var sql = "SELECT chat, json FROM msg WHERE $where"
        if (only != null) { sql += " AND chat = ?"; args += only.key }
        sql += " ORDER BY ts DESC LIMIT $limit"
        return readableDatabase.rawQuery(sql, args.toTypedArray()).use { c ->
            ArrayList<Msg>().apply {
                while (c.moveToNext()) {
                    val chat = chats[c.getString(0)] ?: continue
                    if (chat.locked) continue
                    add(Msg(JSONObject(c.getString(1)).put("chat_id", chat.id).put("chat_type", chat.type)))
                }
            }
        }
    }

    // -- media in WhatsApp's folder ------------------------------------------------

    private val found = ConcurrentHashMap<String, String>()

    /** What the last backup saw in WhatsApp's folder, so the phone's own copy of a file can be shown. */
    fun present(files: List<Source.Entry>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("present", null, null)
            val row = ContentValues()
            for (f in files) {
                if (!f.path.startsWith("Media/")) continue
                row.clear()
                row.put("path", f.path)
                row.put("uri", f.uri.toString())
                db.insert("present", null, row)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        found.clear()
    }

    /** The file on the phone for a path in the archive, or null when the phone does not hold it. */
    fun local(archivePath: String): String? {
        found[archivePath]?.let { return it.ifEmpty { null } }
        val uri = runCatching {
            readableDatabase.rawQuery(
                "SELECT p.uri FROM file f JOIN present p ON p.path = f.original WHERE f.archive = ?", arrayOf(archivePath),
            ).use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()?.takeIf(::exists) // deleted from the phone since the last backup: the server still has it
        found[archivePath] = uri.orEmpty()
        return uri
    }

    private fun exists(uri: String): Boolean = runCatching {
        context.contentResolver.query(Uri.parse(uri), arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
            ?.use { it.moveToFirst() }
    }.getOrNull() == true

    fun forget(context: Context) {
        close()
        found.clear()
        SQLiteDatabase.deleteDatabase(file(context))
    }

    companion object {
        fun file(context: Context) = File(context.noBackupFilesDir, "offline.db")

        fun bytes(context: Context): Long = listOf("", "-wal", "-shm").sumOf { File(file(context).path + it).length() }

        private fun searchable(m: JSONObject): String? =
            listOf(m.optString("text_body"), m.optString("media_name"), m.optString("link_title"))
                .filter { it.isNotBlank() && it != "null" }.joinToString("\n").lowercase().ifEmpty { null }

        /** Leaves out what the app reads as empty anyway, which is most of every message. */
        private fun compact(m: JSONObject): JSONObject {
            val out = JSONObject()
            for (key in m.keys()) {
                if (key == "chat_id" || key == "chat_type") continue
                val v = m.opt(key)
                val empty = v == null || v == JSONObject.NULL || v == "" || v == false ||
                    (v is Int && v == 0) || (v is Long && v == 0L) || (v is JSONArray && v.length() == 0)
                if (!empty) out.put(key, v)
            }
            return out
        }
    }
}
