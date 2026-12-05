package com.moni.cloudmerge.data.serve

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.system.ErrnoException
import android.system.OsConstants
import com.moni.cloudmerge.R
import com.moni.cloudmerge.core.util.SafeLog
import com.moni.cloudmerge.data.settings.SettingsRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Shows CloudMerge in Android's Files app and in every app's "open"/"save" picker.
 * Document ids are [VirtualFs] paths. Reading streams from Drive with seekable range requests
 * (no full download); writing goes to a private temporary file that is uploaded and verified by
 * the transfer queue after the app closes it.
 *
 * Hidden when the user turns it off in Settings, and while app lock is on (the Files app could
 * otherwise bypass the lock).
 */
class CloudDocumentsProvider : DocumentsProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun fs(): VirtualFs
        fun settings(): SettingsRepository
    }

    private val deps by lazy { EntryPointAccessors.fromApplication(context!!.applicationContext, Deps::class.java) }
    private val handler by lazy { Handler(HandlerThread("cloudmerge-docs").apply { start() }.looper) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Files created by a client but not uploaded yet: they exist only as a promise. */
    private val pending = ConcurrentHashMap<String, String>() // path -> mime

    override fun onCreate(): Boolean = true

    private fun <T> io(block: suspend () -> T): T = runBlocking(Dispatchers.IO) { withTimeout(60_000) { block() } }

    private fun available(): Boolean = runCatching {
        val s = deps.settings().currentBlocking()
        s.filesAppEnabled && !s.appLock
    }.getOrDefault(false)

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: ROOT_COLUMNS)
        if (!available()) return c
        c.newRow().apply {
            add(Root.COLUMN_ROOT_ID, ROOT)
            add(Root.COLUMN_DOCUMENT_ID, "/")
            add(Root.COLUMN_TITLE, context!!.getString(R.string.app_name))
            add(Root.COLUMN_SUMMARY, context!!.getString(R.string.serve_root_summary))
            add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
            add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD)
            add(Root.COLUMN_MIME_TYPES, "*/*")
        }
        return c
    }

    private fun MatrixCursor.add(n: VNode) = newRow().apply {
        val segs = VirtualFs.split(n.path).size
        add(Document.COLUMN_DOCUMENT_ID, n.path)
        add(Document.COLUMN_DISPLAY_NAME, n.name)
        add(Document.COLUMN_MIME_TYPE, if (n.isDir) Document.MIME_TYPE_DIR else n.mime)
        add(Document.COLUMN_SIZE, if (n.isDir) null else n.size)
        add(Document.COLUMN_LAST_MODIFIED, n.modified.takeIf { it > 0 })
        add(Document.COLUMN_FLAGS, when {
            n.isDir && segs == 0 -> 0
            n.isDir && segs == 1 -> Document.FLAG_DIR_SUPPORTS_CREATE
            n.isDir -> Document.FLAG_DIR_SUPPORTS_CREATE or Document.FLAG_SUPPORTS_DELETE
            else -> Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_WRITE
        })
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        if (!available()) throw FileNotFoundException(documentId)
        val c = MatrixCursor(projection ?: DOC_COLUMNS)
        pending[documentId]?.let { mime ->
            c.add(VNode(documentId, documentId.substringAfterLast('/'), false, 0, System.currentTimeMillis(), mime)); return c
        }
        val node = runCatching { io { deps.fs().stat(documentId) } }.getOrNull() ?: throw FileNotFoundException(documentId)
        c.add(node)
        return c
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        if (!available()) throw FileNotFoundException(parentDocumentId)
        val c = MatrixCursor(projection ?: DOC_COLUMNS)
        try {
            io { deps.fs().list(parentDocumentId) }.forEach { c.add(it) }
        } catch (e: Exception) {
            SafeLog.w("files app listing failed", e)
            c.extras = android.os.Bundle().apply { putString(DocumentsContract.EXTRA_ERROR, e.message ?: e.javaClass.simpleName) }
        }
        c.setNotificationUri(context!!.contentResolver, DocumentsContract.buildChildDocumentsUri(AUTHORITY(), parentDocumentId))
        return c
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        parentDocumentId == "/" || documentId.startsWith(parentDocumentId.trimEnd('/') + "/")

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (!available()) throw FileNotFoundException(documentId)
        val fs = deps.fs()
        if (mode.contains('w')) {
            // New content replaces nothing in Drive until it is fully written and uploaded.
            val name = documentId.substringAfterLast('/')
            val mime = pending[documentId] ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
            val temp = fs.newUploadFile(name)
            return ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE, handler) { e ->
                if (e != null) { temp.delete(); return@open }
                scope.launch {
                    runCatching { fs.upload(documentId, temp, mime) }
                        .onFailure { SafeLog.w("files app upload failed", it); temp.delete() }
                    pending.remove(documentId)
                }
            }
        }
        val node = io { fs.stat(documentId) }?.takeIf { !it.isDir } ?: throw FileNotFoundException(documentId)
        val sm = context!!.getSystemService(StorageManager::class.java)
        return sm.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, RangeReader(fs, node), handler)
    }

    /** Seekable read-only view of a Drive file: sequential reads share one HTTP stream; seeks reopen it at the new offset. */
    private inner class RangeReader(private val fs: VirtualFs, private val node: VNode) : ProxyFileDescriptorCallback() {
        private var stream: InputStream? = null
        private var position = -1L

        override fun onGetSize(): Long = node.size

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
            try {
                if (offset >= node.size) return 0
                if (stream == null || position != offset) {
                    stream?.close()
                    stream = io { fs.open(node, offset, null) }
                    position = offset
                }
                var read = 0
                while (read < size) {
                    val n = stream!!.read(data, read, size - read)
                    if (n < 0) break
                    read += n
                }
                position += read
                return read
            } catch (e: IOException) {
                SafeLog.w("files app read failed", e)
                stream = null
                throw ErrnoException("read", OsConstants.EIO)
            }
        }

        override fun onRelease() { runCatching { stream?.close() } }
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        if (!available()) throw FileNotFoundException(parentDocumentId)
        val path = parentDocumentId.trimEnd('/') + "/" + displayName.replace('/', '_')
        if (mimeType == Document.MIME_TYPE_DIR) {
            io { deps.fs().mkdir(path) }
        } else {
            pending[path] = mimeType
        }
        notifyChildren(parentDocumentId)
        return path
    }

    override fun deleteDocument(documentId: String) {
        if (!available()) throw FileNotFoundException(documentId)
        try { io { deps.fs().delete(documentId) } } catch (e: Exception) { throw FileNotFoundException(e.message) }
        notifyChildren(documentId.substringBeforeLast('/').ifEmpty { "/" })
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        if (!available()) throw FileNotFoundException(documentId)
        try { io { deps.fs().rename(documentId, displayName) } } catch (e: Exception) { throw FileNotFoundException(e.message) }
        val parent = documentId.substringBeforeLast('/').ifEmpty { "/" }
        notifyChildren(parent)
        return parent.trimEnd('/') + "/" + displayName
    }

    private fun notifyChildren(parent: String) =
        context!!.contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(AUTHORITY(), parent), null)

    private fun AUTHORITY() = authority(context!!.packageName)

    companion object {
        private const val ROOT = "cloudmerge"
        fun authority(packageName: String) = "$packageName.documents"

        private val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
            Root.COLUMN_ICON, Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES)
        private val DOC_COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)

        /** Tell the Files app to re-read the roots (after the setting or app lock changes). */
        fun notifyRootsChanged(context: android.content.Context) =
            context.contentResolver.notifyChange(DocumentsContract.buildRootsUri(authority(context.packageName)), null)
    }
}
