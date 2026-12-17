package com.hod.chatarchive.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.LooksOne
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.hod.chatarchive.Msg
import com.hod.chatarchive.Texts
import com.hod.chatarchive.VideoFrame
import com.hod.chatarchive.app
import com.hod.chatarchive.tr

@Composable
fun MessageContent(msg: Msg, act: ChatActions) {
    when (msg.type) {
        "image", "video", "gif" -> if (msg.path == null && msg.viewOnce) ViewOnce(msg) else Picture(msg, act)
        "sticker" -> Sticker(msg)
        "audio" -> Voice(msg)
        "document" -> Document(msg)
        "location", "live_location" -> Place(msg, act)
        "vcard" -> Person(msg, act)
        "poll" -> Poll(msg)
        "call" -> CallInfo(msg)
        "deleted" -> DeletedText(msg)
        else -> {
            if (msg.linkTitle.isNotBlank() || msg.linkDescription.isNotBlank()) LinkCard(msg, act)
            if (msg.text.isNotEmpty()) TextBody(msg) else WithStamp(msg) { Text(Texts.kind(msg.type), color = wa.dim) }
        }
    }
}

private val mediaWidth = 260.dp

// -- pictures ---------------------------------------------------------------------------

@Composable
private fun Picture(msg: Msg, act: ChatActions) {
    val round = msg.videoNote
    // Old pictures are often gone from the phone, and a large empty square for each would bury the chat.
    val ratio = if (round) 1f else if (msg.path == null && !msg.hasThumb) 2.6f else if (msg.width > 0 && msg.height > 0) (msg.width.toFloat() / msg.height).coerceIn(.66f, 1.9f) else 1f
    Box(Modifier.width(if (round) 220.dp else mediaWidth).aspectRatio(ratio).clip(if (round) CircleShape else RoundedCornerShape(9.dp))) {
        Thumb(msg, Modifier.fillMaxSize())
        if (msg.text.isBlank() && !round) StampOnPicture(msg, Modifier.align(Alignment.BottomEnd))
    }
    if (msg.text.isNotBlank()) Box(Modifier.width(mediaWidth)) { TextBody(msg) } else if (round) WithStamp(msg) {}
}

@Composable
private fun StampOnPicture(msg: Msg, modifier: Modifier) = Box(
    modifier.background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .45f)))).fillMaxWidth().padding(8.dp, 10.dp, 8.dp, 4.dp),
    Alignment.CenterEnd,
) { Stamp(msg, Color.White) }

/** The picture itself, or the first frame of a video with a play button. */
@Composable
fun Thumb(msg: Msg, modifier: Modifier = Modifier, small: Boolean = false) {
    val archive = LocalContext.current.app.archive
    var failed by remember(msg.id) { mutableStateOf(false) }
    val moving = msg.type != "image"
    val source: Any? = when {
        !moving && msg.path != null && !failed -> archive.mediaUrl(msg.path)
        moving && msg.path != null && !failed -> VideoFrame(archive.mediaUrl(msg.path))
        msg.hasThumb -> archive.thumbUrl(msg.id)
        else -> null
    }
    Box(modifier.background(if (moving && msg.path != null) Color(0xFF26343B) else wa.shade), Alignment.Center) {
        val gone = msg.path == null || !moving && failed && source == null
        if (source != null) AsyncImage(
            source, Texts.kind(msg.type), Modifier.fillMaxSize(), contentScale = ContentScale.Crop, onError = { failed = true },
        )
        if (gone) Column(
            if (source != null) Modifier.clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = .5f)).padding(8.dp) else Modifier.padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val color = if (source != null) Color.White else wa.dim
            Icon(Icons.Outlined.BrokenImage, Texts["media.not_found"], Modifier.size(if (small) 22.dp else 34.dp), color)
            if (!small) Text(if (msg.path != null) tr("התמונה לא נטענה", "The photo did not load") else if (moving) tr("הסרטון לא היה בטלפון", "The video was not on the phone") else tr("התמונה לא הייתה בטלפון", "The photo was not on the phone"), color = color, style = MaterialTheme.typography.bodySmall)
        } else if (moving) {
            Box(Modifier.size(if (small) 32.dp else 52.dp).clip(CircleShape).background(Color.Black.copy(alpha = .5f)), Alignment.Center) {
                if (msg.type == "gif") Text("GIF", color = Color.White, fontWeight = FontWeight.Bold, fontSize = if (small) 11.sp else 15.sp)
                else Icon(Icons.Filled.PlayArrow, tr("הפעלת הסרטון", "Play video"), Modifier.size(if (small) 20.dp else 32.dp), Color.White)
            }
            if (msg.seconds > 0 && msg.type != "gif") Row(
                Modifier.align(Alignment.BottomStart).padding(7.dp, 4.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Videocam, null, Modifier.size(14.dp), Color.White)
                Spacer(Modifier.width(3.dp))
                Text(Texts.length(msg.seconds), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp)
            }
        }
    }
}

@Composable
private fun ViewOnce(msg: Msg) = WithStamp(msg) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.LooksOne, null, Modifier.size(20.dp), wa.dim)
        Spacer(Modifier.width(6.dp))
        Text(Texts[if (msg.type == "image") "media.view_once_photo" else "media.view_once_video"], color = wa.dim)
    }
}

@Composable
private fun Sticker(msg: Msg) {
    val archive = LocalContext.current.app.archive
    if (msg.path == null) return WithStamp(msg) { Text("${Texts["media.sticker"]} · ${Texts["common.unavailable"]}", color = wa.dim) }
    Column(horizontalAlignment = Alignment.End) {
        AsyncImage(archive.mediaUrl(msg.path), Texts["media.sticker"], Modifier.size(150.dp))
        Surface(shape = CircleShape, color = wa.chip) { Stamp(msg, modifier = Modifier.padding(8.dp, 2.dp)) }
    }
}

/** Four pictures in a square; the last one tells how many more there are. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AlbumItem(row: AlbumRow, act: ChatActions, lit: Boolean) {
    val mine = row.items[0].mine
    val oldestFirst = row.items.asReversed()
    Box(
        Modifier.fillMaxWidth().background(if (lit) MaterialTheme.colorScheme.primary.copy(alpha = .22f) else Color.Transparent)
            .padding(start = 14.dp, end = 14.dp, top = if (row.first) 8.dp else 2.dp),
        if (mine) Alignment.TopEnd else Alignment.TopStart,
    ) {
        Column(Modifier.clip(RoundedCornerShape(12.dp)).background(if (mine) wa.outgoing else wa.incoming).padding(4.dp).width(276.dp), Arrangement.spacedBy(3.dp)) {
            val who = row.items[0].sender
            if (row.first && !mine && row.items[0].chatType == "group" && who.isNotBlank()) Text(
                who, Modifier.padding(6.dp, 2.dp), wa.names[Math.floorMod(who.hashCode(), wa.names.size)], style = MaterialTheme.typography.labelLarge, maxLines = 1,
            )
            for (line in 0..1) Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                for (i in line * 2..line * 2 + 1) {
                    val m = oldestFirst[i]
                    val more = oldestFirst.size - 4
                    Box(
                        Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(8.dp))
                            .combinedClickable(onLongClick = { act.menu(m) }) { act.view(m) }
                    ) {
                        Thumb(m, Modifier.fillMaxSize(), small = true)
                        if (i == 3 && more > 0) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .5f)), Alignment.Center) {
                            Text("\u200E+$more", color = Color.White, fontSize = 28.sp)
                        } else StampOnPicture(m, Modifier.align(Alignment.BottomEnd))
                    }
                }
            }
        }
    }
}

// -- sound --------------------------------------------------------------------------------

@Composable
private fun Voice(msg: Msg) {
    val app = LocalContext.current.app
    val p = app.player
    val mine = p.current == msg.id
    val name = msg.shownName.takeIf { !msg.voice && it.isNotBlank() }
    if (name != null) Row(Modifier.padding(6.dp, 2.dp).width(250.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Headphones, null, Modifier.size(16.dp), wa.dim)
        Spacer(Modifier.width(6.dp))
        Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (msg.path == null) return WithStamp(msg) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Mic, null, Modifier.size(18.dp), wa.dim)
            Spacer(Modifier.width(6.dp))
            Text(tr("ההקלטה לא הייתה בטלפון", "The recording was not on the phone"), color = wa.dim)
        }
    }
    if (mine && p.playing) LaunchedEffect(Unit) { while (true) withFrameMillis { p.tick() } }
    val total = if (mine && p.duration > 0) p.duration else msg.seconds * 1000L
    val part = if (mine && total > 0) (p.position.toFloat() / total).coerceIn(0f, 1f) else 0f
    // Players run left to right also in Hebrew, like the voice messages in WhatsApp's own player.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.width(264.dp).padding(2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ p.toggle(msg.id, app.archive.mediaUrl(msg.path)) }) {
                val on = mine && p.playing
                Icon(if (on) Icons.Filled.Pause else Icons.Filled.PlayArrow, Texts[if (on) "msg.pause_voice_aria" else "msg.play_voice_aria"], Modifier.size(32.dp), wa.dim)
            }
            Column(Modifier.weight(1f)) {
                Waveform(msg.waveform, part, Modifier.fillMaxWidth().height(30.dp)) { if (mine) p.seek(it) }
                Row {
                    val shown = if (mine && (p.playing || p.position > 0)) (p.position / 1000).toInt() else (total / 1000).toInt()
                    Text(if (mine && p.failed) tr("ההקלטה לא נטענה", "The recording did not load") else Texts.length(shown), Modifier.weight(1f), wa.dim, fontSize = 11.sp, lineHeight = 14.sp, textAlign = TextAlign.Left)
                    Stamp(msg)
                }
            }
            Box(Modifier.width(48.dp), Alignment.Center) {
                if (mine && (p.playing || p.position > 0)) Surface(p::nextSpeed, shape = CircleShape, color = wa.shade) {
                    Text((if (p.speed == 1.5f) "1.5" else "${p.speed.toInt()}") + "×", Modifier.padding(9.dp, 4.dp), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                } else Icon(if (msg.voice) Icons.Filled.Mic else Icons.Filled.Headphones, null, Modifier.size(24.dp), MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun Waveform(levels: List<Int>, part: Float, modifier: Modifier, seek: (Float) -> Unit) {
    val played = MaterialTheme.colorScheme.primary
    val rest = wa.dim.copy(alpha = .5f)
    Canvas(
        modifier.semantics { contentDescription = Texts["msg.voice_timeline_aria"] }
            .pointerInput(Unit) { detectTapGestures { seek(it.x / size.width) } }
            .pointerInput(Unit) { detectHorizontalDragGestures { change, _ -> seek(change.position.x / size.width) } }
    ) {
        val bars = 44
        val step = size.width / bars
        for (i in 0 until bars) {
            val level = if (levels.isEmpty()) .12f else levels[i * levels.size / bars] / 100f
            val h = maxOf(3.dp.toPx(), level.coerceIn(0f, 1f) * size.height * .85f)
            val x = i * step
            drawRoundRect(if (x < part * size.width) played else rest, Offset(x, (size.height - h) / 2), Size(step * .55f, h), CornerRadius(step))
        }
        drawCircle(played, 5.dp.toPx(), Offset((part * size.width).coerceIn(5.dp.toPx(), size.width - 5.dp.toPx()), size.height / 2))
    }
}

// -- cards --------------------------------------------------------------------------------

@Composable
private fun Document(msg: Msg) {
    val context = LocalContext.current
    Row(
        Modifier.width(mediaWidth).clip(RoundedCornerShape(8.dp)).background(wa.shade).padding(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        FileIcon(msg, 40.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(msg.shownName.ifBlank { Texts["media.document"] }, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val detail = listOfNotNull(
                msg.size.takeIf { it > 0 }?.let { size(context, it) }, extension(msg).takeIf { it.isNotEmpty() },
                tr("לא היה בטלפון", "Was not on the phone").takeIf { msg.path == null },
            ).joinToString(" · ")
            Text(detail, color = wa.dim, style = MaterialTheme.typography.bodySmall)
        }
    }
    val caption = msg.text.isNotBlank() && msg.text != msg.name
    Box(Modifier.width(mediaWidth), if (caption) Alignment.CenterStart else Alignment.CenterEnd) { if (caption) TextBody(msg) else Stamp(msg, modifier = Modifier.padding(6.dp, 2.dp)) }
}

fun extension(msg: Msg) = (msg.name.ifBlank { msg.path.orEmpty() }).substringAfterLast('.', "").takeIf { it.length in 1..5 }.orEmpty().uppercase()

@Composable
fun FileIcon(msg: Msg, size: Dp) {
    val type = extension(msg)
    val color = when (type) {
        "PDF" -> Color(0xFFD93B30)
        "DOC", "DOCX" -> Color(0xFF2B6CB8)
        "XLS", "XLSX", "CSV" -> Color(0xFF1E8449)
        "PPT", "PPTX" -> Color(0xFFD35400)
        else -> Color(0xFF6B7C85)
    }
    Box(Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(color), Alignment.Center) {
        if (type.length in 1..4) Text(type, color = Color.White, fontSize = (size.value * .28f).sp, fontWeight = FontWeight.Bold, maxLines = 1)
        else Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null, Modifier.size(size * .55f), Color.White)
    }
}

@Composable
private fun LinkCard(msg: Msg, act: ChatActions) {
    val archive = LocalContext.current.app.archive
    Column(
        Modifier.widthIn(min = mediaWidth).fillMaxWidth().padding(bottom = 3.dp).clip(RoundedCornerShape(8.dp)).background(wa.shade)
            .clickable(msg.linkUrl.isNotBlank()) { act.open(msg.linkUrl) },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (msg.hasThumb) AsyncImage(archive.thumbUrl(msg.id), null, Modifier.size(84.dp), contentScale = ContentScale.Crop)
            Column(Modifier.weight(1f).padding(10.dp, 8.dp)) {
                if (msg.linkTitle.isNotBlank()) Text(msg.linkTitle, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (msg.linkDescription.isNotBlank()) Text(msg.linkDescription, color = wa.dim, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(site(msg.linkUrl), color = wa.dim, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
        }
    }
}

fun site(url: String) = url.substringAfter("://").substringBefore('/').removePrefix("www.")

@Composable
private fun Place(msg: Msg, act: ChatActions) {
    val live = msg.type == "live_location"
    val at = if (msg.latitude != null && msg.longitude != null) "${msg.latitude},${msg.longitude}" else null
    Row(
        Modifier.width(mediaWidth).clip(RoundedCornerShape(8.dp)).background(wa.shade)
            .clickable(at != null, Texts["msg.open_in_maps"]) { act.open("geo:$at?q=$at") }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(Color(0xFFE0574A)), Alignment.Center) { Icon(Icons.Filled.LocationOn, null, tint = Color.White) }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(msg.place.ifBlank { Texts[if (live) "media.live_location" else "media.location"] }, style = MaterialTheme.typography.titleSmall, maxLines = 2)
            if (msg.address.isNotBlank()) Text(msg.address, color = wa.dim, style = MaterialTheme.typography.bodySmall, maxLines = 2)
            if (at != null) Text(Texts["msg.open_in_maps"], color = wa.link, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (msg.text.isNotBlank()) Box(Modifier.width(mediaWidth)) { TextBody(msg) }
    else Box(Modifier.width(mediaWidth), Alignment.CenterEnd) { Stamp(msg, modifier = Modifier.padding(6.dp, 2.dp)) }
}

@Composable
private fun Person(msg: Msg, act: ChatActions) {
    val name = msg.name.ifBlank { Texts["media.contact"] }
    Row(
        Modifier.width(mediaWidth).clickable(msg.path != null) { act.document(msg) }.padding(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Circle(name, false, 44.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(Texts["msg.contact_card"], color = wa.dim, style = MaterialTheme.typography.bodySmall)
        }
        Stamp(msg)
    }
}

@Composable
private fun Poll(msg: Msg) = Column(Modifier.width(mediaWidth).padding(8.dp, 4.dp)) {
    Text(msg.text.ifBlank { Texts["msg.poll"] }, style = MaterialTheme.typography.titleMedium)
    val most = msg.poll.maxOfOrNull { it.votes } ?: 0
    for (o in msg.poll) {
        Row(Modifier.padding(top = 10.dp)) {
            Text(o.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text("${o.votes}", color = wa.dim)
        }
        LinearProgressIndicator(
            { if (most > 0) o.votes.toFloat() / most else 0f }, Modifier.fillMaxWidth().padding(top = 4.dp).height(7.dp),
            trackColor = wa.shade, gapSize = 0.dp, drawStopIndicator = {},
        )
    }
    Stamp(msg, modifier = Modifier.align(Alignment.End).padding(top = 8.dp))
}

@Composable
private fun CallInfo(msg: Msg) {
    val c = msg.call
    val video = c?.optBoolean("video") == true
    val outcome = c?.optString("outcome").orEmpty()
    val seconds = c?.optInt("duration_sec") ?: 0
    val missed = outcome == "missed"
    Row(Modifier.widthIn(min = 210.dp).padding(6.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        val color = if (missed) MaterialTheme.colorScheme.error else LocalContentColor.current
        Box(Modifier.size(40.dp).clip(CircleShape).background(wa.shade), Alignment.Center) {
            Icon(
                if (missed) Icons.AutoMirrored.Filled.CallMissed else if (msg.mine) Icons.AutoMirrored.Filled.CallMade else Icons.AutoMirrored.Filled.CallReceived,
                null, Modifier.size(20.dp), color,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(Texts[if (video) "calls.video_call" else "calls.voice_call"], color = color, style = MaterialTheme.typography.titleSmall)
            Text(if (seconds > 0) Texts.length(seconds) else Texts["calls.$outcome"].takeIf { '.' !in it }.orEmpty(), color = wa.dim, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(12.dp))
        Stamp(msg, modifier = Modifier.align(Alignment.Bottom))
    }
}
