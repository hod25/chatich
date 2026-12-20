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
import kotlin.concurrent.thread

/** The server is rewriting the archive right now, or holds none yet. */
class ArchiveBusy : IOException()
class ArchiveEmpty : IOException()

/** Read access to the archive on the server, with a copy on the phone of what was seen last. */
class Archive(context: Context) {
    private val context = context.applicationContext
    private val prefs = Prefs(context)
    val offline by lazy { Offline(this.context) }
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

    /** The phone's own copy in WhatsApp's folder when it still holds the file, which also works without the server. */
    fun mediaUrl(archivePath: String): String = local(archivePath) ?: serverUrl(archivePath)

    private fun local(archivePath: String): String? = if (prefs.keepOffline) offline.local(archivePath) else null

    private fun serverUrl(archivePath: String): String =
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

    suspend fun chats(): List<Chat> = io { chatsNow() }

    fun chatsNow(): List<Chat> {
        val text = fetch(url("/api/chats"))
        return JSONArray(text).objects().map(::Chat).also { save("chats", text) }
    }

    /** Messages from the copy on the phone when it is complete, else from the server, and the copy when there is none. */
    private suspend fun <T> kept(chat: Chat, fromPhone: Offline.() -> T, remote: suspend () -> T): T {
        val on = prefs.keepOffline && !chat.locked
        if (on && io { offline.ready(chat) }) return io { offline.fromPhone() }
        return try {
            remote()
        } catch (e: IOException) {
            if (on && io { offline.has(chat) }) io { offline.fromPhone() } else throw e
        }
    }

    /** All chats are on the phone as in the last backup. */
    private val allKept get() = prefs.keepOffline && prefs.offlineVersion == prefs.lastSuccess && prefs.lastSuccess > 0

    /** A large page of a chat, oldest first, with where its files are in WhatsApp's folder. */
    fun copyPage(chat: Chat, after: Long, limit: Int): Pair<List<JSONObject>, JSONObject> {
        val page = JSONObject(fetch(url("/api/offline/messages", "chat_id" to chat.id, "chat_type" to chat.type, "after" to after, "limit" to limit)))
        return page.getJSONArray("messages").objects() to page.getJSONObject("files")
    }

    // -- messages, always newest first --------------------------------------------

    suspend fun cachedMessages(chat: Chat): List<Msg>? = io {
        if (prefs.keepOffline && offline.has(chat)) offline.latest(chat, PAGE)
        else load("m:${chat.key}")?.let { JSONArray(it).objects().map(::Msg).newestFirst() }
    }

    suspend fun latest(chat: Chat): List<Msg> = kept(chat, { latest(chat, PAGE) }) { fromServer(chat) }

    private suspend fun fromServer(chat: Chat): List<Msg> = io {
        val text = fetch(url("/api/messages", "chat_id" to chat.id, "chat_type" to chat.type, "limit" to PAGE, "before" to END_OF_TIME))
        // Someone can open a locked chat only after unlocking it, so it leaves no copy here.
        if (!chat.locked) save("m:${chat.key}", text)
        JSONArray(text).objects().map(::Msg).newestFirst()
    }

    /** Saves the newest page of a chat, unless this was done since the last backup. */
    suspend fun keep(chat: Chat) {
        // Until the full copy has this chat, the newest page is kept as before.
        if (prefs.keepOffline && io { offline.has(chat) }) return
        val saved = withContext(Dispatchers.IO) { File(cacheDir, hash("m:${chat.key}")).lastModified() }
        if (saved < prefs.lastSuccess || saved == 0L) latest(chat)
    }

    /** Inclusive, because several messages can share a millisecond; the caller drops what it has. */
    suspend fun older(chat: Chat, than: Long): List<Msg> = kept(chat, { older(chat, than, PAGE) }) { page(chat, "before", than) }
    suspend fun newer(chat: Chat, than: Long): List<Msg> = kept(chat, { newer(chat, than, PAGE) }) { page(chat, "after", than) }

    private suspend fun page(chat: Chat, side: String, ts: Long) = array(
        url("/api/messages", "chat_id" to chat.id, "chat_type" to chat.type, "limit" to PAGE, side to ts, "inclusive" to 1)
    ).map(::Msg).newestFirst()

    suspend fun around(chat: Chat, ts: Long): List<Msg> = kept(chat, { around(chat, ts, PAGE) }) {
        array(url("/api/messages/at", "chat_id" to chat.id, "chat_type" to chat.type, "ts" to ts, "limit" to PAGE)).map(::Msg).newestFirst()
    }

    // -- everything else ----------------------------------------------------------

    suspend fun search(text: String, chat: Chat? = null): List<Msg> {
        val onPhone = suspend {
            val chats = cachedChats().orEmpty().associateBy { it.key }
            io { offline.search(text, chats, chat, if (chat == null) 100 else 500) }
        }
        if (allKept && (chat == null || !chat.locked)) return onPhone()
        return try {
            obj(url("/api/search", "q" to text, "chat_id" to chat?.id, "chat_type" to chat?.type))
                .getJSONArray("results").objects().map(::Msg).newestFirst()
        } catch (e: IOException) {
            if (prefs.keepOffline && chat?.locked != true) onPhone() else throw e
        }
    }

    /** Indexed and total messages, and whether indexing is going on. Starts it if the index is incomplete. */
    suspend fun prepareSearch(): Triple<Long, Long, Boolean> = io {
        if (allKept) return@io Triple(0L, 0L, false)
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

    // The server's lists come first here, as it knows more about them; the copy is for when it cannot be reached.

    suspend fun media(chat: Chat, types: String, before: Msg? = null): List<Msg> = fallback(chat, { media(chat, types.split(','), before, 60) }) {
        array(url("/api/media", "chat_id" to chat.id, "chat_type" to chat.type, "types" to types, "before" to before?.ts, "before_id" to before?.id)).map(::Msg)
    }

    suspend fun documents(chat: Chat): List<Msg> = fallback(chat, { media(chat, listOf("document"), null, 1000) }) {
        array(url("/api/media/documents", "chat_id" to chat.id, "chat_type" to chat.type)).map(::Msg)
    }

    suspend fun links(chat: Chat, before: Msg? = null): List<Msg> = fallback(chat, { links(chat, before, 60) }) {
        array(url("/api/media/links", "chat_id" to chat.id, "chat_type" to chat.type, "before" to before?.ts, "before_id" to before?.id)).map(::Msg)
    }

    private suspend fun <T> fallback(chat: Chat, fromPhone: Offline.() -> T, remote: suspend () -> T): T = try {
        remote()
    } catch (e: IOException) {
        if (prefs.keepOffline && io { offline.has(chat) }) io { offline.fromPhone() } else throw e
    }

    suspend fun calls(): List<JSONObject> = obj(url("/api/calls")).getJSONArray("calls").objects()
    suspend fun starred(offset: Int): Pair<List<JSONObject>, Boolean> =
        obj(url("/api/starred", "offset" to offset)).let { it.getJSONArray("messages").objects() to it.optBoolean("has_more") }

    /** Downloads a file for another app to open. The folder is emptied when the app starts. */
    suspend fun download(context: Context, archivePath: String, name: String): File = io {
        val dir = File(context.cacheDir, "shared/" + hash(archivePath).take(16)).apply { mkdirs() }
        val file = File(dir, name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").take(120).ifBlank { "file" })
        if (file.length() > 0) return@io file
        val part = File(dir, "part")
        val phone = local(archivePath)?.let { uri -> runCatching { context.contentResolver.openInputStream(Uri.parse(uri)) }.getOrNull() }
        if (phone != null) phone.use { input -> part.outputStream().use { input.copyTo(it) } }
        else http.newCall(Request.Builder().url(serverUrl(archivePath)).build()).execute().use { r ->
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
        // Waits for a running copy to stop, which can take a moment, so not on the screen's thread.
        thread(name = "forget") {
            Keeper.stop()
            offline.forget(context)
        }
    }

    companion object {
        const val PAGE = 80
        /** Asking for "the latest" gets the server's quick copy, which lacks picture sizes, lengths and places. */
        const val END_OF_TIME = 4_102_444_800_000
    }
}

fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }
