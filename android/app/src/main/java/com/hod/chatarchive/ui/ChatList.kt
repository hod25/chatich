package com.hod.chatarchive.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Poll
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Badge
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.hod.chatarchive.BackupEngine
import com.hod.chatarchive.Chat
import com.hod.chatarchive.Texts
import com.hod.chatarchive.app
import com.hod.chatarchive.tr
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainTabs(home: Home) {
    val titles = listOf("Chatich", tr("שיחות", "Calls"), tr("הודעות בכוכב", "Starred messages"))
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Column {
                            Text(titles[home.tab], color = if (home.tab == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, maxLines = 1)
                            Text(home.status, style = MaterialTheme.typography.bodySmall, color = if (home.ready && home.problem != null && !home.running && !home.processing) MaterialTheme.colorScheme.error else wa.dim, maxLines = 1)
                        }
                    },
                    actions = {
                        IconButton({ home.open(SearchScreen) }) { Icon(Icons.Outlined.Search, tr("חיפוש", "Search")) }
                        IconButton({ home.open(SettingsScreen) }) { Icon(Icons.Outlined.Settings, tr("הגדרות", "Settings")) }
                    },
                )
                if (home.backup.totalBytes > 0) LinearProgressIndicator({ home.percent() / 100f }, Modifier.fillMaxWidth().height(2.dp), drawStopIndicator = {})
            }
        },
        bottomBar = {
            NavigationBar(tonalElevation = 0.dp) {
                NavigationBarItem(home.tab == 0, { home.tab = 0 }, { Icon(Icons.AutoMirrored.Outlined.Chat, null) }, label = { Text(tr("צ'אטים", "Chats")) })
                NavigationBarItem(home.tab == 1, { home.tab = 1 }, { Icon(Icons.Outlined.Call, null) }, label = { Text(tr("שיחות", "Calls")) })
                NavigationBarItem(home.tab == 2, { home.tab = 2 }, { Icon(Icons.Outlined.StarOutline, null) }, label = { Text(tr("בכוכב", "Starred")) })
            }
        },
    ) { pad ->
        when (home.tab) {
            0 -> ChatsTab(home, pad)
            1 -> CallsTab(home, pad)
            else -> StarredTab(home, pad)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatsTab(home: Home, pad: PaddingValues) {
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val all = home.chats
    PullToRefreshBox(home.refreshing, home::refresh, Modifier.fillMaxSize().padding(pad)) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 12.dp)) {
            item("setup") { SetupCard(home) }
            if (all == null) {
                item("state") { Box(Modifier.fillParentMaxHeight(.8f).fillMaxWidth()) { NoChats(home) } }
                return@LazyColumn
            }
            item("filters") {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
                    val names = listOf(tr("הכול", "All"), tr("לא נקראו", "Unread"), tr("אנשים", "People"), tr("קבוצות", "Groups"))
                    names.forEachIndexed { i, name ->
                        FilterChip(filter == i, { filter = i }, { Text(name) }, shape = CircleShape)
                    }
                }
            }
            val locked = all.count { it.locked }
            val archived = all.count { it.archived && !it.locked }
            if (filter == 0) {
                if (locked > 0) item("locked") {
                    val activity = mainActivity
                    Folder(Icons.Outlined.Lock, tr("צ'אטים נעולים", "Locked chats"), null) { activity.unlock(tr("פתיחת הצ'אטים הנעולים", "Open locked chats")) { if (it) home.open(LockedScreen) } }
                }
                if (archived > 0) item("archived") { Folder(Icons.Outlined.Archive, tr("ארכיון", "Archived"), archived) { home.open(ArchivedScreen) } }
            }
            val shown = all.filter {
                !it.archived && !it.locked && when (filter) {
                    1 -> it.unread > 0
                    2 -> !it.isGroup
                    3 -> it.isGroup
                    else -> true
                }
            }.sorted()
            items(shown, { it.key }) { ChatLine(home, it) }
            if (shown.isEmpty()) item("none") { Text(tr("אין צ'אטים להצגה", "No chats to show"), Modifier.fillMaxWidth().padding(40.dp), wa.dim, textAlign = TextAlign.Center) }
        }
    }
}

fun List<Chat>.sorted() = sortedWith(compareByDescending<Chat> { it.pinnedAt > 0 }.thenByDescending { it.ts })

/** The saved list usually appears at once, so a spinner right away would only flicker. */
@Composable
private fun LateSpinner() {
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(700)
        late = true
    }
    if (late) Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
}

@Composable
private fun NoChats(home: Home) = when {
    home.net == Net.LOADING -> LateSpinner()
    home.net == Net.BUSY || home.processing -> Empty(Icons.Outlined.CloudUpload, tr("השרת מכין את הצ'אטים", "The server is preparing your chats"), tr("הגיבוי הגיע. הצ'אטים יופיעו כאן לבד כשהעיבוד יסתיים.", "The backup has arrived. The chats will appear here by themselves when it is ready."))
    home.net == Net.EMPTY -> Empty(Icons.AutoMirrored.Outlined.Chat, tr("עוד אין צ'אטים", "No chats yet"), tr("הם יופיעו כאן אחרי הגיבוי הראשון.", "They will appear here after the first backup."))
    else -> Empty(Icons.Outlined.CloudOff, tr("אין חיבור לשרת", "No connection to the server"), tr("כדאי לבדוק את הרשת ושהשרת פועל.", "Check your network, and that the server is running."), tr("ניסיון נוסף", "Try again")) { home.refresh() }
}

@Composable
private fun Folder(icon: ImageVector, name: String, count: Int?, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(52.dp), Alignment.Center) { Icon(icon, null, tint = wa.dim) }
        Spacer(Modifier.width(14.dp))
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (count != null) Text("$count", color = wa.dim, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun ChatLine(home: Home, chat: Chat) {
    Row(Modifier.fillMaxWidth().clickable { home.openChat(chat) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(chat, 52.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(chat.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                if (chat.ts > 0) Text(Texts.short(chat.ts), style = MaterialTheme.typography.bodySmall, color = if (chat.unread > 0) wa.unread else wa.dim)
            }
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val p = chat.preview
                if (p.mine) Text(tr("את/ה: ", "You: "), color = wa.dim, style = MaterialTheme.typography.bodyMedium)
                kindIcon(p.type)?.let {
                    Icon(it, null, Modifier.size(17.dp), wa.dim)
                    Spacer(Modifier.width(4.dp))
                }
                Text(p.text, Modifier.weight(1f), color = wa.dim, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (chat.pinnedAt > 0) Icon(Icons.Filled.PushPin, tr("נעוץ", "Pinned"), Modifier.padding(start = 6.dp).size(17.dp), wa.dim)
                if (chat.unread > 0) Badge(Modifier.padding(start = 6.dp), wa.unread, if (wa.dark) Color(0xFF0B141A) else Color.White) { Text("${chat.unread}", Modifier.padding(horizontal = 3.dp, vertical = 2.dp), fontSize = 12.sp) }
            }
        }
    }
}

fun kindIcon(type: String): ImageVector? = when (type) {
    "image", "view_once" -> Icons.Filled.Photo
    "video", "gif", "video_note" -> Icons.Filled.Videocam
    "audio" -> Icons.Filled.Headphones
    "voice" -> Icons.Filled.Mic
    "document" -> Icons.AutoMirrored.Outlined.InsertDriveFile
    "sticker" -> Icons.Outlined.EmojiEmotions
    "location", "live_location" -> Icons.Filled.LocationOn
    "vcard" -> Icons.Filled.Person
    "poll" -> Icons.Filled.Poll
    "call" -> Icons.Filled.Call
    "deleted" -> Icons.Filled.Block
    else -> null
}

@Composable
fun Avatar(chat: Chat, size: Dp) {
    val archive = LocalContext.current.app.archive
    Circle(chat.name, chat.isGroup, size, if (chat.hasAvatar) archive.avatarUrl(chat) else null)
}

/** A picture, or the initials on a colour that stays the same for the same name. */
@Composable
fun Circle(name: String, group: Boolean, size: Dp, picture: String? = null) {
    val color = wa.names[Math.floorMod(name.hashCode(), wa.names.size)]
    Box(Modifier.size(size).clip(CircleShape).background(color.copy(alpha = if (wa.dark) .28f else .18f)), Alignment.Center) {
        val initials = remember(name) {
            name.split(' ').mapNotNull { w -> w.firstOrNull { it.isLetter() } }.take(2).joinToString("").uppercase()
        }
        if (initials.isNotEmpty() && name.none { it.isDigit() && name.trimStart('\u200E').startsWith("+") }) Text(initials, color = color, fontWeight = FontWeight.SemiBold, fontSize = (size.value * .36f).sp, maxLines = 1)
        else Icon(if (group) Icons.Filled.Group else Icons.Filled.Person, null, Modifier.size(size * .55f), color)
        if (picture != null) AsyncImage(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackBar(home: Home, title: String, subtitle: String? = null, actions: @Composable () -> Unit = {}) = TopAppBar(
    title = {
        Column {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = wa.dim, maxLines = 1)
        }
    },
    navigationIcon = { IconButton(home::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("חזרה", "Back")) } },
    actions = { actions() },
)

@Composable
fun FolderScreen(home: Home, title: String, none: String, which: (Chat) -> Boolean) {
    val chats = home.chats.orEmpty().filter(which).sorted()
    Scaffold(topBar = { BackBar(home, title) }) { pad ->
        if (chats.isEmpty()) Empty(Icons.Outlined.Archive, none)
        else LazyColumn(Modifier.fillMaxSize(), contentPadding = pad) { items(chats, { it.key }) { ChatLine(home, it) } }
    }
}

/** What is still missing before backups work. Nothing is shown once everything is in place. */
@Composable
private fun SetupCard(home: Home) {
    val steps = setupSteps(home)
    val step = steps.firstOrNull() ?: return
    Surface(Modifier.fillMaxWidth().padding(16.dp, 4.dp, 16.dp, 12.dp), RoundedCornerShape(18.dp), MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer) {
        Column(Modifier.padding(18.dp, 16.dp, 18.dp, 8.dp)) {
            Text(step.title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(step.why, style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically) {
                if (steps.size > 1) Text(tr("נשארו ${steps.size} צעדים", "${steps.size} steps left"), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                if (step.skip != null) TextButton(step.skip) { Text(tr("לא עכשיו", "Not now")) }
                TextButton(step.run) { Text(step.action, fontWeight = FontWeight.Bold) }
            }
        }
    }
}
