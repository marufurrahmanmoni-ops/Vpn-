package com.moni.pocketmed.model

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class GatedModelException(val code: Int) :
    IOException("Access denied (HTTP $code). Accept the model licence on Hugging Face and add a valid token.")

class HttpStatusException(val code: Int) : IOException("Server returned HTTP $code")

/**
 * Downloads [url] into [part], resuming from the bytes already on disk with an HTTP Range request.
 * Plain JVM + OkHttp so it is unit-tested against MockWebServer.
 */
class HttpRangeDownloader(private val client: OkHttpClient) {

    fun interface Progress { fun onProgress(downloaded: Long, total: Long) }

    /** Returns the final size of [part]. Cancelling the coroutine stops the transfer and keeps the part file. */
    suspend fun download(url: String, part: File, token: String?, expectedSize: Long?, progress: Progress): Long {
        part.parentFile?.mkdirs()
        var existing = if (part.exists()) part.length() else 0L
        if (expectedSize != null && existing > expectedSize) { part.delete(); existing = 0 }
        if (expectedSize != null && existing == expectedSize) return existing

        val req = Request.Builder().url(url).apply {
            if (!token.isNullOrBlank()) header("Authorization", "Bearer $token")
            if (existing > 0) header("Range", "bytes=$existing-")
            header("User-Agent", "PocketMedAI-Android")
        }.build()

        client.newCall(req).execute().use { resp ->
            when (resp.code) {
                401, 403 -> throw GatedModelException(resp.code)
                416 -> if (expectedSize == null || existing == expectedSize) return existing
                    else { part.delete(); throw HttpStatusException(416) }
            }
            if (!resp.isSuccessful) throw HttpStatusException(resp.code)
            val append = resp.code == 206 && existing > 0
            if (!append) existing = 0 // server ignored Range: start over
            val body = resp.body
            val total = when {
                expectedSize != null -> expectedSize
                append -> existing + body.contentLength()
                else -> body.contentLength()
            }
            FileOutputStream(part, append).use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(256 * 1024)
                    var done = existing
                    var lastReport = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.nanoTime()
                        if (now - lastReport > 250_000_000L) { progress.onProgress(done, total); lastReport = now }
                    }
                    out.fd.sync()
                    progress.onProgress(done, total)
                }
            }
        }
        val size = part.length()
        if (expectedSize != null && size != expectedSize) throw IOException("Incomplete download: $size of $expectedSize bytes")
        return size
    }
}
