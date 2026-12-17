package com.hod.chatarchive.ui

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hod.chatarchive.ArchiveBusy
import com.hod.chatarchive.Chat
import com.hod.chatarchive.Msg
import com.hod.chatarchive.app
import com.hod.chatarchive.newestFirst
import com.hod.chatarchive.tr
import kotlinx.coroutines.CancellationException

/** One row in the conversation, newest first, as the list is drawn from the bottom up. */
sealed interface ChatRow { val key: String; val ts: Long }
class DayRow(override val ts: Long) : ChatRow { override val key = "day:$ts" }
class MessageRow(val msg: Msg, val first: Boolean) : ChatRow { override val key get() = msg.id; override val ts get() = msg.ts }
class AlbumRow(val items: List<Msg>, val first: Boolean) : ChatRow { override val key get() = items.first().id; override val ts get() = items.first().ts }

/** The messages of one open chat. Holds a window of the chat, which grows at both ends while scrolling. */
class Conversation(context: Context, val chat: Chat, private val target: Msg? = null) {
    private val archive = context.app.archive
    val list = LazyListState()

    var messages by mutableStateOf<List<Msg>>(emptyList())
        private set
    var loading by mutableStateOf(true)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var hasOlder by mutableStateOf(true)
        private set
    var hasNewer by mutableStateOf(false)
        private set
    var highlighted by mutableStateOf<String?>(null)
    private var opened = false
    private var busyOlder = false
    private var busyNewer = false

    val rows: List<ChatRow> by derivedStateOf { rowsOf(messages) }

    suspend fun open() {
        if (opened) return
        if (target != null) {
            if (jump(target.ts, target.id)) opened = true
            return
        }
        if (messages.isEmpty()) archive.run { if (!chat.locked) cachedMessages(chat) else null }?.let { messages = it }
        attempt {
            val fresh = archive.latest(chat)
            messages = fresh
            hasOlder = fresh.isNotEmpty()
            hasNewer = false
            opened = true
        }
        loading = false
    }

    suspend fun loadOlder() {
        if (busyOlder || !opened || !hasOlder) return
        busyOlder = true
        try {
            attempt { hasOlder = add(archive.older(chat, messages.last().ts)) }
        } finally {
            busyOlder = false
        }
    }

    suspend fun loadNewer() {
        if (busyNewer || !opened || !hasNewer) return
        busyNewer = true
        try {
            attempt { hasNewer = add(archive.newer(chat, messages.first().ts)) }
        } finally {
            busyNewer = false
        }
    }

    /** False when the page brought nothing new, which is how the end of the chat shows. */
    private fun add(page: List<Msg>): Boolean {
        val known = messages.mapTo(HashSet()) { it.id }
        val new = page.filter { it.id !in known }
        if (new.isNotEmpty()) messages = (messages + new).newestFirst()
        return new.isNotEmpty()
    }

    /** Shows the message from that moment, loading its surroundings when it is not in the window yet. */
    suspend fun jump(ts: Long, id: String?): Boolean {
        if (messages.none { it.id == id }) {
            loading = messages.isEmpty()
            val ok = attempt {
                messages = archive.around(chat, ts)
                hasOlder = true
                hasNewer = true
                opened = true
            }
            loading = false
            if (!ok) return false
        }
        // Without a message to look for, it is a day: its first message goes near the top.
        val found = messages.find { it.id == id } ?: messages.lastOrNull { it.ts >= ts } ?: messages.firstOrNull() ?: return false
        val index = rows.indexOfFirst { r -> r is MessageRow && r.msg.id == found.id || r is AlbumRow && r.items.any { it.id == found.id } }
        if (index >= 0) list.scrollToItem(index, -(list.layoutInfo.viewportSize.height * (if (id == null) 3 else 2) / 5))
        if (id != null) highlighted = found.id
        return true
    }

    suspend fun toEnd() {
        if (hasNewer) {
            attempt {
                messages = archive.latest(chat)
                hasNewer = false
                hasOlder = true
            }
            list.scrollToItem(0)
        } else if (list.firstVisibleItemIndex > 30) list.scrollToItem(0) else list.animateScrollToItem(0)
    }

    suspend fun retry() {
        problem = null
        if (opened) { loadOlder(); loadNewer() } else open()
    }

    private suspend fun attempt(block: suspend () -> Unit): Boolean = try {
        block()
        problem = null
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        problem = if (e is ArchiveBusy) tr("השרת מעבד גיבוי חדש. ההודעות יופיעו לבד כשיסיים.", "The server is processing a new backup. The messages will appear when it is done.") else tr("אין חיבור לשרת.", "No connection to the server.")
        false
    }

    private fun rowsOf(all: List<Msg>): List<ChatRow> {
        val out = ArrayList<ChatRow>(all.size + 16)
        var i = 0
        while (i < all.size) {
            val m = all[i]
            var end = i + 1
            if (m.inAlbum()) while (end < all.size && all[end].inAlbum() && all[end].continues(all[end - 1])) end++
            if (end - i < ALBUM_FROM) end = i + 1
            val before = all.getOrNull(end)
            val oldest = all[end - 1]
            val first = before == null || !oldest.sameSide(before)
            out += if (end - i > 1) AlbumRow(all.subList(i, end).toList(), first) else MessageRow(m, first)
            if (before == null && !hasOlder || before != null && !sameDay(before.ts, oldest.ts)) out += DayRow(dayStart(oldest.ts))
            i = end
        }
        return out
    }

    private fun Msg.inAlbum() = (type == "image" || type == "video") && !videoNote && !viewOnce && text.isBlank() && quote == null && reactions.isEmpty() && (path != null)
    private fun Msg.continues(later: Msg) = mine == later.mine && sender == later.sender && later.ts - ts < 60_000 && sameDay(ts, later.ts)
    private fun Msg.sameSide(older: Msg) =
        !older.centered && mine == older.mine && sender == older.sender && sameDay(ts, older.ts) && ts - older.ts < 600_000

    private companion object {
        const val ALBUM_FROM = 4
        fun dayStart(ts: Long): Long = java.time.Instant.ofEpochMilli(ts).atZone(java.time.ZoneId.systemDefault())
            .toLocalDate().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        fun sameDay(a: Long, b: Long) = dayStart(a) == dayStart(b)
    }
}
