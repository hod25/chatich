package com.hod.chatarchive

import org.json.JSONObject

private fun JSONObject.str(name: String): String = if (isNull(name)) "" else optString(name)
private fun JSONObject.flag(name: String): Boolean = when (val v = opt(name)) {
    is Boolean -> v
    is Number -> v.toInt() != 0
    else -> false
}

class Chat(json: JSONObject) {
    val id: String = json.str("id")
    val type: String = json.str("type")
    val name: String = json.str("display_name").ifBlank { json.str("phone_number").let { if (it.isEmpty()) tr("לא ידוע", "Unknown") else "+$it" } }
        .let { if (it.startsWith("+")) "\u200E$it" else it }
    val ts = json.optLong("newest_ts")
    val unread = json.optInt("unread_count")
    val pinnedAt = if (json.flag("is_pinned")) maxOf(1, json.optLong("pinned_time")) else 0
    val archived = json.flag("is_archived")
    val locked = json.flag("is_locked")
    val hasAvatar = json.flag("has_avatar")
    val community: String = json.str("community_name")
    val phone: String = json.str("phone_number")
    val isGroup get() = type == "group"
    val key get() = "$type:$id"
    val preview: Preview = Preview.of(json)
}

/** The second line in the chat list. */
class Preview(val mine: Boolean, val type: String, val text: String) {
    companion object {
        fun of(j: JSONObject): Preview {
            val type = if (j.flag("is_view_once")) "view_once" else j.str("last_msg_type")
            val mine = j.flag("last_msg_from_me")
            val raw = Texts.mentions(j.str("last_msg_preview"), j.optJSONObject("last_msg_mentions"))
            val text = when (type) {
                "text", "link" -> Texts.unmarked(raw)
                "service" -> Texts.event(j.optJSONObject("last_msg_system_event"), raw)
                "deleted" -> Texts.deleted(mine, raw)
                "poll" -> raw.ifBlank { Texts["msg.poll"] }
                else -> Texts.kind(type)
            }
            return Preview(mine && type != "service" && type != "deleted", type, text.replace('\n', ' ').trim())
        }
    }
}

class Quote(val sender: String, val text: String, val ts: Long, val id: String?, val hasThumb: Boolean)
class Reaction(val emoji: String, val count: Int)
class PollOption(val name: String, val votes: Int)

class Msg(val json: JSONObject) {
    val id: String = json.str("msg_id")
    val chatId: String = json.str("chat_id")
    val chatType: String = json.str("chat_type")
    val mine = json.flag("from_me")
    val ts = json.optLong("timestamp_ms")
    val type: String = json.str("media_type").ifEmpty { "text" }
    val sender: String = Texts.person(json.str("sender"))
    val rawText: String = json.str("text_body")
    val text: String = Texts.mentions(rawText, json.optJSONObject("mentions"))
    val path: String? = json.str("archive_path").ifEmpty { null }
    val hasThumb = json.flag("has_thumbnail")
    val width = json.optInt("media_width")
    val height = json.optInt("media_height")
    val size = json.optLong("media_size")
    val seconds = json.optInt("media_duration")
    val name: String = json.str("media_name")
    /** The name to show: numbers and Latin letters before the ending stay in their order inside Hebrew. */
    val shownName: String get() = Regex("[0-9A-Za-z][0-9A-Za-z _().-]*\\.\\w+$").replace(name) { "\u200E" + it.value }
    val voice = json.flag("is_voice_note")
    val videoNote = json.flag("is_video_note")
    val viewOnce = json.flag("is_view_once")
    val starred = json.flag("is_starred")
    val edited = json.flag("is_edited")
    val forwarded = json.flag("is_forwarded")
    val forwardedOften = json.flag("is_frequently_forwarded")
    /** Deleted in WhatsApp, and kept by the archive from an earlier backup. */
    val preserved = json.flag("is_preserved")
    val linkTitle: String = json.str("link_title")
    val linkDescription: String = json.str("link_desc")
    val linkUrl: String = json.str("link_url")
    val place: String = json.str("location_name")
    val address: String = json.str("location_address")
    val latitude: Double? = if (json.isNull("latitude")) null else json.optDouble("latitude")
    val longitude: Double? = if (json.isNull("longitude")) null else json.optDouble("longitude")
    val call: JSONObject? = json.optJSONObject("call")
    val centered get() = type == "service"
    val visual get() = type == "image" || type == "video" || type == "gif"

    val waveform: List<Int> by lazy {
        json.optJSONArray("waveform")?.let { a -> List(a.length()) { a.optInt(it) } }.orEmpty()
    }
    val quote: Quote? by lazy {
        val text = json.str("quoted_text")
        val who = json.str("quoted_sender")
        if (text.isEmpty() && who.isEmpty()) null
        else Quote(
            Texts.person(who), Texts.unmarked(Texts.quoted(text)), json.optLong("quoted_ts"),
            json.str("quoted_msg_id").ifEmpty { null }, json.flag("quoted_has_thumb"),
        )
    }
    val reactions: List<Reaction> by lazy {
        json.str("reactions").split(',').map { it.trim() }.filter { it.isNotEmpty() }
            .groupingBy { it }.eachCount().map { Reaction(it.key, it.value) }.sortedByDescending { it.count }
    }
    val poll: List<PollOption> by lazy {
        json.optJSONObject("poll")?.optJSONArray("options")?.objects()
            ?.map { PollOption(it.str("name"), it.optInt("vote_count")) }.orEmpty()
    }
    val systemText: String by lazy { Texts.event(json.optJSONObject("system_event"), text) }
    val deletedText: String get() = Texts.deleted(mine, rawText)

    /** Something for the list of results, whatever the message is. */
    val summary: String
        get() = when {
            type == "service" -> systemText
            type == "deleted" -> deletedText
            text.isNotBlank() -> text
            type == "document" && name.isNotBlank() -> shownName
            else -> Texts.kind(if (voice) "voice" else type)
        }
}

fun List<Msg>.newestFirst(): List<Msg> =
    distinctBy { it.id }.sortedWith(compareByDescending<Msg> { it.ts }.thenByDescending { it.id.toLongOrNull() ?: 0 })
