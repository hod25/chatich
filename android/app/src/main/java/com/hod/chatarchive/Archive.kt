package com.hod.chatarchive

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** The server is rewriting the archive right now, or holds none yet. */
class ArchiveBusy : IOException()
class ArchiveEmpty : IOException()

/** Read access to the archive on the server, with a copy on the phone of what was seen last. */
class Archive(context: Context) {
    private val prefs = Prefs(context)
    private val cacheDir = File(context.noBackupFilesDir, "chats")
    @Volatile private var cookie: String? = null
    @Volatile private var indexedFor = -1L

    private val plain = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .addInterceptor(Interceptor(::signedIn)).build()
    @Volatile private var pinned: Pair<Pinned, OkHttpClient>? = null

    val http: OkHttpClient get() {
        val pin = Pinned.of(prefs.pin) ?: return plain
        pinned?.let { (p, client) -> if (p === pin) return client }
        return plain.newBuilder().sslSocketFactory(pin.sockets, pin).hostnameVerifier(pin.names).build().also { pinned = pin to it }
    }

    private val base: HttpUrl? get() = runCatching { prefs.server.toHttpUrl() }.getOrNull()

    /** Adds the session, only for the server itself, and renews it once when it has expired. */
    private fun signedIn(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val server = base ?: throw IOException("no server")
        val url = request.url
        if (url.scheme != server.scheme || url.host != server.host || url.port != server.port) throw IOException("other host")
        val used = session(null)
        val response = chain.proceed(request.newBuilder().header("Cookie", used).build())
        if (response.code != 401) return response
        response.close()
        return chain.proceed(request.newBuilder().header("Cookie", session(used)).build())
    }

    @Synchronized
    private fun session(expired: String?): String {
        cookie?.let { if (it != expired) return it }
        if (!prefs.signedIn) throw ApiException(401, "unauthorized")
        val s = Api(prefs).webSession()
        return "${s.getString("cookie")}=${s.getString("value")}".also { cookie = it }
    }

    fun url(path: String, vararg query: Pair<String, Any?>): String =
        (prefs.server + path).toHttpUrl().newBuilder().apply {
            for ((k, v) in query) if (v != null) addQueryParameter(k, v.toString())
        }.build().toString()

    fun mediaUrl(archivePath: String): String =
        prefs.server + "/media/" + archivePath.replace('\\', '/').split('/').joinToString("/") { Uri.encode(it) }

    fun thumbUrl(id: String): String = prefs.server + "/api/thumbnail/" + Uri.encode(id)
    fun avatarUrl(chat: Chat): String = url("/api/chat-avatar", "chat_id" to chat.id, "chat_type" to chat.type)

    private fun fetch(url: String, post: Boolean = false): String {
        val request = Request.Builder().url(url)
        if (post) request.post(ByteArray(0).toRequestBody()).header("Origin", prefs.server)
        http.newCall(request.build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (r.isSuccessful) return text
            val code = runCatching { JSONObject(text).optString("error") }.getOrDefault("")
            throw when (code) {
                "archiving" -> ArchiveBusy()
                "no_backup" -> ArchiveEmpty()
                else -> ApiException(r.code, code)
            }
        }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
    private suspend fun array(url: String) = io { JSONArray(fetch(url)).objects() }
    private suspend fun obj(url: String) = io { JSONObject(fetch(url)) }

    // -- chats --------------------------------------------------------------------

    suspend fun cachedChats(): List<Chat>? = io { load("chats")?.let { JSONArray(it).objects().map(::Chat) } }

    suspend fun chats(): List<Chat> = io {
        val text = fetch(url("/api/chats"))
        JSONArray(text).objects().map(::Chat).also { save("chats", text) }
    }

    // -- messages, always newest first --------------------------------------------

    suspend fun cachedMessages(chat: Chat): List<Msg>? =
        io { load("m:${chat.key}")?.let { JSONArray(it).objects().map(::Msg).newestFirst() } }

    suspend fun latest(chat: Chat): List<Msg> = io {
        val text = fetch(url("/api/messages", "chat_id" to chat.id, "chat_type" to chat.type, "limit" to PAGE, "before" to END_OF_TIME))
        // Someone can open a locked chat only after unlocking it, so it leaves no copy here.
        if (!chat.locked) save("m:${chat.key}", text)
        JSONArray(text).objects().map(::Msg).newestFirst()
    }

    /** Saves the newest page of a chat, unless this was done since the last backup. */
    suspend fun keep(chat: Chat) {
        val saved = withContext(Dispatchers.IO) { File(cacheDir, hash("m:${chat.key}")).lastModified() }
        if (saved < prefs.lastSuccess || saved == 0L) latest(chat)
    }

    /** Inclusive, because several messages can share a millisecond; the caller drops what it has. */
    suspend fun older(chat: Chat, than: Long): List<Msg> = page(chat, "before", than)
    suspend fun newer(chat: Chat, than: Long): List<Msg> = page(chat, "after", than)

    private suspend fun page(chat: Chat, side: String, ts: Long) = array(
        url("/api/messages", "chat_id" to chat.id, "chat_type" to chat.type, "limit" to PAGE, side to ts, "inclusive" to 1)
    ).map(::Msg).newestFirst()

    suspend fun around(chat: Chat, ts: Long): List<Msg> = array(
        url("/api/messages/at", "chat_id" to chat.id, "chat_type" to chat.type, "ts" to ts, "limit" to PAGE)
    ).map(::Msg).newestFirst()

    // -- everything else ----------------------------------------------------------

    suspend fun search(text: String, chat: Chat? = null): List<Msg> = obj(
        url("/api/search", "q" to text, "chat_id" to chat?.id, "chat_type" to chat?.type)
    ).getJSONArray("results").objects().map(::Msg).newestFirst()

    /** Indexed and total messages, and whether indexing is going on. Starts it if the index is incomplete. */
    suspend fun prepareSearch(): Triple<Long, Long, Boolean> = io {
        val p = JSONObject(fetch(url("/api/index/progress")))
        if (p.optBoolean("running")) return@io Triple(p.optLong("indexed_msgs"), p.optLong("total_msgs"), true)
        // Once for every backup: some chats hold nothing to index, so the counts never quite match.
        val version = prefs.lastSuccess
        if (indexedFor == version) return@io Triple(0, 0, false)
        val known = load("chats")?.let { JSONArray(it).length() } ?: 0
        val indexed = JSONObject(fetch(url("/api/index-status"))).optInt("indexed")
        val start = indexed < known && JSONObject(fetch(url("/api/index/all"), post = true)).optBoolean("ok")
        indexedFor = version
        Triple(0, 0, start)
    }

    suspend fun info(chat: Chat): JSONObject = obj(url("/api/chat-info", "chat_id" to chat.id, "chat_type" to chat.type))

    suspend fun media(chat: Chat, types: String, before: Msg? = null): List<Msg> = array(
        url("/api/media", "chat_id" to chat.id, "chat_type" to chat.type, "types" to types, "before" to before?.ts, "before_id" to before?.id)
    ).map(::Msg)

    suspend fun documents(chat: Chat): List<Msg> =
        array(url("/api/media/documents", "chat_id" to chat.id, "chat_type" to chat.type)).map(::Msg)

    suspend fun links(chat: Chat, before: Msg? = null): List<Msg> = array(
        url("/api/media/links", "chat_id" to chat.id, "chat_type" to chat.type, "before" to before?.ts, "before_id" to before?.id)
    ).map(::Msg)

    suspend fun calls(): List<JSONObject> = obj(url("/api/calls")).getJSONArray("calls").objects()
    suspend fun starred(offset: Int): Pair<List<JSONObject>, Boolean> =
        obj(url("/api/starred", "offset" to offset)).let { it.getJSONArray("messages").objects() to it.optBoolean("has_more") }

    /** Downloads a file for another app to open. The folder is emptied when the app starts. */
    suspend fun download(context: Context, archivePath: String, name: String): File = io {
        val dir = File(context.cacheDir, "shared/" + hash(archivePath).take(16)).apply { mkdirs() }
        val file = File(dir, name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").take(120).ifBlank { "file" })
        if (file.length() > 0) return@io file
        val part = File(dir, "part")
        http.newCall(Request.Builder().url(mediaUrl(archivePath)).build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiException(r.code, "")
            part.outputStream().use { out -> r.body!!.byteStream().copyTo(out) }
        }
        if (!part.renameTo(file)) throw IOException("rename")
        file
    }

    // -- the copy on the phone ----------------------------------------------------

    private fun hash(key: String) =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun load(key: String): String? = runCatching { File(cacheDir, hash(key)).readText() }.getOrNull()

    private fun save(key: String, text: String) = runCatching {
        cacheDir.mkdirs()
        val part = File.createTempFile("part", null, cacheDir)
        part.writeText(text)
        part.renameTo(File(cacheDir, hash(key)))
    }

    fun signOut() {
        cookie = null
        indexedFor = -1
        cacheDir.deleteRecursively()
    }

    companion object {
        const val PAGE = 80
        /** Asking for "the latest" gets the server's quick copy, which lacks picture sizes, lengths and places. */
        const val END_OF_TIME = 4_102_444_800_000
    }
}

fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }
