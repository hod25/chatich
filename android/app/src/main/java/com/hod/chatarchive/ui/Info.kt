package com.hod.chatarchive.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PermMedia
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.hod.chatarchive.Chat
import com.hod.chatarchive.Msg
import com.hod.chatarchive.Texts
import com.hod.chatarchive.app
import com.hod.chatarchive.objects
import com.hod.chatarchive.tr
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.text.NumberFormat
import java.util.Locale

private fun JSONObject.text(name: String) = if (isNull(name)) "" else optString(name)

@Composable
fun InfoPage(home: Home, chat: Chat) {
    val archive = LocalContext.current.app.archive
    var info by remember { mutableStateOf<JSONObject?>(null) }
    var recent by remember { mutableStateOf<List<Msg>>(emptyList()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        problem = null
        try {
            info = archive.info(chat)
            recent = archive.media(chat, "image,video").filter { it.path != null }.take(12)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = reason(e)
        }
    }
    Scaffold(topBar = { BackBar(home, if (chat.isGroup) tr("פרטי הקבוצה", "Group info") else tr("פרטי איש הקשר", "Contact info")) }) { pad ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = pad) {
            item {
                Column(Modifier.fillMaxWidth().padding(24.dp, 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.clip(CircleShape).clickable(chat.hasAvatar, tr("הגדלת התמונה", "Enlarge photo")) { home.open(PhotoScreen(chat)) }) { Avatar(chat, 116.dp) }
                    Spacer(Modifier.height(14.dp))
                    Text(chat.name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    if (chat.phone.isNotBlank() && !chat.isGroup) SelectionContainer { Text("‎+${chat.phone}", color = wa.dim) }
                    if (chat.community.isNotBlank()) Text(tr("חלק מהקהילה ${chat.community}", "Part of the community ${chat.community}"), color = wa.dim, textAlign = TextAlign.Center)
                }
            }
            if (recent.isNotEmpty()) item {
                Line(Icons.Outlined.PhotoLibrary, tr("מדיה, קישורים ומסמכים", "Media, links and documents"), null, { home.open(GalleryScreen(chat)) })
                Row(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(6.dp)) {
                    val shown = recent.take(4)
                    for (m in shown) Thumb(
                        m, Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(8.dp)).clickable {
                            val all = recent.asReversed()
                            home.open(MediaScreen(all, all.indexOf(m)))
                        }, small = true,
                    )
                    repeat(4 - shown.size) { Spacer(Modifier.weight(1f)) }
                }
            } else item { Line(Icons.Outlined.PermMedia, tr("מדיה, קישורים ומסמכים", "Media, links and documents"), null, { home.open(GalleryScreen(chat)) }) }
            val i = info
            if (i == null) {
                item {
                    if (problem != null) Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(tr("הפרטים לא נטענו. $problem", "The details did not load. $problem"), color = wa.dim, textAlign = TextAlign.Center)
                        androidx.compose.material3.TextButton({ attempt++ }) { Text(tr("ניסיון נוסף", "Try again")) }
                    } else Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() }
                }
                return@LazyColumn
            }
            val about = i.text("description").ifBlank { i.text("about") }.ifBlank { i.text("business_desc") }
            if (about.isNotBlank()) item {
                Section(if (chat.isGroup) tr("תיאור הקבוצה", "Group description") else tr("אודות", "About"))
                SelectionContainer { Text(styled(about, wa.link, wa.shade), Modifier.padding(20.dp, 4.dp), style = MaterialTheme.typography.bodyLarge) }
            }
            item {
                val n = NumberFormat.getInstance(Locale.US)
                Section(tr("בארכיון", "In the archive"))
                Column(Modifier.padding(20.dp, 6.dp), Arrangement.spacedBy(10.dp)) {
                    Detail(tr("הודעות", "Messages"), tr("${n.format(i.optLong("total"))} (${n.format(i.optLong("sent"))} שלך)", "${n.format(i.optLong("total"))} (${n.format(i.optLong("sent"))} yours)"))
                    if (i.optInt("calls_count") > 0) Detail(tr("שיחות", "Calls"), n.format(i.optInt("calls_count")))
                    if (i.optLong("first_ts") > 0) Detail(tr("ההודעה הראשונה", "First message"), Texts.day(i.optLong("first_ts")))
                    if (i.optLong("created_ts") > 0) Detail(tr("הקבוצה נוצרה", "Group created"), Texts.day(i.optLong("created_ts")))
                }
            }
            val members = i.optJSONArray("members")?.objects().orEmpty()
            if (members.isNotEmpty()) {
                item { Section(tr("משתתפים · ${members.size}", "Members · ${members.size}")) }
                items(members) { m ->
                    val number = m.text("number")
                    val theirs = home.chats?.find { !it.isGroup && it.id == number && !it.locked }
                    val name = Texts.person(m.text("name")).ifBlank { "‎+$number" }
                    Row(
                        Modifier.fillMaxWidth().clickable(theirs != null) { if (theirs != null) home.openChat(theirs) }.padding(20.dp, 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (theirs != null) Avatar(theirs, 42.dp) else Circle(name, false, 42.dp)
                        Spacer(Modifier.width(14.dp))
                        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (m.optBoolean("is_admin") || m.optBoolean("is_creator")) Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                            Text(tr("ניהול", "Admin"), Modifier.padding(9.dp, 3.dp), MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

// -- everything that was sent in the chat --------------------------------------------------

@Composable
fun GalleryPage(home: Home, chat: Chat) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(topBar = {
        Column {
            BackBar(home, chat.name)
            TabRow(tab) {
                listOf(tr("מדיה", "Media"), tr("מסמכים", "Documents"), tr("קישורים", "Links")).forEachIndexed { i, name -> Tab(tab == i, { tab = i }, text = { Text(name) }) }
            }
        }
    }) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) { androidx.compose.runtime.key(tab) { GalleryTab(home, chat, tab) } }
    }
}

@Composable
private fun GalleryTab(home: Home, chat: Chat, tab: Int) {
    val context = LocalContext.current
    val archive = context.app.archive
    val files = rememberFiles()
    var all by remember { mutableStateOf<List<Msg>?>(null) }
    var more by remember { mutableStateOf(true) }
    var problem by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val grid = rememberLazyGridState()
    val list = rememberLazyListState()
    LaunchedEffect(attempt) {
        problem = null
        snapshotFlow {
            val seen = if (tab == 0) grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index else list.layoutInfo.visibleItemsInfo.lastOrNull()?.index
            (seen ?: 0) to (all?.size ?: -1)
        }.collect { (seen, size) ->
            if (!more || size >= 0 && seen < size - 30) return@collect
            try {
                val last = all?.lastOrNull()
                val page = when (tab) {
                    0 -> archive.media(chat, "image,video,gif", last)
                    1 -> archive.documents(chat)
                    else -> archive.links(chat, last)
                }
                val known = all.orEmpty().mapTo(HashSet()) { it.id }
                val new = page.distinctBy { it.id }.filter { it.id !in known }
                more = tab != 1 && new.isNotEmpty()
                all = all.orEmpty() + new
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = reason(e)
                more = all == null
                if (all == null) throw CancellationException()
            }
        }
    }
    val shown = all?.filter { tab != 0 || it.path != null }
    when {
        shown == null && problem != null -> Empty(Icons.Outlined.CloudOff, tr("לא נטען", "Did not load"), problem, tr("ניסיון נוסף", "Try again")) { attempt++ }
        shown == null -> Loading()
        shown.isEmpty() && !more -> when (tab) {
            0 -> Empty(Icons.Outlined.PhotoLibrary, tr("אין תמונות או סרטונים", "No photos or videos"))
            1 -> Empty(Icons.Outlined.Folder, tr("אין מסמכים", "No documents"))
            else -> Empty(Icons.Outlined.Link, tr("אין קישורים", "No links"))
        }
        tab == 0 -> LazyVerticalGrid(GridCells.Adaptive(108.dp), Modifier.fillMaxSize(), grid, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            shown.groupBy { Texts.monthYear(it.ts) }.forEach { (month, items) ->
                item(month, { GridItemSpan(maxLineSpan) }) { Text(month, Modifier.padding(16.dp, 14.dp, 16.dp, 6.dp), wa.dim, style = MaterialTheme.typography.titleSmall) }
                itemsIndexed(items, { _, m -> m.id }) { _, m ->
                    Thumb(m, Modifier.aspectRatio(1f).clickable {
                        val ordered = shown.asReversed()
                        home.open(MediaScreen(ordered, ordered.indexOf(m)))
                    }, small = true)
                }
            }
        }
        else -> LazyColumn(Modifier.fillMaxSize(), list) {
            itemsIndexed(shown, { _, m -> m.id }) { _, m ->
                if (tab == 1) Row(Modifier.fillMaxWidth().clickable { files.open(m) }.padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    FileIcon(m, 44.dp)
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(m.shownName.ifBlank { Texts["media.document"] }, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val detail = listOfNotNull(size(context, m.size).takeIf { m.size > 0 }, Texts.short(m.ts), tr("לא היה בטלפון", "Was not on the phone").takeIf { m.path == null })
                        Text(detail.joinToString(" · "), color = wa.dim, style = MaterialTheme.typography.bodySmall)
                    }
                } else LinkLine(m)
            }
        }
    }
    if (files.busy) Loading()
}

@Composable
private fun LinkLine(m: Msg) {
    val context = LocalContext.current
    val url = m.linkUrl.ifBlank { Regex("https?://\\S+").find(m.text)?.value.orEmpty() }
    Row(Modifier.fillMaxWidth().clickable(url.isNotBlank()) { openLink(context, url) }.padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(wa.shade), Alignment.Center) {
            Icon(Icons.Outlined.Link, null, tint = wa.dim)
            if (m.hasThumb) AsyncImage(context.app.archive.thumbUrl(m.id), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(m.linkTitle.ifBlank { url }, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${site(url)} · ${Texts.short(m.ts)}", color = wa.dim, style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
    }
}
