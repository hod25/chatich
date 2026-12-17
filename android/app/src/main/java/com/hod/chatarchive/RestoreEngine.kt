package com.hod.chatarchive

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import org.json.JSONObject
import java.io.IOException

/**
 * Puts a backup from the server where WhatsApp looks for one. Only adds files: whatever is already on the
 * phone stays as it is, and a run that was stopped continues with the files that are still missing.
 */
object RestoreEngine {
    /** Null until a run ended in this session; then empty for success, or what went wrong. */
    @Volatile var result: String? = null

    /** Which backup that run brought. An earlier one may have another key. */
    @Volatile var version = ""

    private const val MIME = "application/octet-stream" // keeps every file name as it is
    private const val PART = ".chatich-part" // one at a time; the backup skips names that start with a dot
    private const val SPARE = 500L * 1024 * 1024

    /** The folder that exists on every phone, also before WhatsApp was opened for the first time. */
    val suggestion: Uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Android/media")

    /** The folders from the one that was picked down to WhatsApp's own; null if it is another folder. */
    fun below(tree: Uri): List<String>? {
        val way = listOf("com.whatsapp", "WhatsApp")
        return when (DocumentsContract.getTreeDocumentId(tree).substringAfter(':').trim('/')) {
            "Android/media" -> way
            "Android/media/com.whatsapp" -> way.drop(1)
            "Android/media/com.whatsapp/WhatsApp" -> emptyList()
            else -> null
        }
    }

    private class Child(val id: String, val folder: Boolean, val size: Long, val mtime: Long)
    private class Folder(val id: String, val inside: Map<String, Child>, val fresh: HashSet<String> = HashSet())

    private class Phone(val resolver: ContentResolver, val tree: Uri) {
        /** Every folder that was needed so far, read once. */
        val folders = HashMap<String, Folder>()

        fun uri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

        fun read(id: String): Map<String, Child> {
            val columns = arrayOf(
                Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
            )
            val found = HashMap<String, Child>()
            val cursor = resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null)
            (cursor ?: throw IOException("no answer for a folder")).use {
                while (it.moveToNext()) {
                    found[it.getString(0)] = Child(it.getString(1), it.getString(2) == Document.MIME_TYPE_DIR, it.getLong(3), it.getLong(4))
                }
            }
            return found
        }

        /** [path] inside WhatsApp's folder [root], which itself is "". Made if it is missing. */
        fun folder(path: String, root: String): Folder {
            folders[path]?.let { return it }
            val id = if (path.isEmpty()) root else {
                val parent = folder(path.substringBeforeLast('/', ""), root)
                enter(parent.id, parent.inside, path.substringAfterLast('/'))
            }
            return Folder(id, read(id)).also { folders[path] = it }
        }

        fun enter(parent: String, inside: Map<String, Child>, name: String): String {
            val there = inside[name] ?: return create(parent, Document.MIME_TYPE_DIR, name)
            return if (there.folder) there.id else throw IOException("a file is in the way of a folder")
        }

        fun create(parent: String, mime: String, name: String): String {
            val made = DocumentsContract.createDocument(resolver, uri(parent), mime, name) ?: throw IOException("not created")
            return DocumentsContract.getDocumentId(made)
        }
    }

    fun run(context: Context, tree: Uri, version: String, cancelled: () -> Boolean) = BackupEngine.exclusively {
        result = try {
            restore(context, Api(Prefs(context)), tree, version, cancelled)
            ""
        } catch (_: Cancelled) {
            both("השחזור נעצר. אפשר להתחיל אותו שוב, והוא ימשיך מאותו מקום.", "Restoring was stopped. Start it again to continue from there.")
        } catch (e: Exception) {
            if (e is BackupEngine.Problem || e is ApiException) BackupEngine.explain(e)
            else both(
                "השחזור נעצר, כי החיבור לשרת נפל או שאי אפשר היה לכתוב לטלפון (${e.javaClass.simpleName}). אפשר להתחיל שוב, והוא ימשיך מאותו מקום.",
                "Restoring stopped, because the connection was lost or the phone could not be written to (${e.javaClass.simpleName}). Start it again to continue from there.",
            )
        } finally {
            val both = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.releasePersistableUriPermission(tree, both) }
        }
    }

    private fun restore(context: Context, api: Api, tree: Uri, version: String, cancelled: () -> Boolean) {
        BackupEngine.state = BackupEngine.State(BackupEngine.Phase.RESTORING)
        val way = below(tree) ?: throw BackupEngine.Problem(both("נבחרה תיקייה אחרת. צריך לבחור את התיקייה media.", "That is another folder. Choose the folder named media."))
        val files = BackupEngine.retrying(cancelled) { api.restoreFiles(version) }
        val phone = Phone(context.contentResolver, tree)
        var root = DocumentsContract.getTreeDocumentId(tree)
        for (name in way) root = phone.enter(root, phone.read(root), name)

        // A backup of its own on this phone means that WhatsApp is in use here. It must not be replaced.
        val databases = phone.folder("Databases", root)
        for (f in files) if (f.path.startsWith("Databases/")) {
            val there = databases.inside[f.path.substringAfter('/')] ?: continue
            if (there.size != f.size) throw BackupEngine.Problem(
                both("בטלפון הזה כבר יש גיבוי של WhatsApp, ולא מחליפים אותו. השחזור מתאים לטלפון שבו WhatsApp עוד לא נפתחה.", "This phone already has a WhatsApp backup, which is not replaced. Restoring is for a phone where WhatsApp was not opened yet."),
            )
        }
        val missing = files.filter { f ->
            if (cancelled()) throw Cancelled()
            f.path.substringAfterLast('/') !in phone.folder(f.path.substringBeforeLast('/'), root).inside
        }
        val total = missing.sumOf { it.size }
        if (StatFs(Environment.getExternalStorageDirectory().path).availableBytes < total + SPARE) {
            throw BackupEngine.Problem(both("אין מספיק מקום פנוי בטלפון.", "There is not enough free space on the phone."))
        }
        var done = 0L
        for (f in missing) {
            BackupEngine.state = BackupEngine.State(BackupEngine.Phase.RESTORING, done, total)
            val folder = phone.folder(f.path.substringBeforeLast('/'), root)
            val name = f.path.substringAfterLast('/')
            // Written under another name first, so that WhatsApp never finds half a file.
            val part = phone.uri(if (folder.fresh.isEmpty() && PART in folder.inside) folder.inside.getValue(PART).id else phone.create(folder.id, MIME, PART))
            BackupEngine.retrying(cancelled) {
                (phone.resolver.openOutputStream(part, "wt") ?: throw IOException("not opened")).use { out ->
                    var got = 0L
                    api.download(f.path, version, out, cancelled) { n ->
                        got += n
                        BackupEngine.state = BackupEngine.State(BackupEngine.Phase.RESTORING, done + got, total)
                    }
                    if (got != f.size) throw IOException("incomplete")
                }
            }
            DocumentsContract.renameDocument(phone.resolver, part, name)
            folder.fresh.add(name)
            done += f.size
        }
        // The files have new dates now. The server learns them, so that the next backup does not send everything again.
        BackupEngine.state = BackupEngine.State(BackupEngine.Phase.RESTORING)
        val dates = phone.folders.filter { (path, folder) -> path.startsWith("Media") && folder.fresh.isNotEmpty() }.flatMap { (path, folder) ->
            phone.read(folder.id).filterKeys { it in folder.fresh }
                .map { (name, c) -> JSONObject().put("path", "$path/$name").put("size", c.size).put("mtime_ms", c.mtime) }
        }
        for (chunk in dates.chunked(1000)) BackupEngine.retrying(cancelled) { api.restoredDates(chunk) }
    }
}
