package com.hod.chatarchive

import android.content.Context
import android.content.res.Resources
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** The wording in the language of the app. Every text stands in the code in both languages. */
fun tr(he: String, en: String): String = if (Texts.hebrew) he else en

/** For a text that is stored now and shown later, maybe in the other language. [Texts.pick] reads it. */
fun both(he: String, en: String): String = "$he\n$en"

/** The server describes events with keys; he.json and en.json hold their translations. */
object Texts {
    private var strings = JSONObject()
    @Volatile var hebrew = true
        private set
    val locale: Locale get() = if (hebrew) Locale("he", "IL") else Locale.UK

    private val special = mapOf(
        "__YOU__" to "common.you", "__SOMEONE__" to "common.someone", "__A_CONTACT__" to "common.a_contact",
        "__THIS_CONTACT__" to "common.this_contact", "__A_PARTICIPANT__" to "common.a_participant",
    )

    private fun choices(context: Context) = context.getSharedPreferences("language", Context.MODE_PRIVATE)

    /** "he", "en", or empty to follow the phone. Kept apart from the account, so signing out does not reset it. */
    fun choice(context: Context): String = choices(context).getString("language", "")!!
    fun choose(context: Context, language: String) {
        choices(context).edit().putString("language", language).apply()
        init(context)
    }

    fun init(context: Context) {
        val language = choice(context).ifEmpty { Resources.getSystem().configuration.locales[0].language }
        hebrew = Locale(language).language == Locale("he").language
        strings = JSONObject(context.assets.open(if (hebrew) "he.json" else "en.json").use { it.readBytes().decodeToString() })
    }

    private fun find(key: String): String? {
        var at: Any? = strings
        for (part in key.split('.')) at = (at as? JSONObject)?.opt(part) ?: return null
        return at as? String
    }

    operator fun get(key: String): String = find(key) ?: key

    fun event(event: JSONObject?, fallback: String): String {
        val key = event?.optString("key").orEmpty()
        val params = event?.optJSONObject("params") ?: JSONObject()
        val text = (if (params.optBoolean("plural")) find(key + if (params.optInt("count") == 1) "_one" else "_other") else null)
            ?: find(key) ?: return fallback
        return Regex("\\{(\\w+)\\}").replace(text) { m ->
            val value = params.opt(m.groupValues[1])?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()
            special[value]?.let(::get) ?: value
        }
    }

    fun pick(stored: String): String = stored.split('\n').let { if (hebrew || it.size < 2) it[0] else it[1] }

    fun deleted(mine: Boolean, raw: String) = get(
        when {
            raw == "This message was deleted by an admin" -> "msg.deleted_admin"
            mine -> "msg.deleted_you"
            else -> "msg.deleted_other"
        }
    )

    fun person(name: String) = when (name) {
        "You" -> get("common.you")
        "Unknown" -> get("common.unknown")
        else -> name
    }

    fun kind(type: String): String = when (type) {
        "image" -> get("media.photo")
        "video" -> get("media.video")
        "video_note" -> get("msg.video_msg")
        "voice" -> get("media.voice_message")
        "audio" -> get("media.audio")
        "vcard" -> get("media.contact")
        "view_once" -> get("msg.view_once")
        "call" -> tr("שיחה", "Call")
        "gif", "sticker", "document", "link", "location", "live_location", "poll" -> get("media.$type")
        else -> tr("הודעה", "Message")
    }

    /** The server writes the kind of a quoted message in English, after an icon. */
    fun quoted(text: String): String {
        val kind = mapOf(
            "GIF" to "gif", "Photo" to "image", "Audio" to "audio", "Voice message" to "voice", "Video" to "video",
            "Location" to "location", "Live location" to "live_location", "Sticker" to "sticker", "Poll" to "poll",
            "Document" to "document", "Contact" to "vcard", "Message" to "message",
        )
        val words = text.trim().dropWhile { !it.isLetterOrDigit() }
        val known = kind[words] ?: return text
        // A person's own "Photo" without the icon stays as it was written.
        return if (words == text.trim() && known !in setOf("sticker", "poll", "message")) text else kind(known)
    }

    fun mentions(text: String, people: JSONObject?): String {
        if (people == null || people.length() == 0 || '@' !in text) return text
        return Regex("@(\\w+)").replace(text) { m ->
            people.optJSONObject(m.groupValues[1])?.optString("name")?.takeIf { it.isNotEmpty() }?.let { "@$it" } ?: m.value
        }
    }

    /** For one-line previews, without the signs that mark bold and the like. */
    fun unmarked(text: String): String =
        Regex("(?<![\\p{L}\\p{N}])([*_~]|```)(?=\\S)(.+?)(?<=\\S)\\1(?![\\p{L}\\p{N}])").replace(text) { unmarked(it.groupValues[2]) }

    // -- time -----------------------------------------------------------------------

    private fun format(pattern: String, ts: Long) = SimpleDateFormat(pattern, locale).format(Date(ts))
    fun time(ts: Long): String = format("HH:mm", ts)
    fun full(ts: Long): String = format(tr("EEEE, d בMMMM yyyy, HH:mm:ss", "EEEE, d MMMM yyyy, HH:mm:ss"), ts)
    fun monthYear(ts: Long): String = format("LLLL yyyy", ts)

    fun daysAgo(ts: Long): Int {
        fun midnight(t: Long) = Calendar.getInstance().apply {
            timeInMillis = t
            set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return Math.round((midnight(System.currentTimeMillis()) - midnight(ts)) / 86_400_000.0).toInt()
    }

    fun day(ts: Long): String = when (val days = daysAgo(ts)) {
        0 -> tr("היום", "Today")
        1 -> tr("אתמול", "Yesterday")
        in 2..6 -> format("EEEE", ts)
        else -> format(tr("d בMMMM yyyy", "d MMMM yyyy"), ts)
    }

    fun short(ts: Long): String = when (daysAgo(ts)) {
        0 -> time(ts)
        1 -> tr("אתמול", "Yesterday")
        in 2..6 -> format("EEEE", ts)
        else -> format(tr("d.M.yyyy", "dd/MM/yyyy"), ts)
    }

    /** In the language of the app, also on a phone set to another one. */
    fun ago(ts: Long): String {
        val minutes = (System.currentTimeMillis() - ts) / 60_000
        val f = RelativeDateTimeFormatter.getInstance(ULocale.forLocale(locale))
        fun past(n: Long, unit: RelativeDateTimeFormatter.RelativeUnit) =
            f.format(n.toDouble(), RelativeDateTimeFormatter.Direction.LAST, unit)
        return when {
            minutes < 1 -> tr("עכשיו", "just now")
            minutes < 60 -> past(minutes, RelativeDateTimeFormatter.RelativeUnit.MINUTES)
            minutes < 24 * 60 -> past(minutes / 60, RelativeDateTimeFormatter.RelativeUnit.HOURS)
            else -> past(minutes / (24 * 60), RelativeDateTimeFormatter.RelativeUnit.DAYS)
        }
    }

    fun length(seconds: Int): String =
        if (seconds >= 3600) "%d:%02d:%02d".format(Locale.US, seconds / 3600, seconds / 60 % 60, seconds % 60)
        else "%d:%02d".format(Locale.US, seconds / 60, seconds % 60)
}
