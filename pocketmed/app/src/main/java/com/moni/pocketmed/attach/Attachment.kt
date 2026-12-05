package com.moni.pocketmed.attach

import kotlinx.serialization.Serializable

enum class AttachmentKind { IMAGE, PDF, DOCUMENT, SPREADSHEET, DATA, AUDIO }

/**
 * Result of local preprocessing. Paths point inside the app's private storage.
 * [notes] tell the user (and the model) exactly what was and was not done to the file.
 */
@Serializable
data class ProcessedAttachment(
    val id: String,
    val kind: AttachmentKind,
    val displayName: String,
    val mime: String,
    val sizeBytes: Long,
    val imagePaths: List<String> = emptyList(),
    val textPath: String? = null,
    val textChars: Int = 0,
    val textTruncated: Boolean = false,
    val audioPath: String? = null,
    val audioSeconds: Int = 0,
    val pageCount: Int = 0,
    val notes: List<String> = emptyList(),
) {
    val thumbnailPath: String? get() = imagePaths.firstOrNull()
}

class UnsupportedAttachmentException(message: String) : Exception(message)
