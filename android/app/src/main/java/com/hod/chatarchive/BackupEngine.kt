package com.hod.chatarchive

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Sends what is new to the server. Only reads on the phone; nothing is ever deleted on either side. */
object BackupEngine {
    enum class Phase { IDLE, CHECKING, UPLOADING, RESTORING, WAITING }
    class State(val phase: Phase, val doneBytes: Long = 0, val totalBytes: Long = 0)

    /** A reason to stop that the user can act on. */
    class Problem(val text: String) : Exception(text)

    private const val MAX_OUTAGE_MS = 15 * 60_000L
    private const val SMALL_FILE = 2 * 1024 * 1024
    private const val SMALL_AT_ONCE = 3
    private const val DATABASE = "msgstore.db.crypt15"

    @Volatile var state = State(Phase.IDLE)
        internal set
    private val busy = AtomicBoolean()

    /** Restoring and backing up never run at the same time. */
    internal fun exclusively(work: () -> Unit) {
        if (!busy.compareAndSet(false, true)) return
        try {
            work()
        } finally {
            state = State(Phase.IDLE)
            busy.set(false)
        }
    }

    /** Runs one backup, unless one is already running. [cancelled] stops it; the next run continues. */
    fun run(context: Context, cancelled: () -> Boolean) {
        if (!busy.compareAndSet(false, true)) return
        val prefs = Prefs(context)
        try {
            val token = prefs.token ?: return
            // The automatic job also runs while the user is still setting up; that is not a failure.
            if (prefs.lastSuccess == 0L && !(prefs.hasKey && Source.chosen(context))) return
            backup(context, prefs, Api(prefs.server, token, prefs.pin), cancelled)
            prefs.lastError = null
        } catch (_: Cancelled) {
        } catch (e: Exception) {
            // Signing out during a run makes it fail; that is not worth reporting.
            if (prefs.signedIn) prefs.lastError = explain(e)
        } finally {
            state = State(Phase.IDLE)
            busy.set(false)
        }
    }

    /** Repeats [call] while the connection or the server is down, so that a short outage does not end the backup. */
    internal fun <T> retrying(cancelled: () -> Boolean, call: () -> T): T {
        val before = state
        var downSince = 0L
        while (true) {
            try {
                return call()
            } catch (e: IOException) {
                val permanent = e is Cancelled || e is FileChanged || e is FileNotFoundException ||
                    e is ApiException && (e.status < 500 || e.status == 507)
                val now = SystemClock.elapsedRealtime()
                if (downSince == 0L) downSince = now
                if (permanent || now - downSince > MAX_OUTAGE_MS) throw e
            }
            state = State(Phase.WAITING)
            repeat(30) {
                if (cancelled()) throw Cancelled()
                Thread.sleep(100)
            }
            state = before
        }
    }

    private fun backup(context: Context, prefs: Prefs, api: Api, cancelled: () -> Boolean) {
        state = State(Phase.CHECKING)
        prefs.lastError = null // a run that the system kills must not leave an old message behind
        // The server takes no files while it processes the previous ones; the next run will send them.
        if (retrying(cancelled) { refresh(prefs, api) }) return
        if (!Source.chosen(context)) throw Problem(both("צריך לבחור את תיקיית WhatsApp.", "Choose the WhatsApp folder first."))
        val (database, files) = Source.list(context, DATABASE)
            ?: throw Problem(both("תיקיית הגיבוי של WhatsApp לא נמצאה בטלפון.", "WhatsApp's backup folder was not found on the phone."))
        // Remembers which files the phone holds, to show them from here instead of the server.
        runCatching { context.app.archive.offline.present(files) }
        if (database == null) {
            throw Problem(both("לא נמצא גיבוי מוצפן. ב-WhatsApp: הגדרות ← צ'אטים ← גיבוי ← גיבוי מוצפן מקצה לקצה, עם מפתח של 64 תווים.", "No encrypted backup was found. In WhatsApp: Settings → Chats → Chat backup → End-to-end encrypted backup, with a 64-digit key."))
        }

        // The database goes last: it should never arrive before the files it mentions.
        prefs.skipped = send(context, prefs, api, files, cancelled)
        if (Contacts.allowed(context)) sendContacts(context, prefs, api, cancelled)
        send(context, prefs, api, listOf(database), cancelled)

        if (prefs.needsFinish) {
            retrying(cancelled) {
                try {
                    api.finish()
                } catch (e: ApiException) {
                    if (e.code != "archiving") throw e // it started, but the answer was lost
                }
            }
            prefs.needsFinish = false
        }
        // Not waiting for the server: Android may end an app that only waits in the background.
        retrying(cancelled) { refresh(prefs, api) }
    }

    /** Learns how the last backup ended. True while the server is still processing it. */
    fun refresh(prefs: Prefs, api: Api): Boolean {
        val status = api.status()
        prefs.hasKey = status.getBoolean("has_key")
        prefs.lastSuccess = status.optLong("last_success_at") * 1000
        val last = status.optJSONObject("last_run")
        val failed = last?.getString("status") == "failed"
        if (failed) prefs.needsFinish = true // try again next time, also if no file changes until then
        prefs.serverProblem = when {
            !failed -> null
            last?.optString("detail") == "wrong_key_or_damaged" -> both("השרת לא הצליח לפתוח את הגיבוי. כדאי לבדוק את מפתח הגיבוי.", "The server could not open the backup. Check the backup key.")
            else -> both("השרת לא הצליח לעבד את הגיבוי. ננסה שוב בפעם הבאה.", "The server could not process the backup. It will be tried again next time.")
        }
        return status.getBoolean("archiving")
    }

    /** Returns how many files the server could not take; one odd name must not stop the rest. */
    private fun send(context: Context, prefs: Prefs, api: Api, items: List<Source.Entry>, cancelled: () -> Boolean): Int {
        val byPath = items.associateBy { it.path }
        val skipped = AtomicInteger()
        val missing = items.chunked(1000).flatMap { chunk ->
            if (cancelled()) throw Cancelled()
            val (wanted, rejected) = retrying(cancelled) {
                api.missing(
                    chunk.map { JSONObject().put("path", it.path).put("size", it.size).put("mtime_ms", it.mtime) }
                )
            }
            skipped.addAndGet(rejected.size)
            wanted
        }.mapNotNull { byPath[it] }
        val total = missing.sumOf { it.size }
        val done = AtomicLong()
        fun progress(bytes: Long) {
            state = State(Phase.UPLOADING, done.addAndGet(bytes), total)
        }
        fun sendOne(item: Source.Entry, stop: () -> Boolean) {
            progress(0)
            var counted = 0L
            try {
                // Most files are small. Reading those once, into memory, saves opening each of them twice.
                val small = if (item.size <= SMALL_FILE) Source.open(context, item).use { it.readBytes() } else null
                if (small != null && small.size.toLong() != item.size) throw FileChanged()
                fun open(): InputStream = small?.let(::ByteArrayInputStream) ?: Source.open(context, item)
                val hash = open().use { sha256(it, stop) }
                prefs.needsFinish = true
                retrying(stop) {
                    progress(-counted) // a retry sends the file from its start
                    counted = 0
                    open().use { body ->
                        api.upload(item.path, item.size, item.mtime, hash, body, stop) { n ->
                            counted += n
                            progress(n.toLong())
                        }
                    }
                }
            } catch (e: FileNotFoundException) {
                if (Source.exists(context, item)) throw e
                // Otherwise it was deleted on the phone since the folder was listed.
            } catch (e: ApiException) {
                if (e.code != "name conflict") throw e
                skipped.incrementAndGet()
            }
            progress(item.size - counted)
        }
        // A small file is mostly waiting for the server's answer; a large one fills the connection by itself.
        val (small, large) = missing.partition { it.size <= SMALL_FILE }
        inParallel(small, SMALL_AT_ONCE, cancelled, ::sendOne)
        inParallel(large, 1, cancelled, ::sendOne)
        return skipped.get()
    }

    private fun sendContacts(context: Context, prefs: Prefs, api: Api, cancelled: () -> Boolean) {
        val contacts = Contacts.read(context)
        if (contacts.isEmpty()) return
        val sent = prefs.sentContacts.toMutableMap()
        fun sendBytes(path: String, data: ByteArray) {
            val hash = sha256(ByteArrayInputStream(data), cancelled)
            if (sent[path] == hash) return
            prefs.needsFinish = true
            retrying(cancelled) {
                api.upload(path, data.size.toLong(), System.currentTimeMillis(), hash, ByteArrayInputStream(data), cancelled) {}
            }
            sent[path] = hash
            prefs.sentContacts = sent
        }
        sendBytes("contacts.csv", Contacts.toCsv(contacts))
        for ((number, entry) in contacts) {
            if (cancelled()) throw Cancelled()
            if (entry.hasPhoto) Contacts.photo(context, entry)?.let { sendBytes("Avatars/$number.jpg", it) }
        }
    }

    private fun sha256(input: InputStream, cancelled: () -> Boolean): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(128 * 1024)
        while (true) {
            if (cancelled()) throw Cancelled()
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun explain(e: Exception): String = when {
        e is Problem -> e.text
        e is ApiException && e.status == 401 -> both("צריך להתחבר מחדש לשרת.", "You need to sign in to the server again.")
        e is ApiException && e.code == "no_key" -> both("חסר מפתח גיבוי.", "The backup key is missing.")
        e is ApiException && e.code == "quota_full" -> both("נגמר המקום שהוקצה לך בשרת. מנהל השרת יכול להגדיל אותו.", "You have used all your space on the server. Its administrator can give you more.")
        e is ApiException && e.code == "disk_full" -> both("אין מספיק מקום פנוי בשרת.", "The server is out of space.")
        e is FileChanged || e is ApiException && e.code == "checksum mismatch" ->
            both("קובץ השתנה בזמן הגיבוי. ננסה שוב בפעם הבאה.", "A file changed during the backup. It will be tried again next time.")
        e is ApiException -> both("השרת החזיר שגיאה (${e.status}). ננסה שוב בפעם הבאה.", "The server returned an error (${e.status}). It will be tried again next time.")
        e is IOException -> both("אין חיבור לשרת. ננסה שוב בפעם הבאה.", "No connection to the server. It will be tried again next time.")
        else -> both("הגיבוי נכשל (${e.javaClass.simpleName}).", "The backup failed (${e.javaClass.simpleName}).")
    }
}
