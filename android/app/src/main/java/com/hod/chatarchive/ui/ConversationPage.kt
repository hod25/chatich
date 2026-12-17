package com.hod.chatarchive.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.hod.chatarchive.Msg
import com.hod.chatarchive.Texts
import com.hod.chatarchive.app
import com.hod.chatarchive.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationPage(home: Home, state: Conversation) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val chat = state.chat
    var menu by remember { mutableStateOf<Msg?>(null) }
    var searching by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val files = rememberFiles()
    val act = remember(state) {
        ChatActions(
            menu = { menu = it },
            quote = { m -> m.quote?.let { q -> if (q.ts > 0) scope.launch { state.jump(q.ts, q.id) } } },
            view = { m ->
                if (m.path != null) {
                    val all = state.messages.filter { it.visual && it.path != null }.asReversed()
                    home.open(MediaScreen(all, all.indexOfFirst { it.id == m.id }.coerceAtLeast(0)))
                }
            },
            document = files::open,
            open = { openLink(context, it) },
        )
    }
    LaunchedEffect(state) { state.open() }
    LaunchedEffect(home.net, home.processing) { if (state.problem != null) state.retry() }
    LaunchedEffect(state) {
        snapshotFlow {
            val info = state.list.layoutInfo
            Triple(info.visibleItemsInfo.lastOrNull()?.index ?: 0, state.list.firstVisibleItemIndex, state.messages.size)
        }.distinctUntilChanged().collect { (last, first, _) ->
            if (last > state.rows.size - 25) state.loadOlder()
            if (first < 15) state.loadNewer()
        }
    }
    LaunchedEffect(state.highlighted) {
        if (state.highlighted != null) {
            delay(1800)
            state.highlighted = null
        }
    }
    Scaffold(
        Modifier.imePadding(),
        topBar = {
            if (searching) ChatSearchBar(state) { searching = false }
            else TopAppBar(
                title = {
                    Row(Modifier.fillMaxWidth().clickable { home.open(InfoScreen(chat)) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(chat, 40.dp)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(chat.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val under = if (chat.isGroup) chat.community.ifBlank { tr("לפרטי הקבוצה", "Tap for group info") } else tr("לפרטי איש הקשר", "Tap for contact info")
                            // Two lines of large text do not fit in the bar.
                            if (LocalDensity.current.fontScale < 1.4f) Text(under, color = wa.dim, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                        }
                    }
                },
                navigationIcon = { IconButton(home::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("חזרה", "Back")) } },
                actions = {
                    var open by remember { mutableStateOf(false) }
                    IconButton({ open = true }) { Icon(Icons.Filled.MoreVert, tr("אפשרויות", "Options")) }
                    DropdownMenu(open, { open = false }) {
                        DropdownMenuItem({ Text(tr("חיפוש בצ'אט", "Search in chat")) }, { open = false; searching = true })
                        DropdownMenuItem({ Text(tr("מעבר לתאריך", "Go to date")) }, { open = false; picking = true })
                        DropdownMenuItem({ Text(tr("מדיה, קישורים ומסמכים", "Media, links and documents")) }, { open = false; home.open(GalleryScreen(chat)) })
                        DropdownMenuItem({ Text(if (chat.isGroup) tr("פרטי הקבוצה", "Group info") else tr("פרטי איש הקשר", "Contact info")) }, { open = false; home.open(InfoScreen(chat)) })
                    }
                },
            )
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad).background(wa.wallpaper)) {
            val rows = state.rows
            when {
                rows.isNotEmpty() -> Messages(state, act)
                state.loading -> Loading()
                state.problem != null -> Empty(Icons.Outlined.CloudOff, tr("ההודעות לא נטענו", "The messages did not load"), state.problem, tr("ניסיון נוסף", "Try again")) { scope.launch { state.retry() } }
                else -> Notice(tr("אין הודעות בצ'אט הזה", "No messages in this chat"), Modifier.align(Alignment.Center))
            }
            if (rows.isNotEmpty() && state.problem != null) Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(start = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(state.problem!!, Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
                TextButton({ scope.launch { state.retry() } }) { Text(tr("ניסיון נוסף", "Try again")) }
            }
            if (files.busy) Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        }
    }
    menu?.let { MessageMenu(it, files) { menu = null } }
    if (picking) DatePick(state, { picking = false }) { ts -> scope.launch { state.jump(ts, null) } }
}

@Composable
private fun Messages(state: Conversation, act: ChatActions) {
    val scope = rememberCoroutineScope()
    val rows = state.rows
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state.list, PaddingValues(bottom = 10.dp, top = 6.dp), reverseLayout = true) {
            items(rows, { it.key }, { it::class }) { row ->
                when (row) {
                    is DayRow -> Notice(Texts.day(row.ts), Modifier.padding(top = 8.dp, bottom = 2.dp))
                    is AlbumRow -> AlbumItem(row, act, row.items.any { it.id == state.highlighted })
                    is MessageRow -> MessageItem(state.chat, row.msg, row.first, row.msg.id == state.highlighted, act)
                }
            }
            if (state.hasOlder) item("older") {
                Box(Modifier.fillMaxWidth().padding(16.dp), Alignment.Center) { CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp) }
            }
        }
        // The day of what is on top, while scrolling.
        val day by remember(state) {
            derivedStateOf {
                state.list.layoutInfo.visibleItemsInfo.lastOrNull { it.index < state.rows.size }?.let { state.rows.getOrNull(it.index) }
                    ?.takeIf { it !is DayRow }?.let { Texts.day(it.ts) }
            }
        }
        var shown by remember { mutableStateOf(false) }
        LaunchedEffect(state.list.isScrollInProgress) {
            if (state.list.isScrollInProgress) shown = true else {
                delay(1200)
                shown = false
            }
        }
        AnimatedVisibility(shown && day != null, Modifier.align(Alignment.TopCenter), fadeIn(), fadeOut()) { Notice(day.orEmpty()) }
        val away by remember(state) { derivedStateOf { state.list.firstVisibleItemIndex > 3 || state.hasNewer } }
        AnimatedVisibility(away, Modifier.align(Alignment.BottomEnd).padding(14.dp), fadeIn(), fadeOut()) {
            SmallFloatingActionButton({ scope.launch { state.toEnd() } }, containerColor = wa.chip, contentColor = wa.dim) {
                Icon(Icons.Filled.KeyboardArrowDown, tr("להודעה האחרונה", "Go to the latest message"))
            }
        }
    }
}

// -- search inside the chat -------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatSearchBar(state: Conversation, close: () -> Unit) {
    val archive = LocalContext.current.app.archive
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Msg>>(emptyList()) }
    var at by remember { mutableIntStateOf(0) }
    var note by remember { mutableStateOf<String?>(null) }
    BackHandler { close() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(query) {
        found = emptyList()
        note = null
        if (query.trim().length < 2) return@LaunchedEffect
        delay(400)
        try {
            while (archive.prepareSearch().third) {
                note = tr("מכין את החיפוש…", "Preparing search…")
                delay(1000)
            }
            found = archive.search(query.trim(), state.chat)
            at = 0
            note = if (found.isEmpty()) tr("לא נמצא", "Not found") else null
            found.firstOrNull()?.let { state.jump(it.ts, it.id) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            note = tr("החיפוש לא הצליח", "The search failed")
        }
    }
    fun go(to: Int) {
        if (to !in found.indices) return
        keyboard.clearFocus()
        at = to
        scope.launch { state.jump(found[to].ts, found[to].id) }
    }
    TopAppBar(
        title = { SearchField(query, { query = it }, tr("חיפוש בצ'אט", "Search in chat"), Modifier.focusRequester(focus)) { keyboard.clearFocus() } },
        navigationIcon = { IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("סגירת החיפוש", "Close search")) } },
        actions = {
            Text(note ?: if (found.isEmpty()) "" else "${at + 1}/${found.size}", color = wa.dim, style = MaterialTheme.typography.bodySmall)
            IconButton({ go(at + 1) }, enabled = at + 1 < found.size) { Icon(Icons.Filled.KeyboardArrowUp, tr("תוצאה ישנה יותר", "Older result")) }
            IconButton({ go(at - 1) }, enabled = at > 0 && found.isNotEmpty()) { Icon(Icons.Filled.KeyboardArrowDown, tr("תוצאה חדשה יותר", "Newer result")) }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DatePick(state: Conversation, close: () -> Unit, pick: (Long) -> Unit) {
    val shown = state.rows.getOrNull(state.list.firstVisibleItemIndex)?.ts ?: System.currentTimeMillis()
    // The picker counts days in UTC.
    val local = Instant.ofEpochMilli(shown).atZone(ZoneId.systemDefault()).toLocalDate()
    val picker = rememberDatePickerState(
        initialSelectedDateMillis = local.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        yearRange = 2009..java.time.LocalDate.now().year,
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= System.currentTimeMillis()
        },
    )
    DatePickerDialog(close, {
        TextButton({
            picker.selectedDateMillis?.let {
                val day = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                pick(day.atTime(LocalTime.MIN).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
            }
            close()
        }) { Text(tr("מעבר", "Go")) }
    }, dismissButton = { TextButton(close) { Text(tr("ביטול", "Cancel")) } }) {
        DatePicker(picker, title = { Text(tr("מעבר לתאריך", "Go to date"), Modifier.padding(24.dp, 16.dp)) }, showModeToggle = false)
    }
}

// -- what can be done with a message ------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MessageMenu(msg: Msg, files: Files, close: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var details by remember { mutableStateOf(false) }
    if (details) return AlertDialog(
        close, { TextButton(close) { Text(Texts["common.close"]) } }, title = { Text(tr("פרטי ההודעה", "Message details")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Detail(tr("נשלחה", "Sent"), Texts.full(msg.ts))
                Detail(tr("מאת", "From"), if (msg.mine) Texts["common.you"] else msg.sender)
                if (msg.type != "text") Detail(tr("סוג", "Type"), Texts.kind(if (msg.voice) "voice" else msg.type))
                Detail(tr("קובץ", "File"), msg.shownName)
                if (msg.size > 0) Detail(tr("גודל", "Size"), size(context, msg.size))
                if (msg.width > 0) Detail(tr("מידות", "Dimensions"), "‎${msg.width} × ${msg.height}")
            }
        },
    )
    ModalBottomSheet(close, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(bottom = 20.dp)) {
            if (msg.text.isNotBlank()) MenuLine(Icons.Outlined.ContentCopy, tr("העתקת הטקסט", "Copy text")) {
                clipboard.setText(AnnotatedString(msg.text))
                close()
            }
            if (msg.path != null || msg.text.isNotBlank()) MenuLine(Icons.Outlined.Share, tr("שיתוף", "Share")) {
                close()
                files.share(msg)
            }
            if (msg.path != null) MenuLine(Icons.Outlined.SaveAlt, tr("שמירה בטלפון", "Save to phone")) {
                close()
                files.save(msg)
            }
            MenuLine(Icons.Outlined.Info, tr("פרטים", "Details")) { details = true }
        }
    }
}

@Composable
private fun MenuLine(icon: ImageVector, text: String, run: () -> Unit) = Line(icon, text, null, run)

@Composable
fun Detail(name: String, value: String) {
    if (value.isBlank()) return
    Column {
        Text(name, color = wa.dim, style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

fun openLink(context: Context, url: String) {
    val uri = Uri.parse(url)
    // Messages come from other people, so only kinds of links that just show something are opened.
    if (uri.scheme?.lowercase() !in setOf("http", "https", "mailto", "tel", "geo")) return
    try {
        context.startActivity(Intent(if (uri.scheme == "tel") Intent.ACTION_DIAL else Intent.ACTION_VIEW, uri))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, tr("אין בטלפון אפליקציה שפותחת את הקישור", "No app on the phone can open this link"), Toast.LENGTH_SHORT).show()
    }
}

/** Links inside texts go through the same check. */
class SafeLinks(private val context: Context) : UriHandler {
    override fun openUri(uri: String) = openLink(context, uri)
}

@Composable
fun rememberFiles(): Files {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember { Files(context) { scope.launch { it() } } }
}

/** Brings a file from the archive to another app, or to the phone's own folders. */
class Files(private val context: Context, private val launch: (suspend () -> Unit) -> Unit) {
    var busy by mutableStateOf(false)
        private set

    private fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    private fun fetch(msg: Msg, use: suspend (File, String) -> Unit) {
        val path = msg.path ?: return say(tr("הקובץ לא היה בטלפון בזמן הגיבוי", "The file was not on the phone during the backup"))
        if (busy) return
        busy = true
        launch {
            try {
                val stored = path.replace('\\', '/').substringAfterLast('/')
                val ending = stored.substringAfterLast('.', "")
                val name = msg.name.ifBlank { stored }.let { if ('.' in it || ending.isEmpty()) it else "$it.$ending" }
                val file = context.app.archive.download(context, path, name)
                use(file, MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(tr("הקובץ לא ירד. כדאי לבדוק את החיבור לשרת.", "The file did not download. Check the connection to the server."))
            } finally {
                busy = false
            }
        }
    }

    private fun uri(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    fun open(msg: Msg) = fetch(msg) { file, mime ->
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri(file), mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: ActivityNotFoundException) {
            say(tr("אין בטלפון אפליקציה שפותחת את הקובץ הזה", "No app on the phone can open this file"))
        }
    }

    fun share(msg: Msg) {
        if (msg.path == null) return send(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, msg.text))
        fetch(msg) { file, mime ->
            send(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri(file)).apply {
                clipData = ClipData.newRawUri(null, uri(file))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        }
    }

    private fun send(intent: Intent) = context.startActivity(Intent.createChooser(intent, null))

    fun save(msg: Msg) = fetch(msg) { file, mime ->
        withContext(Dispatchers.IO) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Chat Archive")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val to = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw java.io.IOException("insert")
            resolver.openOutputStream(to)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(to, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }
        say(tr("נשמר בתיקיית ההורדות", "Saved to Downloads"))
    }
}
