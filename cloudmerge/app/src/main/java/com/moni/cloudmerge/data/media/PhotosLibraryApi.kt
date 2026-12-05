package com.moni.cloudmerge.data.media

import com.moni.cloudmerge.core.net.Backoff
import com.moni.cloudmerge.core.util.SafeLog
import com.moni.cloudmerge.data.drive.DriveJson
import com.moni.cloudmerge.data.drive.ReauthRequiredException
import com.moni.cloudmerge.data.drive.TokenProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import java.io.IOException
import java.io.InputStream

class PhotosException(val code: Int, message: String) : IOException("Google Photos $code: $message")

/**
 * The upload part of the Google Photos Library API, with the `photoslibrary.appendonly` scope:
 * CloudMerge can add photos and videos to the user's library but can't read or change anything
 * already there. Uploads use Google's resumable protocol and continue after a dropped connection.
 */
class PhotosLibraryApi(
    private val http: OkHttpClient,
    private val tokens: TokenProvider,
    private val baseUrl: HttpUrl = "https://photoslibrary.googleapis.com/".toHttpUrl(),
    private val backoff: Backoff = Backoff(),
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    /** Uploads the bytes and returns Google's upload token (valid for one day). */
    suspend fun upload(account: String, fileName: String, mime: String, size: Long, open: (offset: Long) -> InputStream, onProgress: (Long) -> Unit = {}): String {
        val start = call(account) {
            it.url(baseUrl.resolve("v1/uploads")!!)
                .header("X-Goog-Upload-Command", "start")
                .header("X-Goog-Upload-Protocol", "resumable")
                .header("X-Goog-Upload-Content-Type", mime)
                .header("X-Goog-Upload-Raw-Size", size.toString())
                .header("X-Goog-Upload-File-Name", fileName)
                .post(ByteArray(0).toRequestBody(null))
        }
        val session = start.use { it.header("X-Goog-Upload-URL") } ?: throw PhotosException(start.code, "no upload URL")
        var offset = 0L
        var attempt = 0
        while (true) {
            try {
                val from = offset
                val body = object : RequestBody() {
                    override fun contentType() = OCTET
                    override fun contentLength() = size - from
                    override fun writeTo(sink: BufferedSink) {
                        open(from).use { input ->
                            val buf = ByteArray(256 * 1024); var sent = from
                            while (true) {
                                val n = input.read(buf); if (n < 0) break
                                sink.write(buf, 0, n); sent += n; onProgress(sent)
                            }
                        }
                    }
                }
                val r = call(account) {
                    it.url(session).header("X-Goog-Upload-Command", "upload, finalize").header("X-Goog-Upload-Offset", from.toString()).post(body)
                }
                return r.use { it.body.string().trim() }.ifEmpty { throw PhotosException(r.code, "empty upload token") }
            } catch (e: IOException) {
                if (e is PhotosException && e.code in 400..499) throw e
                if (e is ReauthRequiredException || ++attempt >= backoff.maxAttempts) throw e
                SafeLog.w("Photos upload interrupted, resuming (attempt $attempt)", e)
                sleeper(backoff.delayFor(attempt))
                // Ask Google how much it has, then continue from there.
                offset = runCatching {
                    call(account) { it.url(session).header("X-Goog-Upload-Command", "query").post(ByteArray(0).toRequestBody(null)) }
                        .use { it.header("X-Goog-Upload-Size-Received")?.toLongOrNull() }
                }.getOrNull() ?: 0L
            }
        }
    }

    @Serializable private data class SimpleItem(val uploadToken: String, val fileName: String)
    @Serializable private data class NewItem(val description: String = "", val simpleMediaItem: SimpleItem)
    @Serializable private data class BatchCreate(val newMediaItems: List<NewItem>)

    /** Adds an uploaded item to the library. Returns the new media item id. */
    suspend fun create(account: String, uploadToken: String, fileName: String): String {
        val body = DriveJson.encodeToString(BatchCreate.serializer(), BatchCreate(listOf(NewItem(simpleMediaItem = SimpleItem(uploadToken, fileName)))))
        val text = call(account) { it.url(baseUrl.resolve("v1/mediaItems:batchCreate")!!).post(body.toRequestBody(JSON)) }.use { it.body.string() }
        val result = DriveJson.parseToJsonElement(text).jsonObject["newMediaItemResults"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: throw PhotosException(500, "no result")
        val status = result["status"] as? JsonObject
        val code = status?.get("code")?.jsonPrimitive?.intOrNull ?: 0
        if (code != 0) throw PhotosException(400, status?.get("message")?.jsonPrimitive?.content ?: "rejected (code $code)")
        return (result["mediaItem"] as? JsonObject)?.get("id")?.jsonPrimitive?.content ?: throw PhotosException(500, "no media item id")
    }

    private suspend fun call(account: String, build: (Request.Builder) -> Request.Builder): Response {
        var attempt = 0
        var refreshed = false
        while (true) {
            val token = tokens.accessToken(account)
            val response = try {
                runInterruptible(Dispatchers.IO) { http.newCall(build(Request.Builder()).header("Authorization", "Bearer $token").build()).execute() }
            } catch (e: IOException) {
                if (++attempt >= backoff.maxAttempts) throw e
                sleeper(backoff.delayFor(attempt)); continue
            }
            if (response.isSuccessful) return response
            val code = response.code
            val retryAfter = response.header("Retry-After")?.toLongOrNull()
            val text = runCatching { response.body.string() }.getOrDefault("")
            response.close()
            val error = runCatching { DriveJson.parseToJsonElement(text).jsonObject["error"]?.jsonObject }.getOrNull()
            val message = error?.get("message")?.jsonPrimitive?.content ?: "HTTP $code"
            if (code == 401) {
                tokens.invalidate(account, token)
                if (!refreshed) { refreshed = true; continue }
                throw ReauthRequiredException(account, PhotosException(code, message))
            }
            if ((code == 429 || code in 500..599) && ++attempt < backoff.maxAttempts) {
                sleeper(backoff.delayFor(attempt, retryAfter)); continue
            }
            throw PhotosException(error?.get("code")?.jsonPrimitive?.intOrNull ?: code, message)
        }
    }

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/photoslibrary.appendonly"
        private val OCTET = "application/octet-stream".toMediaType()
        private val JSON = "application/json; charset=UTF-8".toMediaType()
    }
}
