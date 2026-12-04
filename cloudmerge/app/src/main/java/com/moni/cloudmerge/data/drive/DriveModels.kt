package com.moni.cloudmerge.data.drive

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val DriveJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = false }

@Serializable
data class DriveAbout(val user: DriveUser? = null, val storageQuota: DriveQuota? = null)

@Serializable
data class DriveUser(val displayName: String? = null, val emailAddress: String? = null, val photoLink: String? = null, val permissionId: String? = null)

/** Drive returns int64 values as JSON strings. `limit` is absent for unlimited storage. */
@Serializable
data class DriveQuota(val limit: String? = null, val usage: String? = null, val usageInDrive: String? = null, val usageInDriveTrash: String? = null)

@Serializable
data class DriveCapabilities(
    val canCopy: Boolean? = null,
    val canDownload: Boolean? = null,
    val canEdit: Boolean? = null,
    val canTrash: Boolean? = null,
    val canDelete: Boolean? = null,
    val canShare: Boolean? = null,
    val canRename: Boolean? = null,
)

@Serializable
data class ShortcutDetails(val targetId: String? = null, val targetMimeType: String? = null)

@Serializable
data class DriveFile(
    val id: String = "",
    val name: String = "",
    val mimeType: String = "",
    val size: String? = null,
    val modifiedTime: String? = null,
    val createdTime: String? = null,
    val md5Checksum: String? = null,
    val sha256Checksum: String? = null,
    val parents: List<String>? = null,
    val starred: Boolean? = null,
    val trashed: Boolean? = null,
    val shared: Boolean? = null,
    val ownedByMe: Boolean? = null,
    val thumbnailLink: String? = null,
    val iconLink: String? = null,
    val webViewLink: String? = null,
    val webContentLink: String? = null,
    val appProperties: Map<String, String>? = null,
    val capabilities: DriveCapabilities? = null,
    val shortcutDetails: ShortcutDetails? = null,
    val driveId: String? = null,
) {
    val sizeBytes: Long get() = size?.toLongOrNull() ?: -1
    val modifiedMillis: Long get() = modifiedTime?.let(::parseRfc3339) ?: 0
}

@Serializable
data class DriveFileList(val files: List<DriveFile> = emptyList(), val nextPageToken: String? = null, val incompleteSearch: Boolean? = null)

@Serializable
data class DrivePermission(
    val id: String? = null,
    val type: String,               // user | group | domain | anyone
    val role: String,               // reader | commenter | writer | owner ...
    val emailAddress: String? = null,
    val displayName: String? = null,
    val allowFileDiscovery: Boolean? = null,
)

@Serializable
data class DrivePermissionList(val permissions: List<DrivePermission> = emptyList(), val nextPageToken: String? = null)

@Serializable
data class StartPageToken(val startPageToken: String)

@Serializable
data class DriveChange(val fileId: String? = null, val removed: Boolean? = null, val file: DriveFile? = null, val changeType: String? = null)

@Serializable
data class DriveChangeList(val changes: List<DriveChange> = emptyList(), val nextPageToken: String? = null, val newStartPageToken: String? = null)

@Serializable
data class SharedDrive(val id: String, val name: String)

@Serializable
data class SharedDriveList(val drives: List<SharedDrive> = emptyList(), val nextPageToken: String? = null)

@Serializable
data class DriveErrorBody(val error: DriveErrorDetail? = null)

@Serializable
data class DriveErrorDetail(val code: Int? = null, val message: String? = null, val errors: List<DriveErrorItem>? = null)

@Serializable
data class DriveErrorItem(val reason: String? = null, val message: String? = null, val domain: String? = null)

/** Metadata sent when creating/updating a file. */
@Serializable
data class DriveFileMetadata(
    val name: String? = null,
    val mimeType: String? = null,
    val parents: List<String>? = null,
    val appProperties: Map<String, String>? = null,
    val starred: Boolean? = null,
    val trashed: Boolean? = null,
    val modifiedTime: String? = null,
    val description: String? = null,
)

fun parseRfc3339(s: String): Long = runCatching { java.time.Instant.parse(s).toEpochMilli() }.getOrDefault(0)
fun formatRfc3339(millis: Long): String = java.time.Instant.ofEpochMilli(millis).toString()
