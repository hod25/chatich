package com.hod.chatarchive.ui

import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.icu.text.BreakIterator
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.hod.chatarchive.Chat
import com.hod.chatarchive.Msg
import com.hod.chatarchive.Texts
import com.hod.chatarchive.app
import com.hod.chatarchive.tr

/** What a tap inside a message can lead to. */
class ChatActions(
    val menu: (Msg) -> Unit, val quote: (Msg) -> Unit, val view: (Msg) -> Unit, val document: (Msg) -> Unit, val open: (String) -> Unit,
)

private val tail = 8.dp

/** A rounded bubble, with a small tail at the top of the first message from each person. */
private class BubbleShape(val mine: Boolean, val pointed: Boolean) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val t = tail.toPx()
        val r = CornerRadius(12.dp.toPx())
        val onLeft = mine == (layoutDirection == LayoutDirection.Rtl)
        val body = Rect(if (onLeft) t else 0f, 0f, size.width - if (onLeft) 0f else t, size.height)
        val none = CornerRadius.Zero
        val path = Path().apply {
            addRoundRect(RoundRect(body, if (pointed && onLeft) none else r, if (pointed && !onLeft) none else r, r, r))
        }
        if (pointed) {
            val edge = if (onLeft) body.left else body.right
            val tip = if (onLeft) 0f else size.width
            val point = Path().apply {
                moveTo(edge, 0f)
                lineTo(tip, 0f)
                lineTo(edge, t * 1.4f)
                close()
            }
            path.op(path, point, PathOperation.Union)
        }
        Outline.Generic(path)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageItem(chat: Chat, msg: Msg, first: Boolean, lit: Boolean, act: ChatActions) {
    if (msg.centered) return Notice(msg.systemText)
    val glow = if (lit) MaterialTheme.colorScheme.primary.copy(alpha = .22f) else Color.Transparent
    BoxWithConstraints(
        Modifier.fillMaxWidth().background(glow).padding(start = 6.dp, end = 6.dp, top = if (first) 8.dp else 2.dp),
        contentAlignment = if (msg.mine) Alignment.TopEnd else Alignment.TopStart,
    ) {
        val limit = minOf(maxWidth * .84f, 420.dp)
        Column(horizontalAlignment = if (msg.mine) Alignment.End else Alignment.Start) {
            val sticker = msg.type == "sticker" && msg.path != null
            val shape = remember(msg.mine, first) { BubbleShape(msg.mine, first) }
            val color = if (sticker) Color.Transparent else if (msg.mine) wa.outgoing else wa.incoming
            Box(
                Modifier.widthIn(max = limit).clip(shape).background(color)
                    .combinedClickable(
                        onLongClickLabel = tr("אפשרויות", "Options"), onLongClick = { act.menu(msg) },
                        onClick = {
                            if (msg.type == "document") act.document(msg) else if (msg.visual) act.view(msg)
                        },
                    )
                    .padding(start = if (msg.mine) 0.dp else tail, end = if (msg.mine) tail else 0.dp)
            ) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    Column(Modifier.width(IntrinsicSize.Max).padding(4.dp)) {
                        if (first && chat.isGroup && !msg.mine && msg.sender.isNotBlank()) Text(
                            msg.sender, Modifier.padding(start = 6.dp, end = 6.dp, top = 2.dp),
                            wa.names[Math.floorMod(msg.sender.hashCode(), wa.names.size)],
                            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Labels(msg)
                        QuoteBox(msg, act)
                        MessageContent(msg, act)
                    }
                }
            }
            if (msg.reactions.isNotEmpty()) Surface(
                Modifier.offset(y = (-6).dp).padding(horizontal = 14.dp), CircleShape, if (wa.dark) wa.incoming else Color.White, shadowElevation = 1.dp,
            ) {
                val total = msg.reactions.sumOf { it.count }
                Text(
                    msg.reactions.take(4).joinToString("") { it.emoji } + if (total > 1) " $total" else "",
                    Modifier.padding(horizontal = 7.dp, vertical = 2.dp), fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun Labels(msg: Msg) {
    @Composable
    fun label(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) =
        Row(Modifier.padding(horizontal = 6.dp, vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(14.dp), wa.dim)
            Spacer(Modifier.width(4.dp))
            Text(text, color = wa.dim, style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic)
        }
    if (msg.forwarded || msg.forwardedOften) label(Icons.AutoMirrored.Filled.Redo, Texts[if (msg.forwardedOften) "msg.frequently_forwarded" else "msg.forwarded"])
    if (msg.preserved) label(Icons.Outlined.Restore, tr("נמחקה ב-WhatsApp, נשמרה בארכיון", "Deleted in WhatsApp, kept in the archive"))
}

@Composable
private fun QuoteBox(msg: Msg, act: ChatActions) {
    val q = msg.quote ?: return
    val color = if (q.sender.isBlank()) MaterialTheme.colorScheme.primary else wa.names[Math.floorMod(q.sender.hashCode(), wa.names.size)]
    Row(
        Modifier.fillMaxWidth().padding(bottom = 3.dp).clip(RoundedCornerShape(8.dp)).background(wa.shade)
            .clickable(onClickLabel = Texts["msg.jump_to_original"]) { act.quote(msg) }.height(IntrinsicSize.Min),
    ) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(color))
        Column(Modifier.weight(1f).padding(8.dp, 5.dp)) {
            if (q.sender.isNotBlank()) Text(q.sender, color = color, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(q.text.ifBlank { Texts["msg.quoted_fallback"] }, color = wa.dim, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (q.hasThumb) AsyncImage(
            LocalContext.current.app.archive.thumbUrl(q.id ?: msg.id) + if (q.id == null) "?quoted=1" else "",
            null, Modifier.size(52.dp), contentScale = ContentScale.Crop,
        )
    }
}

/** A grey line in the middle: a day, or something that happened in the chat. */
@Composable
fun Notice(text: String, modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().padding(24.dp, 5.dp), Alignment.Center) {
    Surface(shape = RoundedCornerShape(9.dp), color = wa.chip, shadowElevation = if (wa.dark) 0.dp else 1.dp) {
        Text(text, Modifier.padding(12.dp, 5.dp), wa.dim, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
    }
}

// -- text with the time tucked into its last line --------------------------------------

@Composable
fun Stamp(msg: Msg, color: Color = wa.dim, modifier: Modifier = Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    if (msg.starred) {
        Icon(Icons.Filled.Star, Texts["msg.starred_icon"], Modifier.size(12.dp), color)
        Spacer(Modifier.width(3.dp))
    }
    Text((if (msg.edited) Texts["msg.edited"] + " " else "") + Texts.time(msg.ts), color = color, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1)
}

@Composable
fun DeletedText(msg: Msg) = WithStamp(msg) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Block, null, Modifier.size(17.dp), wa.dim)
        Spacer(Modifier.width(5.dp))
        Text(msg.deletedText, color = wa.dim, fontStyle = FontStyle.Italic, style = MaterialTheme.typography.bodyLarge)
    }
}

/** For content that is not text: the time goes after it, or below when there is no room. */
@Composable
fun WithStamp(msg: Msg, content: @Composable () -> Unit) = StampLayout(null, { Stamp(msg) }, content)

@Composable
fun TextBody(msg: Msg) {
    val text = msg.text
    val emoji = remember(text) { emojiOnly(text) }
    var open by rememberSaveable(msg.id) { mutableStateOf(false) }
    val link = wa.link
    val shade = wa.shade
    val styled = remember(text, link, shade) { styled(text, link, shade) }
    val holder = remember { arrayOfNulls<TextLayoutResult>(1) }
    val long = text.length > 900 || text.count { it == '\n' } > 24
    StampLayout(if (long && !open) null else holder, { Stamp(msg) }) {
        Column {
            Text(
                styled, style = if (emoji > 0) LocalTextStyle.current.merge(MaterialTheme.typography.displaySmall).copy(fontSize = (46 - 6 * emoji).sp, lineHeight = (54 - 6 * emoji).sp)
                else MaterialTheme.typography.bodyLarge.copy(lineHeight = 21.sp, letterSpacing = 0.sp, textAlign = TextAlign.Start),
                maxLines = if (long && !open) 16 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis, onTextLayout = { holder[0] = it },
            )
            if (long && !open) Text(
                Texts["msg.read_more"], Modifier.clickable { open = true }.padding(vertical = 6.dp), link,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

/** Places the time on the last line of the text when it fits there, as WhatsApp does. */
@Composable
private fun StampLayout(text: Array<TextLayoutResult?>?, stamp: @Composable () -> Unit, content: @Composable () -> Unit) =
    Layout({ Box { content() }; stamp() }, Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) { parts, c ->
        val gap = 8.dp.roundToPx()
        val time = parts[1].measure(c.copy(minWidth = 0, minHeight = 0))
        val body = parts[0].measure(c.copy(minWidth = 0, minHeight = 0))
        val layout = text?.get(0)
        val rtl = layoutDirection == LayoutDirection.Rtl
        var width = maxOf(body.width, c.minWidth)
        var height = body.height
        if (layout == null || layout.lineCount <= 1) {
            if (body.width + gap + time.width <= c.maxWidth) width = maxOf(width, body.width + gap + time.width)
            else height += time.height
        } else {
            val last = layout.lineCount - 1
            // Free space on the side where the time goes, which is the end of the bubble.
            val free = if (rtl) layout.getLineLeft(last).toInt() else layout.size.width - layout.getLineRight(last).toInt()
            val missing = gap + time.width - free - (width - body.width)
            if (missing > 0) {
                if (width + missing <= c.maxWidth) width += missing else height += time.height
            }
        }
        layout(width, maxOf(height, time.height)) {
            body.placeRelative(0, 0)
            time.placeRelative(width - time.width, maxOf(height, time.height) - time.height)
        }
    }

/** How many emoji the text is made of, when it is made of up to three and nothing else. */
private fun emojiOnly(text: String): Int {
    if (text.isEmpty() || text.length > 40) return 0
    val parts = BreakIterator.getCharacterInstance().apply { setText(text) }
    var count = 0
    var from = 0
    while (true) {
        val to = parts.next()
        if (to == BreakIterator.DONE) return count
        val cp = text.codePointAt(from)
        if (cp < 0x203C || !UCharacter.hasBinaryProperty(cp, UProperty.EMOJI) || ++count > 3) return 0
        from = to
    }
}

// -- WhatsApp's formatting and links ----------------------------------------------------

private val url = Regex("(?i)\\b(?:https?://|www\\.)[^\\s<>\"]*[^\\s<>\".,!?;:)'\\]]")
private val mail = Regex("(?i)\\b[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+\\b")
private val phone = Regex("(?<![\\d+/.=-])(?:\\+972|0)(?:[- ]?\\d){8,9}(?![\\d/.-])")
private val mention = Regex("@[\\p{L}\\p{N}+][\\p{L}\\p{N}_.'\"-]*")
private val marks = Regex(
    "```([\\s\\S]+?)```|`([^`\\n]+)`" +
        "|(?<![\\p{L}\\p{N}*])\\*(?=\\S)([^*\\n]+?)(?<=\\S)\\*(?![\\p{L}\\p{N}*])" +
        "|(?<![\\p{L}\\p{N}_])_(?=\\S)([^_\\n]+?)(?<=\\S)_(?![\\p{L}\\p{N}_])" +
        "|(?<![\\p{L}\\p{N}~])~(?=\\S)([^~\\n]+?)(?<=\\S)~(?![\\p{L}\\p{N}~])"
)

fun styled(text: String, link: Color, shade: Color): AnnotatedString = buildAnnotatedString { links(text, link, shade) }

/** Links first, so that an underscore or a star inside an address stays part of it. */
private fun AnnotatedString.Builder.links(text: String, link: Color, shade: Color) {
    val look = TextLinkStyles(SpanStyle(link))
    val found = (url.findAll(text).map { it to it.value.let { v -> if (v.startsWith("www", true)) "https://$v" else v } } +
        mail.findAll(text).map { it to "mailto:" + it.value } +
        phone.findAll(text).map { it to "tel:" + it.value.filter { c -> c.isDigit() || c == '+' } }).sortedBy { it.first.range.first }
    var at = 0
    for ((m, target) in found) {
        if (m.range.first < at) continue
        formatted(text.substring(at, m.range.first), link, shade)
        withLink(LinkAnnotation.Url(target, look)) { append(m.value) }
        at = m.range.last + 1
    }
    formatted(text.substring(at), link, shade)
}

private fun AnnotatedString.Builder.formatted(text: String, link: Color, shade: Color) {
    var at = 0
    for (m in marks.findAll(text)) {
        mentions(text.substring(at, m.range.first), link)
        val g = m.groupValues
        when {
            g[1].isNotEmpty() || g[2].isNotEmpty() ->
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = shade)) { append(g[1].ifEmpty { g[2] }) }
            g[3].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { formatted(g[3], link, shade) }
            g[4].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { formatted(g[4], link, shade) }
            else -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { formatted(g[5], link, shade) }
        }
        at = m.range.last + 1
    }
    mentions(text.substring(at), link)
}

private fun AnnotatedString.Builder.mentions(text: String, link: Color) {
    var at = 0
    for (m in mention.findAll(text)) {
        append(text, at, m.range.first)
        withStyle(SpanStyle(link)) { append(m.value) }
        at = m.range.last + 1
    }
    append(text, at, text.length)
}
