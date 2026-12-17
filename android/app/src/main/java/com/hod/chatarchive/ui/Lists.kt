package com.hod.chatarchive.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hod.chatarchive.ArchiveBusy
import com.hod.chatarchive.Msg
import com.hod.chatarchive.Texts
import com.hod.chatarchive.app
import com.hod.chatarchive.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject

@Composable
fun Loading() = Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }

fun reason(e: Exception) =
    if (e is ArchiveBusy) tr("השרת מעבד גיבוי חדש. אפשר לנסות שוב בעוד כמה דקות.", "The server is processing a new backup. Try again in a few minutes.") else tr("כדאי לבדוק את הרשת ושהשרת פועל.", "Check your network, and that the server is running.")

/** Stands for a message known only by its place, to open a chat there. */
fun marker(chatId: String, chatType: String, id: String, ts: Long) =
    Msg(JSONObject().put("msg_id", id).put("chat_id", chatId).put("chat_type", chatType).put("timestamp_ms", ts))

// -- calls --------------------------------------------------------------------------

@Composable
fun CallsTab(home: Home, pad: PaddingValues) {
    val archive = LocalContext.current.app.archive
    var calls by remember { mutableStateOf<List<JSONObject>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt, home.lastSuccess) {
        problem = null
        try {
            calls = archive.calls()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = reason(e)
        }
    }
    val hidden = home.chats.orEmpty().filter { it.locked }.mapTo(HashSet()) { it.id }
    val shown = calls?.filter { it.optString("chat_id") !in hidden }
    Box(Modifier.fillMaxSize().padding(pad)) {
        when {
            shown == null && problem != null -> Empty(Icons.Outlined.CloudOff, tr("השיחות לא נטענו", "The calls did not load"), problem, tr("ניסיון נוסף", "Try again")) { attempt++ }
            shown == null -> Loading()
            shown.isEmpty() -> Empty(Icons.Outlined.Call, tr("אין שיחות", "No calls"), tr("שיחות מהגיבוי יופיעו כאן.", "Calls from the backup will appear here."))
            else -> LazyColumn(Modifier.fillMaxSize()) { items(shown) { CallLine(home, it) } }
        }
    }
}

@Composable
private fun CallLine(home: Home, c: JSONObject) {
    val name = c.optString("caller_name").ifBlank { c.optString("caller_phone") }
    val missed = c.optBoolean("is_missed")
    val video = c.optBoolean("is_video")
    val ts = c.optLong("timestamp_ms")
    val seconds = c.optInt("duration")
    val chat = home.chats?.find { it.id == c.optString("chat_id") }
    val accent = if (missed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().clickable(chat != null) {
            if (chat != null) home.openChat(chat, marker(chat.id, chat.type, "call:" + c.optString("id"), ts))
        }.padding(16.dp, 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (chat != null) Avatar(chat, 48.dp) else Circle(name, c.optBoolean("is_group"), 48.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (missed) MaterialTheme.colorScheme.error else Color.Unspecified,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                val mine = c.optBoolean("from_me")
                Icon(
                    if (mine) Icons.AutoMirrored.Filled.CallMade else Icons.AutoMirrored.Filled.CallReceived,
                    if (mine) tr("יוצאת", "Outgoing") else if (missed) tr("לא נענתה", "Missed") else tr("נכנסת", "Incoming"), Modifier.size(16.dp), accent,
                )
                Spacer(Modifier.width(4.dp))
                val length = if (seconds > 0) " · ${Texts.length(seconds)}" else ""
                Text("${Texts.day(ts)}, ${Texts.time(ts)}$length", color = wa.dim, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Icon(if (video) Icons.Outlined.Videocam else Icons.Outlined.Call, if (video) tr("שיחת וידאו", "Video call") else tr("שיחה קולית", "Voice call"), tint = wa.dim)
    }
}

// -- starred ------------------------------------------------------------------------

@Composable
fun StarredTab(home: Home, pad: PaddingValues) {
    val archive = LocalContext.current.app.archive
    var loaded by remember { mutableStateOf<List<JSONObject>?>(null) }
    var more by remember { mutableStateOf(true) }
    var problem by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    val atEnd by remember {
        derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 8 }
    }
    LaunchedEffect(attempt, atEnd, loaded?.size) {
        if (!more || loaded != null && !atEnd) return@LaunchedEffect
        problem = null
        try {
            val (page, next) = archive.starred(loaded?.size ?: 0)
            more = next && page.isNotEmpty()
            loaded = loaded.orEmpty() + page
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = reason(e)
        }
    }
    val hidden = home.chats.orEmpty().filter { it.locked }.mapTo(HashSet()) { it.key }
    val shown = loaded?.filter { it.optString("chat_type") + ":" + it.optString("chat_id") !in hidden }
    Box(Modifier.fillMaxSize().padding(pad)) {
        when {
            shown == null && problem != null -> Empty(Icons.Outlined.CloudOff, tr("ההודעות לא נטענו", "The messages did not load"), problem, tr("ניסיון נוסף", "Try again")) { attempt++ }
            shown == null -> Loading()
            shown.isEmpty() -> Empty(Icons.Outlined.StarOutline, tr("אין הודעות בכוכב", "No starred messages"), tr("הודעות שסומנו בכוכב ב-WhatsApp יופיעו כאן.", "Messages you starred in WhatsApp will appear here."))
            else -> LazyColumn(Modifier.fillMaxSize(), list) {
                items(shown) { m ->
                    val type = if (m.isNull("media_type")) "text" else m.optString("media_type")
                    val text = if (m.isNull("text_body")) "" else m.optString("text_body")
                    Result(
                        home, m.optString("chat_id"), m.optString("chat_type"), m.optString("id"), m.optLong("timestamp") * 1000,
                        Texts.person(m.optString("sender_name")), text.ifBlank { Texts.kind(type) }, null, type,
                    )
                }
            }
        }
    }
}

/** One message in a list of results; a tap opens its chat at that message. */
@Composable
private fun Result(
    home: Home, chatId: String, chatType: String, id: String, ts: Long, sender: String, text: String, query: String?, type: String,
) {
    val chat = home.chats?.find { it.id == chatId && it.type == chatType }
    Row(
        Modifier.fillMaxWidth().clickable(chat != null) { if (chat != null) home.openChat(chat, marker(chatId, chatType, id, ts)) }
            .padding(16.dp, 10.dp)
    ) {
        if (chat != null) Avatar(chat, 44.dp) else Circle(sender, false, 44.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(chat?.name ?: sender, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                Text(Texts.short(ts), color = wa.dim, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                kindIcon(type)?.let {
                    Icon(it, null, Modifier.size(17.dp), wa.dim)
                    Spacer(Modifier.width(4.dp))
                }
                val who = if (sender.isNotBlank() && sender != chat?.name) "${tr("\u200F", "\u200E")}$sender: " else ""
                val accent = MaterialTheme.colorScheme.primary
                Text(
                    buildAnnotatedString { append(who); append(highlight(excerpt(text, query), query, accent)) },
                    color = wa.dim, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The part of a long message where the words were found. */
private fun excerpt(text: String, query: String?): String {
    val flat = text.replace('\n', ' ')
    val at = query?.let { flat.indexOf(it, ignoreCase = true) } ?: -1
    if (at <= 50) return flat
    val space = flat.indexOf(' ', at - 30)
    return "…" + flat.substring(if (space in 0 until at) space + 1 else at)
}

private fun highlight(text: String, query: String?, color: Color) = buildAnnotatedString {
    append(text)
    for (word in query.orEmpty().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }) {
        var at = text.indexOf(word, ignoreCase = true)
        while (at >= 0) {
            addStyle(SpanStyle(color, fontWeight = FontWeight.Bold), at, at + word.length)
            at = text.indexOf(word, at + word.length, ignoreCase = true)
        }
    }
}

// -- search --------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchPage(home: Home) {
    val archive = LocalContext.current.app.archive
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Msg>?>(null) }
    var searched by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var indexing by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current

    LaunchedEffect(Unit) {
        if (query.isEmpty()) focus.requestFocus()
        // The server collects the words of all chats once; until then results are partial.
        while (true) {
            val state = try {
                archive.prepareSearch()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (state == null || !state.third) break
            indexing = state.first to state.second
            delay(1500)
        }
        indexing = null
    }
    LaunchedEffect(query, indexing == null) {
        val text = query.trim()
        if (text.length < 2) {
            found = null
            problem = null
            return@LaunchedEffect
        }
        delay(300)
        try {
            found = archive.search(text)
            searched = text
            problem = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = reason(e)
        }
    }

    val text = query.trim()
    val digits = if (text.any(Char::isLetter)) "" else text.filter(Char::isDigit)
    val open = home.chats.orEmpty().filter { !it.locked }
    val chats = if (text.isEmpty()) emptyList()
    else open.filter { it.name.contains(text, true) || digits.length >= 3 && it.phone.contains(digits) }.sorted()
    val locked = home.chats.orEmpty().filter { it.locked }.mapTo(HashSet()) { it.key }
    val messages = found?.filter { "${it.chatType}:${it.chatId}" !in locked }

    Scaffold(
        Modifier.imePadding(),
        topBar = {
            Column {
                TopAppBar(
                    title = { SearchField(query, { query = it }, tr("חיפוש בצ'אטים ובהודעות", "Search chats and messages"), Modifier.focusRequester(focus)) { keyboard.clearFocus() } },
                    navigationIcon = { IconButton(home::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("חזרה", "Back")) } },
                )
                indexing?.let { (done, total) ->
                    if (total > 0) LinearProgressIndicator({ done.toFloat() / total }, Modifier.fillMaxWidth(), drawStopIndicator = {})
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(tr("מכין את החיפוש בפעם הראשונה. בינתיים התוצאות חלקיות.", "Preparing search for the first time. Until then the results are partial."), Modifier.padding(16.dp, 8.dp), wa.dim, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
    ) { pad ->
        when {
            text.isEmpty() -> Empty(Icons.Outlined.Search, tr("חיפוש בכל הארכיון", "Search the whole archive"), tr("שם של אדם או קבוצה, או מילה מתוך הודעה.", "The name of a person or a group, or a word from a message."))
            problem != null && chats.isEmpty() -> Empty(Icons.Outlined.CloudOff, tr("החיפוש לא הצליח", "The search failed"), problem)
            chats.isEmpty() && messages != null && messages.isEmpty() && searched == text ->
                Empty(Icons.Outlined.SearchOff, tr("לא נמצאו תוצאות", "No results"), tr("אפשר לנסות מילה אחרת או חלק ממנה.", "Try another word, or part of it."))
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = pad) {
                if (chats.isNotEmpty()) {
                    item { Header(tr("צ'אטים", "Chats")) }
                    items(chats.take(20), { it.key }) { ChatLine(home, it) }
                }
                if (!messages.isNullOrEmpty()) {
                    item { Header(tr("הודעות · ${messages.size}", "Messages · ${messages.size}")) }
                    items(messages) {
                        Result(home, it.chatId, it.chatType, it.id, it.ts, if (it.mine) Texts["common.you"] else it.sender, it.summary, searched, it.type)
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(text: String) =
    Text(text, Modifier.padding(16.dp, 14.dp, 16.dp, 6.dp), MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)

@Composable
fun SearchField(value: String, change: (String) -> Unit, hint: String, modifier: Modifier = Modifier, done: () -> Unit) = TextField(
    value, change, modifier.fillMaxWidth(), placeholder = { Text(hint, color = wa.dim, maxLines = 1) }, singleLine = true,
    textStyle = MaterialTheme.typography.bodyLarge,
    trailingIcon = { if (value.isNotEmpty()) IconButton({ change("") }) { Icon(Icons.Filled.Close, tr("ניקוי", "Clear")) } },
    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { done() }),
    colors = TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
    ),
)
