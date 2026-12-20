package com.hod.chatarchive.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hod.chatarchive.Api
import com.hod.chatarchive.ApiException
import com.hod.chatarchive.ArchiveBusy
import com.hod.chatarchive.ArchiveEmpty
import com.hod.chatarchive.BackupEngine
import com.hod.chatarchive.BackupJob
import com.hod.chatarchive.Chat
import com.hod.chatarchive.Keeper
import com.hod.chatarchive.Msg
import com.hod.chatarchive.Prefs
import com.hod.chatarchive.RestoreEngine
import com.hod.chatarchive.Source
import com.hod.chatarchive.Texts
import com.hod.chatarchive.app
import com.hod.chatarchive.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface Screen
data object MainScreen : Screen
data object ArchivedScreen : Screen
data object LockedScreen : Screen
data object SettingsScreen : Screen
data object SearchScreen : Screen
data object RestoreScreen : Screen
class ConversationScreen(val state: Conversation) : Screen
class InfoScreen(val chat: Chat) : Screen
class GalleryScreen(val chat: Chat) : Screen
class PhotoScreen(val chat: Chat) : Screen
class MediaScreen(val items: List<Msg>, val start: Int) : Screen

enum class Net { OK, LOADING, BUSY, EMPTY, OFFLINE }

/** What the whole app shares: the account, the chat list, the backup status and where the user is. */
class Home(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    private val archive = app.app.archive

    var signedIn by mutableStateOf(prefs.signedIn)
        private set
    var locked by mutableStateOf(prefs.appLock)
        private set
    var chats by mutableStateOf<List<Chat>?>(null)
        private set
    var net by mutableStateOf(Net.LOADING)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var tab by mutableIntStateOf(0)
    val stack = mutableStateListOf<Screen>(MainScreen)

    // Copies of what the backup wrote, so that the screens follow it.
    var backup by mutableStateOf(BackupEngine.state)
        private set
    var processing by mutableStateOf(false)
        private set
    var lastSuccess by mutableStateOf(prefs.lastSuccess)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var hasKey by mutableStateOf(prefs.hasKey)
        private set
    var skipped by mutableIntStateOf(0)
        private set

    private var ticking: Job? = null
    private var loading: Job? = null
    private var keeping: Job? = null
    private var shownBackup = -1L

    val running get() = backup.phase != BackupEngine.Phase.IDLE

    fun open(screen: Screen) { stack.add(screen) }
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    fun unlocked() { locked = false }
    fun lock() {
        if (prefs.appLock) locked = true
        // Locked chats close in any case; opening them asks again.
        val at = stack.indexOfFirst { it is LockedScreen || it is ConversationScreen && it.state.chat.locked ||
            it is InfoScreen && it.chat.locked || it is PhotoScreen && it.chat.locked }
        if (at > 0) stack.removeRange(at, stack.size)
    }

    fun start() {
        if (!signedIn) return
        ticking?.cancel()
        ticking = viewModelScope.launch {
            if (chats == null) chats = runCatching { archive.cachedChats() }.getOrNull()
            launch { while (true) { readPrefs(); delay(500) } }
            while (true) {
                val wasProcessing = processing
                runCatching { withContext(Dispatchers.IO) { BackupEngine.refresh(prefs, Api(prefs)) } }
                    .onSuccess { processing = it }
                    .onFailure { if (it is ApiException && it.status == 401) expired() }
                readPrefs()
                // New when a backup was processed, and once more right after the server is free again.
                if (chats == null || net != Net.OK || lastSuccess != shownBackup || wasProcessing && !processing) load()?.join()
                // Brings the chats on the phone up to this backup, or continues where it stopped.
                if (net == Net.OK && !processing) Keeper.start(getApplication())
                // Looks again at once when a backup ends, as the server starts processing it then.
                withTimeoutOrNull(if (processing || net != Net.OK) 4_000 else 30_000) {
                    snapshotFlow { running }.first { it }
                    snapshotFlow { running }.first { !it }
                }
            }
        }
    }

    fun stop() {
        ticking?.cancel()
        ticking = null
    }

    /** How restoring ended, as in [RestoreEngine.result]. */
    var restored by mutableStateOf<String?>(null)
        private set

    /** Everything a backup needs is in place. */
    var ready by mutableStateOf(false)
        private set

    init { if (signedIn) readPrefs() }

    private fun readPrefs() {
        restored = RestoreEngine.result
        backup = BackupEngine.state
        lastSuccess = prefs.lastSuccess
        hasKey = prefs.hasKey
        skipped = prefs.skipped
        ready = hasKey && Source.chosen(getApplication())
        if (ready) BackupJob.schedule(getApplication())
        problem = (prefs.lastError ?: prefs.serverProblem)?.let(Texts::pick)
    }

    /** The texts inside the lists were made in the old language, so they are read again. */
    fun languageChanged() {
        if (!signedIn) return
        if (stack.size > 1) stack.removeRange(1, stack.size)
        if (tab == 0) stack.add(SettingsScreen)
        viewModelScope.launch { runCatching { archive.cachedChats() }.getOrNull()?.let { chats = it } }
    }

    fun refresh() {
        refreshing = true
        load()?.invokeOnCompletion { refreshing = false }
        if (loading == null) refreshing = false
    }

    private fun load(): Job? {
        if (loading?.isActive == true) return loading
        loading = viewModelScope.launch {
            val version = lastSuccess
            try {
                chats = archive.chats()
                net = Net.OK
                if (shownBackup != version) keepRecent()
                shownBackup = version
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                net = when (e) {
                    is ArchiveBusy -> Net.BUSY
                    is ArchiveEmpty -> Net.EMPTY
                    else -> Net.OFFLINE
                }
                if (e is ApiException && e.status == 401) expired()
            }
        }
        return loading
    }

    /** Saves the end of the chats on top, so that they open also without the server. */
    private fun keepRecent() {
        keeping?.cancel()
        val recent = chats.orEmpty().filter { !it.locked }.sorted().take(40)
        keeping = viewModelScope.launch { runCatching { for (chat in recent) archive.keep(chat) } }
    }

    fun openChat(chat: Chat, at: Msg? = null) = open(ConversationScreen(Conversation(getApplication(), chat, at)))
    fun openChat(id: String, type: String, at: Msg? = null) {
        chats?.find { it.id == id && it.type == type }?.let { openChat(it, at) }
    }

    /** The line under the title: what the backup is doing, or when it last succeeded. */
    val status: String
        get() = when (backup.phase) {
            BackupEngine.Phase.CHECKING -> tr("בודק מה חדש…", "Checking what is new…")
            BackupEngine.Phase.UPLOADING -> tr("מגבה ${percent()}%", "Backing up ${percent()}%")
            BackupEngine.Phase.RESTORING -> if (backup.totalBytes == 0L) tr("בודק מה חסר בטלפון…", "Checking what this phone is missing…") else tr("מעתיק לטלפון ${percent()}%", "Copying to the phone ${percent()}%")
            BackupEngine.Phase.WAITING -> tr("אין חיבור, ממשיך כשיחזור", "No connection, will continue when it is back")
            BackupEngine.Phase.IDLE -> when {
                processing -> tr("השרת מעבד את הגיבוי…", "The server is processing the backup…")
                !ready -> tr("הגיבוי עוד לא מוגדר", "Backup is not set up yet")
                problem != null -> tr("הגיבוי האחרון לא הושלם", "The last backup did not finish")
                net == Net.OFFLINE -> tr("אין חיבור לשרת", "No connection to the server")
                lastSuccess > 0 -> tr("גובה ${Texts.ago(lastSuccess)}", "Backed up ${Texts.ago(lastSuccess)}")
                else -> tr("עוד לא היה גיבוי", "No backup yet")
            }
        }

    fun percent(): Int = if (backup.totalBytes > 0) (backup.doneBytes * 100 / backup.totalBytes).toInt() else 0

    // -- account ------------------------------------------------------------------

    fun signedIn() {
        signedIn = true
        locked = false
        net = Net.LOADING
        start()
    }

    private fun expired() {
        if (signedIn) leave()
    }

    fun signOut(offline: () -> Unit) {
        val api = Api(prefs)
        leave()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { api.logout() }.onFailure { withContext(Dispatchers.Main) { offline() } }
        }
    }

    private fun leave() {
        stop()
        loading?.cancel()
        keeping?.cancel()
        BackupJob.cancel(getApplication())
        val context = getApplication<Application>()
        context.stopService(android.content.Intent(context, com.hod.chatarchive.BackupService::class.java))
        prefs.signOut()
        context.app.forget()
        chats = null
        shownBackup = -1
        processing = false
        stack.clear()
        stack.add(MainScreen)
        tab = 0
        signedIn = false
    }
}
