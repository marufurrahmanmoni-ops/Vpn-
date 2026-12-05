package com.moni.cloudmerge.data.repo

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.domain.model.MimeKinds
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/** A local folder the user granted through the system folder picker. */
data class LocalRoot(val treeUri: String, val name: String)

/**
 * Local files through the Storage Access Framework. The app has no storage permission at all: the
 * user picks folders in the system picker and grants access to exactly those folders.
 */
@Singleton
class LocalFileRepository @Inject constructor(@ApplicationContext private val context: Context) {
    private val resolver: ContentResolver get() = context.contentResolver

    fun roots(): List<LocalRoot> = resolver.persistedUriPermissions
        .filter { it.isReadPermission && DocumentsContract.isTreeUri(it.uri) }
        .map { LocalRoot(it.uri.toString(), displayNameOfTree(it.uri)) }

    fun persistAccess(treeUri: Uri) {
        resolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    /** Keeps read access to a single picked document (upload queue survives restarts). */
    fun persistDocument(uri: Uri) {
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** Describes a Uri received from another app's share sheet (may not be a DocumentsProvider). */
    fun describeShared(uri: Uri): FileItem? = if (uri.scheme == "file") {
        uri.path?.let(::File)?.takeIf { it.isFile }?.let {
            FileItem(uri.toString(), it.name, MimeKinds.guessMime(it.name), false, it.length(), it.lastModified(), FileSource.Local(uri.toString(), uri.toString()))
        }
    } else runCatching {
        resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val name = c.getString(0) ?: uri.lastPathSegment ?: "shared"
            FileItem(uri.toString(), name, resolver.getType(uri) ?: MimeKinds.guessMime(name), false, if (c.isNull(1)) -1 else c.getLong(1), System.currentTimeMillis(),
                FileSource.Local(uri.toString(), uri.toString()))
        }
    }.getOrNull()

    fun releaseAccess(treeUri: String) {
        runCatching { resolver.releasePersistableUriPermission(Uri.parse(treeUri), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
    }

    fun rootDocumentUri(treeUri: String): String {
        val tree = Uri.parse(treeUri)
        return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)).toString()
    }

    private fun displayNameOfTree(tree: Uri): String = runCatching {
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        query(doc).firstOrNull()?.name
    }.getOrNull() ?: tree.lastPathSegment?.substringAfterLast(':') ?: "Folder"

    /** Lists a folder with one ContentResolver query (much faster than DocumentFile.listFiles). */
    suspend fun list(treeUri: String, documentUri: String, showHidden: Boolean): List<FileItem> = withContext(Dispatchers.IO) {
        val tree = Uri.parse(treeUri)
        val parentId = DocumentsContract.getDocumentId(Uri.parse(documentUri))
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        query(children, tree).filter { showHidden || !it.hidden }
    }

    private fun query(uri: Uri, tree: Uri? = null): List<FileItem> {
        val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
        val out = mutableListOf<FileItem>()
        resolver.query(uri, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val name = c.getString(1) ?: id
                val mime = c.getString(2) ?: "application/octet-stream"
                val isDir = mime == Document.MIME_TYPE_DIR
                val flags = c.getInt(5)
                val docUri = if (tree != null) DocumentsContract.buildDocumentUriUsingTree(tree, id) else uri
                out += FileItem(
                    key = docUri.toString(),
                    name = name,
                    mimeType = if (isDir) MimeKinds.FOLDER else mime,
                    isFolder = isDir,
                    size = if (isDir || c.isNull(3)) -1 else c.getLong(3),
                    modifiedTime = if (c.isNull(4)) 0 else c.getLong(4),
                    source = FileSource.Local(tree?.toString() ?: uri.toString(), docUri.toString()),
                    canEdit = flags and (Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_DELETE) != 0,
                    hidden = name.startsWith("."),
                )
            }
        }
        return out
    }

    suspend fun stat(documentUri: String): FileItem? = withContext(Dispatchers.IO) {
        val uri = Uri.parse(documentUri)
        if (uri.scheme == "file") return@withContext uri.path?.let(::File)?.takeIf { it.isFile }?.let { inboxItem(it) }
        runCatching { query(uri).firstOrNull() }.getOrNull()
    }

    private val inbox get() = File(context.noBackupFilesDir, "inbox").apply { mkdirs() }

    private fun inboxItem(f: File) = FileItem(Uri.fromFile(f).toString(), f.name.substringAfter('_'), MimeKinds.guessMime(f.name), false, f.length(), f.lastModified(),
        FileSource.Local(Uri.fromFile(f).toString(), Uri.fromFile(f).toString()))

    /**
     * Copies content shared from another app (ACTION_SEND) into private storage. Shared URIs are
     * only readable while the receiving activity lives, but uploads run later in a worker.
     */
    suspend fun importShared(uri: Uri): FileItem? = withContext(Dispatchers.IO) {
        val d = describeShared(uri) ?: return@withContext null
        val target = File(inbox, "${System.nanoTime()}_${sanitize(d.name)}")
        runCatching {
            resolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it, 256 * 1024) } } ?: return@runCatching null
            inboxItem(target).copy(mimeType = d.mimeType)
        }.getOrElse { target.delete(); null }
    }

    /** A new private file for content written by other apps (Files app, WebDAV) before upload. */
    fun newInboxFile(name: String): File = File(inbox, "${System.nanoTime()}_${sanitize(name)}")

    /** True for private copies made by [importShared] (safe to delete once uploaded). */
    fun isInboxCopy(ref: String): Boolean {
        val uri = Uri.parse(ref)
        if (uri.scheme != "file") return false
        val file = uri.path?.let(::File)?.canonicalFile ?: return false
        return file.parentFile == inbox.canonicalFile
    }

    /** Deletes imported shared files older than [maxAgeMs] (their uploads have long finished or failed). */
    fun purgeInbox(maxAgeMs: Long = 14L * 24 * 3600 * 1000) {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        inbox.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
    }

    suspend fun createFolder(parentDocumentUri: String, name: String): String = withContext(Dispatchers.IO) {
        DocumentsContract.createDocument(resolver, Uri.parse(parentDocumentUri), Document.MIME_TYPE_DIR, sanitize(name))?.toString()
            ?: throw IOException("Could not create folder")
    }

    suspend fun createFile(parentDocumentUri: String, name: String, mime: String): String = withContext(Dispatchers.IO) {
        DocumentsContract.createDocument(resolver, Uri.parse(parentDocumentUri), mime, sanitize(name))?.toString()
            ?: throw IOException("Could not create file")
    }

    suspend fun rename(documentUri: String, newName: String): String = withContext(Dispatchers.IO) {
        DocumentsContract.renameDocument(resolver, Uri.parse(documentUri), sanitize(newName))?.toString() ?: documentUri
    }

    suspend fun delete(documentUri: String) = withContext(Dispatchers.IO) {
        val uri = Uri.parse(documentUri)
        if (uri.scheme == "file") { uri.path?.let(::File)?.delete(); return@withContext }
        if (!DocumentsContract.deleteDocument(resolver, uri)) throw IOException("Could not delete")
    }

    /** Same-provider move when supported (instant); otherwise the caller falls back to copy+delete. */
    suspend fun moveNative(documentUri: String, sourceParent: String, targetParent: String): String? = withContext(Dispatchers.IO) {
        runCatching { DocumentsContract.moveDocument(resolver, Uri.parse(documentUri), Uri.parse(sourceParent), Uri.parse(targetParent))?.toString() }.getOrNull()
    }

    fun openInput(documentUri: String): InputStream = resolver.openInputStream(Uri.parse(documentUri)) ?: throw IOException("Cannot read file")
    fun openOutput(documentUri: String, append: Boolean = false): OutputStream =
        resolver.openOutputStream(Uri.parse(documentUri), if (append) "wa" else "wt") ?: throw IOException("Cannot write file")

    /** Finds a child by name (used by restore and backups to avoid duplicates). */
    suspend fun findChild(treeUri: String, parentDocumentUri: String, name: String): FileItem? =
        list(treeUri, parentDocumentUri, showHidden = true).firstOrNull { it.name == name }

    /** Walks a folder recursively, yielding files with their path relative to the folder. */
    suspend fun walk(treeUri: String, documentUri: String, prefix: String = "", out: MutableList<Pair<String, FileItem>> = mutableListOf()): List<Pair<String, FileItem>> {
        for (child in list(treeUri, documentUri, showHidden = true)) {
            coroutineContext.ensureActive()
            val src = child.source as FileSource.Local
            if (child.isFolder) walk(treeUri, src.documentUri, prefix + child.name + "/", out) else out += (prefix + child.name) to child
        }
        return out
    }

    // ---- ZIP -------------------------------------------------------------------------------------

    /** Streams the given documents into a new ZIP in [targetParent]. Constant memory. */
    suspend fun zip(treeUri: String, items: List<FileItem>, targetParent: String, zipName: String, onProgress: (Long) -> Unit = {}): String = withContext(Dispatchers.IO) {
        val target = createFile(targetParent, if (zipName.endsWith(".zip")) zipName else "$zipName.zip", "application/zip")
        var written = 0L
        val buffer = ByteArray(64 * 1024)
        try {
            ZipOutputStream(openOutput(target).buffered()).use { zos ->
                for (item in items) {
                    val src = item.source as? FileSource.Local ?: continue
                    val entries = if (item.isFolder) walk(treeUri, src.documentUri, item.name + "/") else listOf(item.name to item)
                    for ((path, file) in entries) {
                        coroutineContext.ensureActive()
                        zos.putNextEntry(ZipEntry(path).apply { if (file.modifiedTime > 0) time = file.modifiedTime })
                        openInput((file.source as FileSource.Local).documentUri).use { input ->
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                zos.write(buffer, 0, n)
                                written += n
                                onProgress(written)
                            }
                        }
                        zos.closeEntry()
                    }
                }
            }
        } catch (e: Exception) {
            runCatching { delete(target) }
            throw e
        }
        target
    }

    /**
     * Extracts a ZIP safely: rejects absolute paths and ".." (zip-slip), limits entry count and the
     * total uncompressed size (zip bombs), and streams every entry.
     */
    suspend fun unzip(treeUri: String, zipDocumentUri: String, targetParent: String, maxTotalBytes: Long = 50L * 1024 * 1024 * 1024, maxEntries: Int = 100_000): Int = withContext(Dispatchers.IO) {
        var count = 0
        var total = 0L
        val folderCache = HashMap<String, String>()
        val buffer = ByteArray(64 * 1024)
        ZipInputStream(openInput(zipDocumentUri).buffered()).use { zis ->
            while (true) {
                coroutineContext.ensureActive()
                val entry = zis.nextEntry ?: break
                val parts = safeZipPath(entry.name) ?: throw IOException("Unsafe path in ZIP: ${entry.name}")
                if (++count > maxEntries) throw IOException("ZIP has too many entries")
                var parent = targetParent
                val dirs = if (entry.isDirectory) parts else parts.dropLast(1)
                var key = ""
                for (d in dirs) {
                    key += "/$d"
                    parent = folderCache[key] ?: (findChild(treeUri, parent, d)?.takeIf { it.isFolder }?.let { (it.source as FileSource.Local).documentUri }
                        ?: createFolder(parent, d)).also { folderCache[key] = it }
                }
                if (!entry.isDirectory) {
                    val name = parts.last()
                    val out = createFile(parent, name, MimeKinds.guessMime(name))
                    openOutput(out).use { os ->
                        while (true) {
                            val n = zis.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > maxTotalBytes) throw IOException("ZIP expands beyond the safety limit")
                            os.write(buffer, 0, n)
                        }
                    }
                }
                zis.closeEntry()
            }
        }
        count
    }

    companion object {
        /** Returns the path segments if the entry name is safe, else null. */
        fun safeZipPath(name: String): List<String>? {
            val normalized = name.replace('\\', '/')
            if (normalized.startsWith("/") || normalized.contains('\u0000') || Regex("^[A-Za-z]:").containsMatchIn(normalized)) return null
            val parts = normalized.split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.isEmpty() || parts.any { it == ".." }) return null
            return parts
        }

        fun sanitize(name: String): String = name.replace(Regex("[\\\\/:*?\"<>|\\u0000]"), "_").trim().ifEmpty { "unnamed" }.take(200)
    }
}
