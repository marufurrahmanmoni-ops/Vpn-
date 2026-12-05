package com.moni.cloudmerge.data.serve

import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.repo.CloudFileRepository
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.data.transfer.TransferRepository
import com.moni.cloudmerge.domain.model.AuthState
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.domain.model.Location
import com.moni.cloudmerge.domain.model.MimeKinds
import com.moni.cloudmerge.domain.transfer.TransferOperation
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

/** One entry of the virtual tree shown to the Files app and to WebDAV clients. */
data class VNode(
    val path: String,              // "/", "/Unified Drive/Photos", "/a@gmail.com/x.jpg"
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long,
    val mime: String,
    val drive: FileSource.Drive? = null,
)

/**
 * A path-based view of CloudMerge, shared by the DocumentsProvider and the WebDAV server:
 * ```
 * /                           roots
 * /Unified Drive/...          all included accounts merged (same view as Files → Unified Drive)
 * /<account e-mail>/...       one account's My Drive
 * ```
 * Only plain files are exposed. Google Docs/Sheets/Slides, CloudMerge chunked and encrypted files
 * have no plain bytes in Drive and are hidden here (open them in the app).
 * Same-named files in one folder get the account in brackets, so every path is unique.
 */
@Singleton
class VirtualFs @Inject constructor(
    private val cloud: CloudFileRepository,
    private val accounts: AccountRepository,
    private val drive: DriveApi,
    private val transfers: TransferRepository,
    private val local: LocalFileRepository,
) : DavFs {
    private suspend fun accountIds() = accounts.all().filter { it.authState == AuthState.OK }.map { it.id }

    override suspend fun stat(path: String): VNode? {
        val segs = split(path)
        if (segs.isEmpty()) return VNode("/", "CloudMerge", true, 0, 0, MimeKinds.FOLDER)
        if (segs.size == 1) {
            if (segs[0] == UNIFIED || segs[0] in accountIds()) return VNode(join(segs), segs[0], true, 0, 0, MimeKinds.FOLDER)
            return null
        }
        return list(join(segs.dropLast(1))).firstOrNull { it.name == segs.last() }
    }

    override suspend fun list(path: String): List<VNode> {
        val segs = split(path)
        if (segs.isEmpty()) return (listOf(UNIFIED) + accountIds()).map { VNode("/$it", it, true, 0, 0, MimeKinds.FOLDER) }
        val root = segs[0]
        val rest = segs.drop(1)
        val items: List<FileItem> = when {
            root == UNIFIED -> cloud.listUnified(rest).items
            root in accountIds() -> {
                val folderId = if (rest.isEmpty()) "root" else cloud.resolvePath(root, rest) ?: throw FileNotFoundException(path)
                val all = mutableListOf<FileItem>()
                var token: String? = null
                var pages = 0
                do {
                    val page = cloud.listFolder(root, folderId, token, showHidden = true)
                    all += page.items; token = page.nextPageToken
                } while (token != null && ++pages < 50)
                all
            }
            else -> throw FileNotFoundException(path)
        }
        val visible = items.filter { it.isFolder || (it.source is FileSource.Drive && plain(it)) }
        val counts = visible.groupingBy { it.name }.eachCount()
        val base = join(segs)
        return visible.map { item ->
            val src = item.source as? FileSource.Drive
            val name = if (!item.isFolder && counts.getValue(item.name) > 1 && src != null) withAccount(item.name, src.accountId) else item.name
            VNode(base.trimEnd('/') + "/" + name, name, item.isFolder, item.size.coerceAtLeast(0), item.modifiedTime, if (item.isFolder) MimeKinds.FOLDER else item.mimeType,
                src.takeUnless { item.isFolder })
        }
    }

    private fun plain(item: FileItem) = !MimeKinds.isWorkspace(item.mimeType) && item.chunkManifestId == null && !item.encrypted && item.mimeType != MimeKinds.SHORTCUT

    /** Raw bytes from [offset] (HTTP Range). The caller closes the stream. */
    override suspend fun open(node: VNode, offset: Long, end: Long?): InputStream {
        val src = node.drive ?: throw IOException("Not a file")
        val r = drive.download(src.accountId, src.fileId, offset, end)
        if (offset > 0 && r.code != 206) { r.close(); throw IOException("Range not supported") }
        val stream = r.body.byteStream()
        // Never return more than asked for, even if a server or proxy ignores the end of the range.
        return if (end == null) stream else LimitedInput(stream, end - offset + 1)
    }

    override suspend fun mkdir(path: String) {
        val segs = split(path)
        require(segs.size >= 2) { "Cannot create a folder here" }
        val (account, dirs) = target(segs)
        if (account == null) {
            // Unified: create it in the account the allocator would pick for a small file.
            val acc = accountIds().firstOrNull() ?: throw IOException("No account")
            cloud.ensurePath(acc, segs.drop(1))
        } else cloud.ensurePath(account, dirs)
    }

    override suspend fun delete(path: String) {
        val node = stat(path) ?: throw FileNotFoundException(path)
        val src = node.drive ?: run {
            if (node.isDir && split(path).size >= 2) {
                val (account, dirs) = target(split(path))
                val ids = if (account == null) accountIds().mapNotNull { a -> cloud.resolvePath(a, dirs)?.let { a to it } }
                else listOfNotNull(cloud.resolvePath(account, dirs)?.let { account to it })
                if (ids.isEmpty()) throw FileNotFoundException(path)
                ids.forEach { (a, id) -> cloud.trash(FileSource.Drive(a, id, null)) }
                return
            }
            throw IOException("Cannot delete $path")
        }
        cloud.trash(src) // Drive trash: recoverable for 30 days
    }

    override suspend fun rename(path: String, newName: String) {
        val node = stat(path) ?: throw FileNotFoundException(path)
        val src = node.drive ?: throw IOException("Only files can be renamed here")
        cloud.rename(src, newName)
    }

    /**
     * Queues [file] (a private temporary copy) for upload as [path]. The normal transfer engine
     * uploads and verifies it, then deletes the temporary copy.
     */
    override suspend fun upload(path: String, file: File, mime: String): Long {
        val segs = split(path)
        require(segs.size >= 2) { "Choose a folder inside Unified Drive or an account" }
        val name = segs.last()
        val parent = segs.dropLast(1)
        val (account, dirs) = target(parent)
        val dest = if (account == null) Location.Unified(parent.drop(1)) else Location.Drive(account, cloud.ensurePath(account, dirs))
        val uri = android.net.Uri.fromFile(file).toString()
        val item = FileItem(uri, name, mime, false, file.length(), file.lastModified(), FileSource.Local(uri, uri))
        return transfers.enqueue(listOf(item), dest, TransferOperation.COPY, origin = "SERVE").single()
    }

    /** A private temporary file that the transfer engine deletes after a verified upload. */
    override fun newUploadFile(name: String): File = local.newInboxFile(name)

    /** (account or null for unified, folder path inside it) */
    private suspend fun target(segs: List<String>): Pair<String?, List<String>> = when {
        segs.isEmpty() -> throw IOException("No folder")
        segs[0] == UNIFIED -> null to segs.drop(1)
        segs[0] in accountIds() -> segs[0] to segs.drop(1)
        else -> throw FileNotFoundException(join(segs))
    }

    companion object {
        const val UNIFIED = "Unified Drive"

        fun split(path: String): List<String> = path.split('/').filter { it.isNotEmpty() && it != "." }.also { s ->
            require(s.none { it == ".." }) { "Invalid path" }
        }

        fun join(segs: List<String>) = "/" + segs.joinToString("/")

        fun withAccount(name: String, account: String): String {
            val dot = name.lastIndexOf('.')
            return if (dot > 0) name.substring(0, dot) + " [$account]" + name.substring(dot) else "$name [$account]"
        }
    }
}

private class LimitedInput(private val inner: InputStream, private var left: Long) : InputStream() {
    override fun read(): Int = if (left <= 0) -1 else inner.read().also { if (it >= 0) left-- }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (left <= 0) return -1
        val n = inner.read(b, off, minOf(len.toLong(), left).toInt())
        if (n > 0) left -= n
        return n
    }
    override fun close() = inner.close()
}
