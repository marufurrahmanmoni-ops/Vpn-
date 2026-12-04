package com.moni.cloudmerge.data.repo

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.moni.cloudmerge.core.crypto.StreamCrypto
import com.moni.cloudmerge.data.crypto.FileKeyStore
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.domain.model.MimeKinds
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Prepares a content Uri for external apps ("Open with", Android share sheet) and for the PDF
 * viewer. Drive files are streamed into the app cache (cache/open, cleared on start) because other
 * apps cannot use our OAuth token. Google Docs are exported to Office/PDF format.
 */
@Singleton
class FileOpener @Inject constructor(
    @ApplicationContext private val context: Context,
    private val drive: DriveApi,
    private val keys: FileKeyStore,
) {
    private val dir get() = File(context.cacheDir, "open").apply { mkdirs() }

    fun clearCache() { dir.listFiles()?.forEach { it.deleteRecursively() } }

    data class Prepared(val uri: Uri, val mime: String, val name: String, val file: File?)

    suspend fun prepare(item: FileItem, onProgress: (Long) -> Unit = {}): Prepared = withContext(Dispatchers.IO) {
        when (val src = item.source) {
            is FileSource.Local -> Prepared(Uri.parse(src.documentUri), item.mimeType, item.name, null)
            is FileSource.Drive -> {
                val export = if (MimeKinds.isWorkspace(item.mimeType)) MimeKinds.exportTarget(item.mimeType) else null
                val name = LocalFileRepository.sanitize(when {
                    export != null -> "${item.name}.${export.second}"
                    item.encrypted -> item.name.removeSuffix(".cme")
                    else -> item.name
                })
                val target = File(dir, "${src.fileId.take(16)}_$name")
                if (!target.exists() || target.length() == 0L || item.encrypted) {
                    val response = if (export != null) drive.export(src.accountId, src.fileId, export.first) else drive.download(src.accountId, src.fileId)
                    response.use { r ->
                        val raw = r.body.byteStream()
                        val input = if (item.encrypted) StreamCrypto.decrypting(raw, keys.key()) else raw
                        val tmp = File(dir, target.name + ".part")
                        tmp.outputStream().use { out ->
                            val buf = ByteArray(128 * 1024)
                            var total = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                total += n
                                onProgress(total)
                            }
                        }
                        if (!tmp.renameTo(target)) throw IOException("cache write failed")
                    }
                }
                val mime = export?.first ?: if (item.encrypted) MimeKinds.guessMime(name) else item.mimeType
                Prepared(FileProvider.getUriForFile(context, context.packageName + ".files", target), mime, name, target)
            }
            is FileSource.Chunked -> throw IOException("Download chunked files to the phone first")
        }
    }

    fun viewIntent(p: Prepared): Intent = Intent(Intent.ACTION_VIEW).setDataAndType(p.uri, p.mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)

    fun shareIntent(list: List<Prepared>): Intent {
        val intent = if (list.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, list[0].uri).setType(list[0].mime)
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(list.map { it.uri })).setType("*/*")
        return Intent.createChooser(intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
