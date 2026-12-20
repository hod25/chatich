package com.hod.chatarchive

import android.content.Context
import android.content.SharedPreferences

class Prefs(context: Context) {
    private val p: SharedPreferences =
        context.applicationContext.getSharedPreferences("state", Context.MODE_PRIVATE)

    val server: String get() = p.getString("server", "")!!
    /** Fingerprint of the server's own certificate; empty when it has an ordinary one. */
    val pin: String get() = p.getString("pin", "")!!
    val username: String get() = p.getString("username", "")!!
    val token: String? get() = p.getString("token", null)?.let { SecretStore.decrypt(it) }
    val signedIn: Boolean get() = token != null

    fun signIn(server: String, pin: String, username: String, token: String) = p.edit().clear()
        .putString("server", server).putString("pin", pin).putString("username", username)
        .putString("token", SecretStore.encrypt(token)).apply()

    /** Keeps the address and name, so signing in again only needs the password. */
    fun signOut() {
        val (s, f, u) = Triple(server, pin, username)
        p.edit().clear().putString("server", s).putString("pin", f).putString("username", u).apply()
    }

    var hasKey: Boolean
        get() = p.getBoolean("has_key", false)
        set(v) = p.edit().putBoolean("has_key", v).apply()

    /** Files reached the server but it was not told to process them yet. Survives a stopped run. */
    var needsFinish: Boolean
        get() = p.getBoolean("needs_finish", false)
        set(v) = p.edit().putBoolean("needs_finish", v).apply()

    /** Files left out of the last backup because the server cannot store their names. */
    var skipped: Int
        get() = p.getInt("skipped", 0)
        set(v) = p.edit().putInt("skipped", v).apply()

    var lastSuccess: Long
        get() = p.getLong("last_success", 0)
        set(v) = p.edit().putLong("last_success", v).apply()

    var lastError: String?
        get() = p.getString("last_error", null)
        set(v) = p.edit().putString("last_error", v).apply()

    /** How processing the last backup failed on the server. */
    var serverProblem: String?
        get() = p.getString("server_problem", null)
        set(v) = p.edit().putString("server_problem", v).apply()

    /** Ask for the fingerprint or the phone's code before showing anything. */
    var appLock: Boolean
        get() = p.getBoolean("app_lock", false)
        set(v) = p.edit().putBoolean("app_lock", v).apply()

    /** The battery suggestion was answered, so it is not shown among the setup steps again. */
    var batteryAsked: Boolean
        get() = p.getBoolean("battery_asked", false)
        set(v) = p.edit().putBoolean("battery_asked", v).apply()

    /** Keep all chats on the phone too, to read them without the server. */
    var keepOffline: Boolean
        get() = p.getBoolean("keep_offline", true)
        set(v) = p.edit().putBoolean("keep_offline", v).apply()

    /** The backup that the chats on the phone are complete for. */
    var offlineVersion: Long
        get() = p.getLong("offline_version", 0)
        set(v) = p.edit().putLong("offline_version", v).apply()

    /** When the server turned out too old to send the copy. */
    var offlineTooOld: Long
        get() = p.getLong("offline_too_old", 0)
        set(v) = p.edit().putLong("offline_too_old", v).apply()

    /** Path -> hash of what was sent from the contact list, which has no file dates to compare. */
    var sentContacts: Map<String, String>
        get() = p.getStringSet("sent_contacts", emptySet())!!
            .associate { it.substringBefore('=') to it.substringAfter('=') }
        set(v) = p.edit().putStringSet("sent_contacts", v.map { "${it.key}=${it.value}" }.toSet()).apply()
}
