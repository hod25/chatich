package com.hod.chatarchive

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/** The server answered, but not with success. [code] is its machine-readable reason. */
class ApiException(val status: Int, val code: String) : IOException("$status $code")
class Cancelled : IOException()
class FileChanged : IOException()

class Api(private val server: String, private val token: String?, private val pin: String = "") {
    constructor(prefs: Prefs) : this(prefs.server, prefs.token, prefs.pin)


    fun login(username: String, password: String, device: String): String =
        json("POST", "login", JSONObject().put("username", username).put("password", password).put("device", device))
            .getString("token")

    /** The token and the user name. */
    fun pair(code: String, device: String): Pair<String, String> =
        json("POST", "pair", JSONObject().put("code", code).put("device", device)).let { it.getString("token") to it.getString("username") }

    fun logout() { json("POST", "logout") }
    fun status(): JSONObject = json("GET", "status")
    fun setKey(key: String) { json("PUT", "key", JSONObject().put("key", key)) }
    fun finish() { json("POST", "finish") }
    fun webSession(): JSONObject = json("POST", "web-session")

    class Version(val id: String, val size: Long, val mtime: Long)
    class Stored(val path: String, val size: Long)

    fun versions(): List<Version> = json("GET", "restore").getJSONArray("versions").let { a ->
        List(a.length()) { i -> a.getJSONObject(i).let { Version(it.getString("id"), it.getLong("size"), it.getLong("mtime_ms")) } }
    }

    fun restoreFiles(version: String): List<Stored> = json("GET", "restore/files?version=${encode(version)}").getJSONArray("files").let { a ->
        List(a.length()) { i -> a.getJSONObject(i).let { Stored(it.getString("path"), it.getLong("size")) } }
    }

    fun restoredDates(files: List<JSONObject>) { json("POST", "restore/dates", JSONObject().put("files", JSONArray(files))) }

    fun showKey(password: String, version: String): String =
        json("POST", "key/show", JSONObject().put("password", password).put("version", version)).getString("key")

    fun download(path: String, version: String, to: OutputStream, cancelled: () -> Boolean, got: (Int) -> Unit) {
        val c = open("GET", "restore/file?version=${encode(version)}&path=${encode(path)}")
        try {
            if (c.responseCode != 200) read(c)
            c.inputStream.use { body ->
                val buf = ByteArray(128 * 1024)
                while (true) {
                    if (cancelled()) throw Cancelled()
                    val n = body.read(buf)
                    if (n < 0) break
                    to.write(buf, 0, n)
                    got(n)
                }
            }
        } catch (e: IOException) {
            c.disconnect()
            throw e
        }
    }

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    /** The paths the server wants, and the paths it has no way to store. */
    fun missing(files: List<JSONObject>): Pair<List<String>, List<String>> {
        val res = json("POST", "missing", JSONObject().put("files", JSONArray(files)))
        fun list(name: String) = res.getJSONArray(name).let { a -> List(a.length()) { a.getString(it) } }
        return list("missing") to list("rejected")
    }

    fun upload(
        path: String, size: Long, mtimeMs: Long, sha256: String, body: InputStream,
        cancelled: () -> Boolean, sent: (Int) -> Unit,
    ) {
        val c = open("PUT", "file?path=" + encode(path))
        c.setRequestProperty("X-Mtime-Ms", mtimeMs.toString())
        c.setRequestProperty("X-Sha256", sha256)
        c.doOutput = true
        c.setFixedLengthStreamingMode(size)
        try {
            val out = c.outputStream
            val buf = ByteArray(128 * 1024)
            var left = size
            while (left > 0) {
                if (cancelled()) throw Cancelled()
                val n = body.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                if (n < 0) throw FileChanged()
                out.write(buf, 0, n)
                left -= n
                sent(n)
            }
            out.close()
            read(c)
        } catch (e: IOException) {
            c.disconnect() // a half-sent request cannot be reused
            throw e
        }
    }

    private fun json(method: String, path: String, body: JSONObject? = null): JSONObject {
        val c = open(method, path)
        if (body != null) {
            val bytes = body.toString().toByteArray()
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setFixedLengthStreamingMode(bytes.size)
            c.outputStream.use { it.write(bytes) }
        }
        return read(c)
    }

    private fun open(method: String, path: String): HttpURLConnection {
        val c = URL("$server/server/api/$path").openConnection() as HttpURLConnection
        Pinned.of(pin)?.let {
            (c as HttpsURLConnection).sslSocketFactory = it.sockets
            c.hostnameVerifier = it.names
        }
        c.requestMethod = method
        c.connectTimeout = 15_000
        c.readTimeout = 120_000
        c.instanceFollowRedirects = false // never carry the token to another address
        if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    private fun read(c: HttpURLConnection): JSONObject {
        val status = c.responseCode
        val text = (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
        val json = runCatching { JSONObject(text) }.getOrNull()
        if (status !in 200..299 || json == null) throw ApiException(status, json?.optString("error").orEmpty())
        return json
    }

    companion object {
        /** The address in the form the app uses, or null if it is unusable or would send data unencrypted. */
        fun normalize(input: String): String? {
            val text = input.trim().trimEnd('/').let { if ("://" in it) it else "https://$it" }
            val uri = runCatching { URI(text) }.getOrNull() ?: return null
            val host = uri.host?.lowercase() ?: return null
            if (!uri.path.isNullOrEmpty() || uri.query != null || uri.fragment != null || uri.userInfo != null) return null
            val local = host == "127.0.0.1" || host == "localhost"
            if (uri.scheme != "https" && !(uri.scheme == "http" && local)) return null
            return uri.scheme + "://" + host + if (uri.port >= 0) ":${uri.port}" else ""
        }
    }
}
