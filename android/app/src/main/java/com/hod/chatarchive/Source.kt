package com.hod.chatarchive

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/**
 * WhatsApp's folder, which the user picks in Android's own file picker.
 * The app can read that folder and nothing else on the phone.
 */
object Source {
    class Entry(val path: String, val uri: Uri, val size: Long, val mtime: Long)
    private class Child(val id: String, val name: String, val folder: Boolean, val size: Long, val mtime: Long)

    /** Where the picker opens, so that choosing the folder is one tap. */
    val suggestion: Uri = DocumentsContract.buildDocumentUri(
        "com.android.externalstorage.documents", "primary:Android/media/com.whatsapp/WhatsApp",
    )

    private fun tree(context: Context): Uri? =
        context.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission && !it.isWritePermission } // writing is only for restoring
            .maxByOrNull { it.persistedTime }?.uri

    fun chosen(context: Context): Boolean = tree(context) != null

    /** Keeps the folder if WhatsApp's backups are in it. Not for the main thread. */
    fun choose(context: Context, uri: Uri): Boolean {
        if (runCatching { root(context, uri) }.getOrNull() == null) return false
        val resolver = context.contentResolver
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        for (old in resolver.persistedUriPermissions) {
            if (old.uri != uri && !old.isWritePermission) resolver.releasePersistableUriPermission(old.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return true
    }

    /** The database, and everything else that belongs in a backup. Null when the folder is gone. */
    fun list(context: Context, database: String): Pair<Entry?, List<Entry>>? {
        val tree = tree(context) ?: return null
        val top = children(context, tree, root(context, tree) ?: return null)
        fun inside(name: String) = top.find { it.name == name && it.folder }?.let { children(context, tree, it.id) }.orEmpty()
        fun entry(path: String, c: Child) = Entry(path, DocumentsContract.buildDocumentUriUsingTree(tree, c.id), c.size, c.mtime)

        val databases = inside("Databases").filter { !it.folder }
        val rest = ArrayList<Entry>()
        for (c in databases) if (c.name.startsWith("msgstore-increment") && c.name.endsWith(".crypt15")) rest += entry("Databases/${c.name}", c)
        for (c in inside("Backups")) if (!c.folder && c.name.endsWith(".crypt15")) rest += entry("Backups/${c.name}", c)
        // Hidden folders hold statuses, trash and thumbnails.
        fun walk(path: String, all: List<Child>) {
            for (c in all) when {
                c.name.startsWith(".") -> Unit
                c.folder -> walk("$path/${c.name}", children(context, tree, c.id))
                else -> rest += entry("$path/${c.name}", c)
            }
        }
        walk("Media", inside("Media"))
        return databases.find { it.name == database }?.let { entry("Databases/$database", it) } to rest
    }

    fun open(context: Context, entry: Entry): InputStream = try {
        context.contentResolver.openInputStream(entry.uri) ?: throw FileNotFoundException(entry.path)
    } catch (e: IllegalArgumentException) { // how some phones report a file that was deleted
        throw FileNotFoundException(entry.path)
    }

    fun exists(context: Context, entry: Entry): Boolean = runCatching {
        context.contentResolver.query(entry.uri, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.moveToFirst() }
    }.getOrNull() ?: false

    /** The folder that holds "Databases": the one that was picked, or the WhatsApp folder in it. */
    private fun root(context: Context, tree: Uri): String? {
        val picked = DocumentsContract.getTreeDocumentId(tree)
        val inside = children(context, tree, picked)
        if (inside.any { it.folder && it.name == "Databases" }) return picked
        val next = inside.find { it.folder && it.name in setOf("WhatsApp", "WhatsApp Business") } ?: return null
        return next.id.takeIf { id -> children(context, tree, id).any { it.folder && it.name == "Databases" } }
    }

    private fun children(context: Context, tree: Uri, id: String): List<Child> {
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
        )
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val cursor = try {
            context.contentResolver.query(uri, columns, null, null, null)
        } catch (e: IllegalArgumentException) {
            throw FileNotFoundException(id)
        } ?: throw IOException("no answer for a folder")
        return cursor.use { c ->
            List(c.count) {
                c.moveToPosition(it)
                Child(c.getString(0), c.getString(1).orEmpty(), c.getString(2) == Document.MIME_TYPE_DIR, c.getLong(3), c.getLong(4))
            }
        }
    }
}
