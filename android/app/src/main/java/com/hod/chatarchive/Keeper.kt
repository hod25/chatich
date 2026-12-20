package com.hod.chatarchive

import android.content.Context
import android.net.ConnectivityManager
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Brings the chats on the phone up to the last backup, on Wi-Fi only.
 * A stopped run continues where it ended; a chat that grew is read again only from its last days.
 */
object Keeper {
    enum class Phase { IDLE, RUNNING, WAITING_FOR_WIFI, FAILED }
    class State(val phase: Phase, val done: Int = 0, val total: Int = 0)

    @Volatile var state = State(Phase.IDLE)
        private set
    private val busy = AtomicBoolean()
    @Volatile private var stopping = false

    /** Messages are read again from this far back, to catch late reactions, edits and deletions. */
    private const val AGAIN_MS = 3L * 24 * 60 * 60 * 1000
    private const val PAGE = 2000

    fun start(context: Context) {
        val app = context.app
        val prefs = Prefs(app)
        if (!prefs.keepOffline || busy.get() || prefs.lastSuccess == 0L || prefs.offlineVersion == prefs.lastSuccess) return
        thread(name = "keeper", isDaemon = true) { run(app) { stopping } }
    }

    /** Stops a running copy, before its data is deleted. */
    fun stop() {
        stopping = true
        while (busy.get()) Thread.sleep(20)
        stopping = false
        state = State(Phase.IDLE)
    }

    /** True when every chat is as in the last backup. */
    fun run(context: Context, cancelled: () -> Boolean): Boolean {
        val app = context.app
        val prefs = Prefs(app)
        if (!prefs.keepOffline || !prefs.signedIn) return false
        if (!busy.compareAndSet(false, true)) return false
        try {
            if (app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) {
                state = State(Phase.WAITING_FOR_WIFI)
                return false
            }
            val version = prefs.lastSuccess
            val offline = app.archive.offline
            val chats = app.archive.chatsNow().filter { !it.locked }
            offline.drop(offline.keys() - chats.mapTo(HashSet()) { it.key })
            // The chats used most come first, so that they are ready soonest.
            val work = chats.filter { !offline.ready(it) }.sortedByDescending { it.ts }
            var done = chats.size - work.size
            state = State(Phase.RUNNING, done, chats.size)
            for (chat in work) {
                if (cancelled() || !prefs.keepOffline) return false
                copy(app.archive, offline, chat, cancelled)
                state = State(Phase.RUNNING, ++done, chats.size)
            }
            if (prefs.lastSuccess == version) prefs.offlineVersion = version
            state = State(Phase.IDLE)
            return true
        } catch (e: Exception) { // no server, a server that is busy, or a full phone: the next run continues
            state = State(Phase.FAILED)
            return false
        } finally {
            if (state.phase == Phase.RUNNING) state = State(Phase.IDLE)
            busy.set(false)
        }
    }

    private fun copy(archive: Archive, offline: Offline, chat: Chat, cancelled: () -> Boolean) {
        val kept = offline.kept(chat.key)
        var after = when {
            kept == null -> 0L
            kept.complete -> maxOf(0, kept.reached - AGAIN_MS)
            else -> kept.reached
        }
        while (!cancelled()) {
            val (page, files) = archive.copyPage(chat, after, PAGE)
            val last = page.lastOrNull()?.optLong("timestamp_ms") ?: after
            val end = page.size < PAGE
            // Thousands of messages in one millisecond would repeat forever; it does not happen, but must not hang.
            val next = if (last == after && !end) after + 1 else last
            offline.save(chat, page, files, Offline.Kept(if (end) chat.ts else 0, maxOf(next, kept?.reached ?: 0), end))
            if (end) return
            after = next
        }
    }
}
