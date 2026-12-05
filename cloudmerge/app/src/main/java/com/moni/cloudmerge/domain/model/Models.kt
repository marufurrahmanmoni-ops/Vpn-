package com.moni.cloudmerge.domain.model

import kotlinx.serialization.Serializable

/** A connected Google Drive account. Tokens are never part of this model. */
data class DriveAccount(
    val id: String,              // stable id = Google account email (lower-case)
    val email: String,
    val displayName: String,     // user-editable label
    val photoUrl: String?,
    val quota: StorageQuota,
    val authState: AuthState,
    val preferred: Boolean,
    val excludedFromUnified: Boolean,
    val addedAt: Long,
    val lastSyncAt: Long,
    val access: DriveAccess = DriveAccess.FULL,
)

/**
 * How much of an account's Drive CloudMerge may use.
 * - [FULL]: the whole Drive (`drive` scope). Google calls this scope *restricted*: an app with more
 *   than 100 users needs Google's verification and a yearly security assessment.
 * - [LIMITED]: only files and folders CloudMerge created (`drive.file` scope, non-sensitive). No
 *   verification limit and no "unverified app" warning, but files made by other apps are invisible.
 */
enum class DriveAccess(val scope: String) {
    FULL("https://www.googleapis.com/auth/drive"),
    LIMITED("https://www.googleapis.com/auth/drive.file");

    companion object {
        fun of(name: String?): DriveAccess = entries.firstOrNull { it.name == name } ?: FULL
    }
}

enum class AuthState { OK, NEEDS_REAUTH, ERROR }

/**
 * Quota as reported by Drive `about.get(storageQuota)`.
 * [limit] is null for unlimited (Workspace pooled) storage.
 */
data class StorageQuota(
    val limit: Long?,
    val usage: Long,
    val usageInDrive: Long,
    val usageInTrash: Long,
    val updatedAt: Long,
) {
    val free: Long get() = if (limit == null) Long.MAX_VALUE else (limit - usage).coerceAtLeast(0)
    val fraction: Float get() = if (limit == null || limit == 0L) 0f else (usage.toFloat() / limit).coerceIn(0f, 1f)

    companion object {
        val UNKNOWN = StorageQuota(limit = 0, usage = 0, usageInDrive = 0, usageInTrash = 0, updatedAt = 0)
    }
}

/** Aggregated capacity of every account that takes part in unified storage. */
data class UnifiedQuota(
    val accounts: Int,
    val total: Long,
    val used: Long,
    val reserved: Long,
) {
    val available: Long get() = (total - used - reserved).coerceAtLeast(0)
    val fraction: Float get() = if (total == 0L) 0f else (used.toFloat() / total).coerceIn(0f, 1f)
}

/** Where a file lives. */
sealed interface Location {
    /** A folder/file in one Drive account. [folderId] "root" = My Drive. */
    data class Drive(val accountId: String, val folderId: String) : Location
    /** The merged view: a path of folder names under every account's My Drive. */
    data class Unified(val path: List<String>) : Location
    /** A user-picked local folder (Storage Access Framework document URI). */
    data class Local(val treeUri: String, val documentUri: String) : Location
}

enum class FileKind { FOLDER, IMAGE, VIDEO, AUDIO, PDF, TEXT, ARCHIVE, DOCUMENT, SPREADSHEET, PRESENTATION, GOOGLE_WORKSPACE, CHUNKED, ENCRYPTED, OTHER }

/** A file or folder in a Drive account, a local folder, or the unified view. */
data class FileItem(
    val key: String,                // unique within a listing
    val name: String,
    val mimeType: String,
    val isFolder: Boolean,
    val size: Long,                 // -1 unknown
    val modifiedTime: Long,
    val source: FileSource,
    val md5: String? = null,
    val thumbnailLink: String? = null,
    val starred: Boolean = false,
    val shared: Boolean = false,
    val trashed: Boolean = false,
    val webViewLink: String? = null,
    val canCopy: Boolean = true,
    val canDownload: Boolean = true,
    val canEdit: Boolean = true,
    val hidden: Boolean = false,
    /** For merged unified folders: every account folder that has this name. */
    val mergedSources: List<FileSource.Drive> = emptyList(),
    val nameConflict: Boolean = false,
    val chunkManifestId: String? = null,
    val encrypted: Boolean = false,
) {
    val kind: FileKind get() = MimeKinds.kindOf(this)
}

sealed interface FileSource {
    data class Drive(val accountId: String, val fileId: String, val parentId: String?) : FileSource
    data class Local(val treeUri: String, val documentUri: String) : FileSource
    /** A chunked virtual file (manifest stored in the database and in Drive). */
    data class Chunked(val manifestId: String) : FileSource
}

object MimeKinds {
    const val FOLDER = "application/vnd.google-apps.folder"
    const val GDOC = "application/vnd.google-apps.document"
    const val GSHEET = "application/vnd.google-apps.spreadsheet"
    const val GSLIDES = "application/vnd.google-apps.presentation"
    const val GDRAWING = "application/vnd.google-apps.drawing"
    const val SHORTCUT = "application/vnd.google-apps.shortcut"

    fun isWorkspace(mime: String) = mime.startsWith("application/vnd.google-apps.") && mime != FOLDER

    /** Office format used when a Workspace file must leave Google (cross-account or to the phone). */
    fun exportTarget(mime: String): Pair<String, String>? = when (mime) {
        GDOC -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx"
        GSHEET -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx"
        GSLIDES -> "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx"
        GDRAWING -> "image/png" to "png"
        else -> if (isWorkspace(mime)) "application/pdf" to "pdf" else null
    }

    fun kindOf(item: FileItem): FileKind = when {
        item.isFolder -> FileKind.FOLDER
        item.chunkManifestId != null -> FileKind.CHUNKED
        item.encrypted -> FileKind.ENCRYPTED
        else -> kindOf(item.mimeType, item.name)
    }

    fun kindOf(mime: String, name: String): FileKind {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            mime == FOLDER -> FileKind.FOLDER
            mime == GDOC || mime == GSHEET || mime == GSLIDES || isWorkspace(mime) -> FileKind.GOOGLE_WORKSPACE
            mime.startsWith("image/") -> FileKind.IMAGE
            mime.startsWith("video/") -> FileKind.VIDEO
            mime.startsWith("audio/") -> FileKind.AUDIO
            mime == "application/pdf" -> FileKind.PDF
            mime.startsWith("text/") || ext in TEXT_EXT || mime == "application/json" || mime == "application/xml" -> FileKind.TEXT
            mime.contains("zip") || mime.contains("x-7z") || mime.contains("x-rar") || mime.contains("x-tar") || ext in ARCHIVE_EXT -> FileKind.ARCHIVE
            mime.contains("spreadsheet") || mime.contains("excel") || ext in setOf("xls", "xlsx", "ods", "csv") -> FileKind.SPREADSHEET
            mime.contains("presentation") || mime.contains("powerpoint") || ext in setOf("ppt", "pptx", "odp") -> FileKind.PRESENTATION
            mime.contains("word") || mime.contains("opendocument.text") || ext in setOf("doc", "docx", "odt", "rtf") -> FileKind.DOCUMENT
            else -> when (ext) {
                in setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "bmp") -> FileKind.IMAGE
                in setOf("mp4", "mkv", "webm", "mov", "3gp", "avi") -> FileKind.VIDEO
                in setOf("mp3", "m4a", "aac", "ogg", "flac", "wav", "opus") -> FileKind.AUDIO
                "pdf" -> FileKind.PDF
                else -> FileKind.OTHER
            }
        }
    }

    fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: FALLBACK[ext] ?: "application/octet-stream"
    }

    private val FALLBACK = mapOf(
        "txt" to "text/plain", "md" to "text/markdown", "json" to "application/json", "csv" to "text/csv",
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "mp4" to "video/mp4",
        "mp3" to "audio/mpeg", "pdf" to "application/pdf", "zip" to "application/zip",
    )
    private val TEXT_EXT = setOf("txt", "md", "log", "csv", "json", "xml", "yaml", "yml", "ini", "conf", "kt", "java", "py", "js", "html", "css", "sh")
    private val ARCHIVE_EXT = setOf("zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "xz")
}

enum class SortField { NAME, SIZE, DATE, TYPE }

@Serializable
data class SortOrder(val field: SortField = SortField.NAME, val ascending: Boolean = true, val foldersFirst: Boolean = true)

fun List<FileItem>.sortedWith(order: SortOrder): List<FileItem> {
    val cmp: Comparator<FileItem> = when (order.field) {
        SortField.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        SortField.SIZE -> compareBy { it.size }
        SortField.DATE -> compareBy { it.modifiedTime }
        SortField.TYPE -> compareBy<FileItem> { it.kind.ordinal }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
    }
    val directed = if (order.ascending) cmp else cmp.reversed()
    val full = if (order.foldersFirst) compareByDescending<FileItem> { it.isFolder }.then(directed) else directed
    return sortedWith(full)
}
