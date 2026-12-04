package com.moni.cloudmerge.data.drive

import com.moni.cloudmerge.core.net.Backoff
import com.moni.cloudmerge.core.util.SafeLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.KSerializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.io.InputStream

/** Supplies OAuth access tokens for an account. Implemented by the auth layer, faked in tests. */
interface TokenProvider {
    suspend fun accessToken(accountId: String): String
    /** Called after a 401 so the next [accessToken] fetches a fresh token. */
    suspend fun invalidate(accountId: String, token: String)
}

class DriveException(val code: Int, val reason: String?, message: String) : IOException("Drive $code ${reason ?: ""}: $message") {
    val isNotFound get() = code == 404
    val isAuth get() = code == 401
    val isQuotaFull get() = reason == "storageQuotaExceeded" || reason == "quotaExceeded"
    val isPermission get() = code == 403 && !Backoff.isRetryable(code, reason)
}

/** Thrown when the account needs the user to sign in again (consent revoked, token expired). */
class ReauthRequiredException(val accountId: String, cause: Throwable? = null) : IOException("Re-authorization required", cause)

/**
 * Google Drive REST API v3 client. Every call:
 *  - authenticates with a bearer token from [tokens] (refreshed once on 401),
 *  - retries 403 rate limits, 429 and 5xx with exponential backoff + jitter,
 *  - never logs tokens or URLs with secrets.
 */
class DriveApi(
    private val http: OkHttpClient,
    private val tokens: TokenProvider,
    private val baseUrl: HttpUrl = "https://www.googleapis.com/".toHttpUrl(),
    private val backoff: Backoff = Backoff(),
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    // ---- Metadata --------------------------------------------------------------------------------

    suspend fun about(account: String): DriveAbout =
        getJson(account, url("drive/v3/about") { addQueryParameter("fields", "user(displayName,emailAddress,photoLink,permissionId),storageQuota") }, DriveAbout.serializer())

    suspend fun listFiles(
        account: String,
        query: String?,
        pageToken: String? = null,
        pageSize: Int = 200,
        orderBy: String? = "folder,name_natural",
        fields: String = "nextPageToken,incompleteSearch,files($FILE_FIELDS)",
        driveId: String? = null,
        corpora: String? = null,
    ): DriveFileList = getJson(account, url("drive/v3/files") {
        query?.let { addQueryParameter("q", it) }
        pageToken?.let { addQueryParameter("pageToken", it) }
        addQueryParameter("pageSize", pageSize.toString())
        orderBy?.let { addQueryParameter("orderBy", it) }
        addQueryParameter("fields", fields)
        addQueryParameter("supportsAllDrives", "true")
        addQueryParameter("includeItemsFromAllDrives", "true")
        if (driveId != null) { addQueryParameter("driveId", driveId); addQueryParameter("corpora", "drive") }
        else corpora?.let { addQueryParameter("corpora", it) }
        addQueryParameter("spaces", "drive")
    }, DriveFileList.serializer())

    suspend fun getFile(account: String, fileId: String, fields: String = FILE_FIELDS): DriveFile =
        getJson(account, url("drive/v3/files/$fileId") { addQueryParameter("fields", fields); addQueryParameter("supportsAllDrives", "true") }, DriveFile.serializer())

    suspend fun createFolder(account: String, name: String, parentId: String, appProperties: Map<String, String>? = null): DriveFile =
        createMetadataOnly(account, DriveFileMetadata(name = name, mimeType = FOLDER_MIME, parents = listOf(parentId), appProperties = appProperties))

    suspend fun createMetadataOnly(account: String, meta: DriveFileMetadata): DriveFile =
        sendJson(account, "POST", url("drive/v3/files") { addQueryParameter("fields", FILE_FIELDS); addQueryParameter("supportsAllDrives", "true") }, meta.toBody(), DriveFile.serializer())

    /** Rename / move / trash / restore / star. Move = addParents + removeParents. */
    suspend fun update(
        account: String,
        fileId: String,
        meta: DriveFileMetadata = DriveFileMetadata(),
        addParents: String? = null,
        removeParents: String? = null,
    ): DriveFile = sendJson(account, "PATCH", url("drive/v3/files/$fileId") {
        addQueryParameter("fields", FILE_FIELDS)
        addQueryParameter("supportsAllDrives", "true")
        addParents?.let { addQueryParameter("addParents", it) }
        removeParents?.let { addQueryParameter("removeParents", it) }
    }, meta.toBody(), DriveFile.serializer())

    suspend fun trash(account: String, fileId: String) = update(account, fileId, DriveFileMetadata(trashed = true))
    suspend fun untrash(account: String, fileId: String) = update(account, fileId, DriveFileMetadata(trashed = false))

    /** Permanent delete (bypasses trash). Only used for app-managed chunk files and explicit user requests. */
    suspend fun delete(account: String, fileId: String) {
        execute(account) { b -> b.url(url("drive/v3/files/$fileId") { addQueryParameter("supportsAllDrives", "true") }).delete() }.close()
    }

    suspend fun emptyTrash(account: String) {
        execute(account) { b -> b.url(url("drive/v3/files/trash")).delete() }.close()
    }

    /** Server-side copy inside one account (no bytes pass through the phone). */
    suspend fun copy(account: String, fileId: String, name: String?, parentId: String?, appProperties: Map<String, String>? = null): DriveFile =
        sendJson(account, "POST", url("drive/v3/files/$fileId/copy") { addQueryParameter("fields", FILE_FIELDS); addQueryParameter("supportsAllDrives", "true") },
            DriveFileMetadata(name = name, parents = parentId?.let { listOf(it) }, appProperties = appProperties).toBody(), DriveFile.serializer())

    // ---- Content ---------------------------------------------------------------------------------

    /**
     * Streams file content. [rangeStart] resumes a download / seeks for streaming (HTTP Range).
     * The caller must close the returned response.
     */
    suspend fun download(account: String, fileId: String, rangeStart: Long = 0, rangeEnd: Long? = null): Response =
        execute(account) { b ->
            b.url(url("drive/v3/files/$fileId") { addQueryParameter("alt", "media"); addQueryParameter("supportsAllDrives", "true"); addQueryParameter("acknowledgeAbuse", "false") })
            if (rangeStart > 0 || rangeEnd != null) b.header("Range", "bytes=$rangeStart-${rangeEnd ?: ""}")
            b.get()
        }

    /** Exports a Google Docs/Sheets/Slides file (Drive limits exports to 10 MB). */
    suspend fun export(account: String, fileId: String, mimeType: String): Response =
        execute(account) { b -> b.url(url("drive/v3/files/$fileId/export") { addQueryParameter("mimeType", mimeType) }).get() }

    /** Public URL used by streaming players together with an Authorization header. */
    fun mediaUrl(fileId: String): String = url("drive/v3/files/$fileId") { addQueryParameter("alt", "media"); addQueryParameter("supportsAllDrives", "true") }.toString()

    // ---- Resumable upload ------------------------------------------------------------------------

    /**
     * Starts a resumable upload session and returns its session URI (valid for about a week).
     * [totalSize] may be null when unknown. Setting [meta].mimeType to a Google type converts on upload.
     */
    suspend fun startResumableUpload(account: String, meta: DriveFileMetadata, contentType: String, totalSize: Long?, existingFileId: String? = null): String {
        val response = execute(account) { b ->
            val path = if (existingFileId == null) "upload/drive/v3/files" else "upload/drive/v3/files/$existingFileId"
            b.url(url(path) { addQueryParameter("uploadType", "resumable"); addQueryParameter("supportsAllDrives", "true"); addQueryParameter("fields", FILE_FIELDS) })
                .header("X-Upload-Content-Type", contentType)
            totalSize?.let { b.header("X-Upload-Content-Length", it.toString()) }
            b.method(if (existingFileId == null) "POST" else "PATCH", meta.toBody())
        }
        response.use { return it.header("Location") ?: throw DriveException(it.code, null, "upload session has no Location") }
    }

    sealed interface UploadStatus {
        data class Incomplete(val nextOffset: Long) : UploadStatus
        data class Complete(val file: DriveFile) : UploadStatus
    }

    /**
     * Uploads bytes [offset, offset+length) of the content. Chunks except the last must be a multiple
     * of 256 KiB. [total] null = unknown size until the final chunk ([isLast]).
     */
    suspend fun uploadChunk(account: String, sessionUri: String, data: ByteArray, length: Int, offset: Long, total: Long?, isLast: Boolean): UploadStatus {
        val end = offset + length - 1
        val totalStr = when {
            total != null -> total.toString()
            isLast -> (offset + length).toString()
            else -> "*"
        }
        val range = if (length == 0) "bytes */$totalStr" else "bytes $offset-$end/$totalStr"
        return uploadRequest(account, sessionUri, range, data.toRequestBody(OCTET, 0, length))
    }

    /** Asks the server how much of an interrupted session it already has. */
    suspend fun queryUpload(account: String, sessionUri: String, total: Long?): UploadStatus =
        uploadRequest(account, sessionUri, "bytes */${total ?: "*"}", ByteArray(0).toRequestBody(OCTET))

    private suspend fun uploadRequest(account: String, sessionUri: String, range: String, body: RequestBody): UploadStatus {
        val response = execute(account, okCodes = setOf(308)) { b -> b.url(sessionUri).header("Content-Range", range).put(body) }
        response.use { r ->
            if (r.code == 308) {
                val next = r.header("Range")?.substringAfter("bytes=")?.substringAfter('-')?.toLongOrNull()?.plus(1) ?: 0L
                return UploadStatus.Incomplete(next)
            }
            return UploadStatus.Complete(DriveJson.decodeFromString(DriveFile.serializer(), r.body.string()))
        }
    }

    /** Simple multipart upload for small files such as chunk manifests. */
    suspend fun uploadSmall(account: String, meta: DriveFileMetadata, contentType: String, bytes: ByteArray): DriveFile {
        val boundary = "cm" + System.nanoTime()
        val metaJson = DriveJson.encodeToString(DriveFileMetadata.serializer(), meta)
        val body = object : RequestBody() {
            override fun contentType() = "multipart/related; boundary=$boundary".toMediaType()
            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$metaJson\r\n")
                sink.writeUtf8("--$boundary\r\nContent-Type: $contentType\r\n\r\n")
                sink.write(bytes)
                sink.writeUtf8("\r\n--$boundary--\r\n")
            }
        }
        return sendJson(account, "POST", url("upload/drive/v3/files") { addQueryParameter("uploadType", "multipart"); addQueryParameter("fields", FILE_FIELDS); addQueryParameter("supportsAllDrives", "true") }, body, DriveFile.serializer())
    }

    // ---- Sharing ---------------------------------------------------------------------------------

    suspend fun listPermissions(account: String, fileId: String): List<DrivePermission> =
        getJson(account, url("drive/v3/files/$fileId/permissions") { addQueryParameter("fields", "permissions(id,type,role,emailAddress,displayName,allowFileDiscovery)"); addQueryParameter("supportsAllDrives", "true") }, DrivePermissionList.serializer()).permissions

    suspend fun createPermission(account: String, fileId: String, permission: DrivePermission, notify: Boolean = false): DrivePermission =
        sendJson(account, "POST", url("drive/v3/files/$fileId/permissions") {
            addQueryParameter("sendNotificationEmail", notify.toString())
            addQueryParameter("supportsAllDrives", "true")
            addQueryParameter("fields", "id,type,role,emailAddress,displayName")
        }, DriveJson.encodeToString(DrivePermission.serializer(), permission.copy(id = null)).toRequestBody(JSON_MEDIA), DrivePermission.serializer())

    suspend fun deletePermission(account: String, fileId: String, permissionId: String) {
        execute(account) { b -> b.url(url("drive/v3/files/$fileId/permissions/$permissionId") { addQueryParameter("supportsAllDrives", "true") }).delete() }.close()
    }

    // ---- Changes API + shared drives -------------------------------------------------------------

    suspend fun startPageToken(account: String): String =
        getJson(account, url("drive/v3/changes/startPageToken") { addQueryParameter("supportsAllDrives", "true") }, StartPageToken.serializer()).startPageToken

    suspend fun changes(account: String, pageToken: String): DriveChangeList =
        getJson(account, url("drive/v3/changes") {
            addQueryParameter("pageToken", pageToken)
            addQueryParameter("pageSize", "1000")
            addQueryParameter("includeRemoved", "true")
            addQueryParameter("supportsAllDrives", "true")
            addQueryParameter("includeItemsFromAllDrives", "true")
            addQueryParameter("fields", "nextPageToken,newStartPageToken,changes(fileId,removed,changeType,file($FILE_FIELDS))")
        }, DriveChangeList.serializer())

    suspend fun sharedDrives(account: String, pageToken: String? = null): SharedDriveList =
        getJson(account, url("drive/v3/drives") { addQueryParameter("pageSize", "100"); pageToken?.let { addQueryParameter("pageToken", it) } }, SharedDriveList.serializer())

    // ---- Plumbing --------------------------------------------------------------------------------

    private fun url(path: String, block: HttpUrl.Builder.() -> Unit = {}): HttpUrl =
        baseUrl.newBuilder().addEncodedPathSegments(path).apply(block).build()

    private fun DriveFileMetadata.toBody(): RequestBody = DriveJson.encodeToString(DriveFileMetadata.serializer(), this).toRequestBody(JSON_MEDIA)

    private suspend fun <T> getJson(account: String, url: HttpUrl, serializer: KSerializer<T>): T =
        execute(account) { it.url(url).get() }.use { DriveJson.decodeFromString(serializer, it.body.string()) }

    private suspend fun <T> sendJson(account: String, method: String, url: HttpUrl, body: RequestBody, serializer: KSerializer<T>): T =
        execute(account) { it.url(url).method(method, body) }.use { DriveJson.decodeFromString(serializer, it.body.string()) }

    /**
     * Runs a request with auth + retries. Returns the (successful) response; the caller closes it.
     * Request bodies must be replayable (all bodies built here are in-memory).
     */
    suspend fun execute(account: String, okCodes: Set<Int> = emptySet(), build: (Request.Builder) -> Request.Builder): Response {
        var attempt = 0
        var refreshedAuth = false
        while (true) {
            val token = try {
                tokens.accessToken(account)
            } catch (e: ReauthRequiredException) {
                throw e
            }
            val request = build(Request.Builder()).header("Authorization", "Bearer $token").build()
            val response = try {
                runInterruptible(Dispatchers.IO) { http.newCall(request).execute() }
            } catch (e: IOException) {
                if (++attempt >= backoff.maxAttempts) throw e
                SafeLog.w("network error, retry $attempt", e)
                sleeper(backoff.delayFor(attempt))
                continue
            }
            if (response.isSuccessful || response.code in okCodes) return response

            val code = response.code
            val retryAfter = response.header("Retry-After")?.toLongOrNull()
            val errorText = runCatching { response.body.string() }.getOrDefault("")
            response.close()
            val detail = runCatching { DriveJson.decodeFromString(DriveErrorBody.serializer(), errorText).error }.getOrNull()
            val reason = detail?.errors?.firstOrNull()?.reason
            val message = detail?.message ?: "HTTP $code"

            if (code == 401) {
                tokens.invalidate(account, token)
                if (!refreshedAuth) { refreshedAuth = true; continue }
                throw ReauthRequiredException(account, DriveException(code, reason, message))
            }
            if (Backoff.isRetryable(code, reason) && ++attempt < backoff.maxAttempts) {
                SafeLog.w("Drive $code $reason, backing off (attempt $attempt)")
                sleeper(backoff.delayFor(attempt, retryAfter))
                continue
            }
            throw DriveException(code, reason, message)
        }
    }

    companion object {
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        const val FILE_FIELDS = "id,name,mimeType,size,modifiedTime,createdTime,md5Checksum,sha256Checksum,parents,starred,trashed,shared,ownedByMe," +
            "thumbnailLink,iconLink,webViewLink,webContentLink,appProperties,driveId,shortcutDetails," +
            "capabilities(canCopy,canDownload,canEdit,canTrash,canDelete,canShare,canRename)"
        val JSON_MEDIA = "application/json; charset=UTF-8".toMediaType()
        val OCTET = "application/octet-stream".toMediaType()
        const val UPLOAD_GRANULARITY = 256 * 1024

        /** Escapes a value for use inside a Drive query string literal. */
        fun q(value: String) = "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"
    }
}

/** Reads exactly up to [n] bytes into [buf]; returns the count (less only at EOF). */
fun InputStream.readUpTo(buf: ByteArray, n: Int): Int {
    var total = 0
    while (total < n) {
        val r = read(buf, total, n - total)
        if (r < 0) break
        total += r
    }
    return total
}
