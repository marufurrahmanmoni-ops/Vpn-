package com.moni.pocketmed.attach

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.Html
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * Local preprocessing for every supported attachment type. Nothing leaves the device.
 *
 * What is native vs. preprocessed (shown to the user in the attachment notes):
 *  - Images: decoded, size-limited and re-encoded locally, then given to the model's vision encoder.
 *  - PDF: pages rendered locally to images (the model reads them visually). Embedded-text extraction
 *    and OCR are not implemented yet.
 *  - DOCX/XLSX/ODT/ODS/CSV/TSV/TXT/MD/HTML/JSON/XML/YAML/FHIR: text extracted locally, sent as text.
 *  - Audio: decoded locally to 16 kHz mono, sent to the model's audio encoder (max 30 s).
 */
class AttachmentProcessor(private val context: Context) {

    val root: File = File(context.filesDir, "attachments").apply { mkdirs() }

    data class Limits(val maxBytes: Long, val pdfMaxPages: Int)

    suspend fun process(uri: Uri, limits: Limits): ProcessedAttachment = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "attachment"
        var size = -1L
        runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        val mime = cr.getType(uri) ?: "application/octet-stream"
        val ext = name.substringAfterLast('.', "").lowercase()
        val id = UUID.randomUUID().toString()
        val dir = File(root, id).apply { mkdirs() }

        try {
            // Copy into the sandbox first: size is enforced while copying (providers may not report it).
            val local = File(dir, "source.bin")
            copyCapped(uri, local, limits.maxBytes)
            size = local.length()
            val head = local.inputStream().use { s -> ByteArray(16).also { it.fill(0); s.read(it) } }

            val result = when (val type = classify(mime, ext)) {
                Type.IMAGE -> image(id, dir, local, name, mime, size)
                Type.PDF -> {
                    require(String(head, 0, 4, Charsets.US_ASCII) == "%PDF") { "This file is not a valid PDF." }
                    pdf(id, dir, local, name, size, limits.pdfMaxPages)
                }
                Type.DOCX, Type.XLSX, Type.ODT, Type.ODS -> {
                    require(head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) { "This office file is damaged or not what its name says." }
                    val text = when (type) {
                        Type.DOCX -> OfficeText.docx(local)
                        Type.XLSX -> OfficeText.xlsx(local)
                        else -> OfficeText.odf(local)
                    }
                    textResult(id, dir, name, mime, size, text,
                        if (type == Type.XLSX || type == Type.ODS) AttachmentKind.SPREADSHEET else AttachmentKind.DOCUMENT,
                        listOf("Text and tables extracted locally. Embedded images and formatting are not included."))
                }
                Type.TEXT, Type.CSV, Type.HTML, Type.DATA -> {
                    if (looksBinary(local)) throw UnsupportedAttachmentException("This file looks binary, not text.")
                    var text = local.readText(Charsets.UTF_8)
                    val notes = mutableListOf<String>()
                    when (type) {
                        Type.HTML -> { text = Html.fromHtml(text, Html.FROM_HTML_MODE_COMPACT).toString(); notes += "HTML converted to plain text." }
                        Type.CSV -> notes += "Spreadsheet text read as-is (values preserved)."
                        Type.DATA -> if (isFhir(text)) notes += "FHIR resource detected; sent as structured text."
                        else -> {}
                    }
                    textResult(id, dir, name, mime, size, text,
                        when (type) { Type.CSV -> AttachmentKind.SPREADSHEET; Type.DATA -> AttachmentKind.DATA; else -> AttachmentKind.DOCUMENT },
                        notes)
                }
                Type.AUDIO -> {
                    val decoded = AudioDecoder.decode(context, Uri.fromFile(local), WavRecorder.MAX_SECONDS)
                    val wav = File(dir, "audio.wav").apply { writeBytes(Wav.encode(decoded.pcm)) }
                    ProcessedAttachment(
                        id, AttachmentKind.AUDIO, name, mime, size, audioPath = wav.absolutePath,
                        audioSeconds = decoded.seconds,
                        notes = buildList {
                            add("Decoded locally to 16 kHz mono for the model's audio input.")
                            if (decoded.truncated) add("Only the first ${WavRecorder.MAX_SECONDS} seconds are used.")
                        },
                    )
                }
                Type.DICOM -> throw UnsupportedAttachmentException(
                    "DICOM (.dcm) decoding is not available in this version. Export the image as PNG/JPG from your DICOM viewer and attach that instead.")
                Type.LEGACY_OFFICE -> throw UnsupportedAttachmentException(
                    "Old binary formats (.doc, .xls) and .rtf are not supported yet. Save the file as DOCX, XLSX or PDF.")
                Type.UNKNOWN -> throw UnsupportedAttachmentException("Unsupported file type: .$ext ($mime)")
            }
            local.delete()
            result
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw when (e) {
                is UnsupportedAttachmentException, is kotlinx.coroutines.CancellationException -> e
                is IllegalArgumentException -> UnsupportedAttachmentException(e.message ?: "Invalid file")
                is SecurityException -> UnsupportedAttachmentException("This file is password-protected or access was denied.")
                else -> UnsupportedAttachmentException("Could not read \"$name\": ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /** Stores a recorded voice note as an attachment. */
    fun fromRecording(pcm: ShortArray): ProcessedAttachment {
        val id = UUID.randomUUID().toString()
        val dir = File(root, id).apply { mkdirs() }
        val wav = File(dir, "audio.wav").apply { writeBytes(Wav.encode(pcm)) }
        return ProcessedAttachment(
            id, AttachmentKind.AUDIO, "Voice note.wav", "audio/wav", wav.length(),
            audioPath = wav.absolutePath, audioSeconds = (pcm.size / Wav.SAMPLE_RATE).coerceAtLeast(1),
            notes = listOf("Recorded on this device (16 kHz mono)."),
        )
    }

    fun readText(a: ProcessedAttachment): String? = a.textPath?.let { File(it) }?.takeIf { it.exists() }?.readText()

    fun delete(a: ProcessedAttachment) { File(root, a.id).deleteRecursively() }

    /** Removes attachment folders no longer referenced by any saved attachment. */
    fun cleanupOrphans(keepIds: Set<String>) {
        root.listFiles()?.forEach { if (it.isDirectory && it.name !in keepIds) it.deleteRecursively() }
        File(context.cacheDir, "camera").listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3_600_000) it.delete() }
        File(context.cacheDir, "export").deleteRecursively()
    }

    // ---- type handlers -------------------------------------------------------------------------------

    private suspend fun image(id: String, dir: File, src: File, name: String, mime: String, size: Long): ProcessedAttachment {
        val bmp = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(src)) { dec, info, _ ->
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val (w, h) = info.size.width to info.size.height
                if (w <= 0 || h <= 0 || w.toLong() * h > MAX_PIXELS_DECODE) throw IOException("Image dimensions are invalid or too large")
                val scale = minOf(1f, MAX_IMAGE_SIDE.toFloat() / maxOf(w, h))
                if (scale < 1f) dec.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            }
        } catch (e: Exception) {
            if (name.endsWith(".tif", true) || name.endsWith(".tiff", true)) {
                throw UnsupportedAttachmentException("This TIFF variant cannot be decoded on this phone. Convert it to PNG or JPG.")
            }
            throw UnsupportedAttachmentException("This image could not be decoded (corrupted or unsupported format).")
        }
        currentCoroutineContext().ensureActive()
        val out = File(dir, "image.jpg")
        writeJpeg(flatten(bmp), out)
        return ProcessedAttachment(
            id, AttachmentKind.IMAGE, name, mime, size, imagePaths = listOf(out.absolutePath),
            notes = listOf("Analysed by the model's vision encoder (resized to at most $MAX_IMAGE_SIDE px)."),
        )
    }

    private suspend fun pdf(id: String, dir: File, src: File, name: String, size: Long, maxPages: Int): ProcessedAttachment {
        val pfd = ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY)
        val paths = mutableListOf<String>()
        val total: Int
        PdfRenderer(pfd).use { r ->
            total = r.pageCount
            for (i in 0 until minOf(total, maxPages)) {
                currentCoroutineContext().ensureActive()
                r.openPage(i).use { page ->
                    val scale = PDF_RENDER_WIDTH.toFloat() / page.width.coerceAtLeast(1)
                    val w = PDF_RENDER_WIDTH
                    val h = (page.height * scale).toInt().coerceIn(1, PDF_RENDER_WIDTH * 3)
                    val bmp = createBitmap(w, h)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val f = File(dir, "page_${i + 1}.jpg")
                    writeJpeg(bmp, f)
                    bmp.recycle()
                    paths += f.absolutePath
                }
            }
        }
        return ProcessedAttachment(
            id, AttachmentKind.PDF, name, "application/pdf", size, imagePaths = paths, pageCount = total,
            notes = buildList {
                add("Pages rendered locally as images; the model reads them visually (no OCR or text extraction yet).")
                if (total > maxPages) add("Only the first $maxPages of $total pages are included (change in Settings).")
            },
        )
    }

    private fun textResult(
        id: String, dir: File, name: String, mime: String, size: Long, text: String,
        kind: AttachmentKind, notes: List<String>,
    ): ProcessedAttachment {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw UnsupportedAttachmentException("No readable text was found in \"$name\".")
        val truncated = trimmed.length > MAX_TEXT_CHARS
        val stored = if (truncated) trimmed.take(MAX_TEXT_CHARS) else trimmed
        val f = File(dir, "text.txt").apply { writeText(stored) }
        return ProcessedAttachment(
            id, kind, name, mime, size, textPath = f.absolutePath, textChars = stored.length,
            textTruncated = truncated, notes = notes + if (truncated) listOf("Text longer than ${MAX_TEXT_CHARS / 1000}k characters was cut.") else emptyList(),
        )
    }

    // ---- helpers -------------------------------------------------------------------------------------

    private enum class Type { IMAGE, PDF, DOCX, XLSX, ODT, ODS, TEXT, CSV, HTML, DATA, AUDIO, DICOM, LEGACY_OFFICE, UNKNOWN }

    private fun classify(mime: String, ext: String): Type = when {
        ext in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "gif", "tif", "tiff") || mime.startsWith("image/") -> Type.IMAGE
        ext == "pdf" || mime == "application/pdf" -> Type.PDF
        ext == "docx" -> Type.DOCX
        ext == "xlsx" -> Type.XLSX
        ext == "odt" -> Type.ODT
        ext == "ods" -> Type.ODS
        ext in setOf("csv", "tsv") || mime == "text/csv" -> Type.CSV
        ext in setOf("html", "htm") || mime == "text/html" -> Type.HTML
        ext in setOf("json", "xml", "yaml", "yml", "fhir") || mime.contains("json") || mime.contains("xml") || mime.contains("yaml") -> Type.DATA
        ext in setOf("txt", "md", "markdown", "log") || mime.startsWith("text/") -> Type.TEXT
        ext in setOf("mp3", "wav", "m4a", "aac", "ogg", "oga", "opus", "flac") || mime.startsWith("audio/") -> Type.AUDIO
        ext == "dcm" || mime == "application/dicom" -> Type.DICOM
        ext in setOf("doc", "xls", "rtf") -> Type.LEGACY_OFFICE
        else -> Type.UNKNOWN
    }

    private fun isFhir(text: String) = text.contains("\"resourceType\"") || text.contains("http://hl7.org/fhir")

    private fun looksBinary(f: File): Boolean {
        val buf = ByteArray(4096)
        val n = f.inputStream().use { it.read(buf) }
        if (n <= 0) return false
        return (0 until n).count { buf[it] == 0.toByte() } > 0
    }

    private fun copyCapped(uri: Uri, dest: File, maxBytes: Long) {
        val input = context.contentResolver.openInputStream(uri) ?: throw UnsupportedAttachmentException("Cannot open the selected file.")
        input.use { inp ->
            FileOutputStream(dest).use { out ->
                val buf = ByteArray(256 * 1024)
                var total = 0L
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) throw UnsupportedAttachmentException(
                        "File is larger than the ${maxBytes / (1024 * 1024)} MB attachment limit (change it in Settings).")
                    out.write(buf, 0, n)
                }
            }
        }
    }

    private fun flatten(bmp: Bitmap): Bitmap {
        if (!bmp.hasAlpha()) return bmp
        val out = createBitmap(bmp.width, bmp.height)
        Canvas(out).apply { drawColor(Color.WHITE); drawBitmap(bmp, 0f, 0f, null) }
        bmp.recycle()
        return out
    }

    private fun writeJpeg(bmp: Bitmap, f: File) {
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
    }

    companion object {
        const val MAX_IMAGE_SIDE = 1536
        const val PDF_RENDER_WIDTH = 1240
        const val MAX_TEXT_CHARS = 400_000
        const val MAX_PIXELS_DECODE = 200_000_000L
    }
}
