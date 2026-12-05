package com.moni.cloudmerge.data

import com.moni.cloudmerge.data.drive.DriveFileMetadata
import com.moni.cloudmerge.data.drive.DriveJson
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.add
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * A tiny in-memory imitation of the Drive v3 endpoints the transfer engine uses. Test-only: it lets
 * TransferEngine run end-to-end without Google. Bearer tokens are "tok-<accountId>".
 */
class FakeDrive(private val baseUrl: () -> HttpUrl) : Dispatcher() {
    class File(
        val id: String, val account: String, var name: String, val mime: String, var bytes: ByteArray,
        var parents: List<String>, var trashed: Boolean = false, val sharedWith: MutableSet<String> = mutableSetOf(),
        val appProperties: Map<String, String> = emptyMap(),
    )
    private class Session(val account: String, val meta: DriveFileMetadata, val mime: String, val total: Long, var data: ByteArray = ByteArray(0))

    val files = ConcurrentHashMap<String, File>()
    private val sessions = ConcurrentHashMap<String, Session>()
    private val ids = AtomicInteger()
    /** Simulates silent corruption: stored content differs from what was sent. */
    @Volatile var corruptUploads = false
    val log = mutableListOf<String>()

    fun add(account: String, name: String, bytes: ByteArray, mime: String = "application/octet-stream", parent: String = "root"): File =
        File("f${ids.incrementAndGet()}", account, name, mime, bytes, listOf(parent)).also { files[it.id] = it }

    private fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

    private fun json(f: File) = buildJsonObject {
        put("id", f.id); put("name", f.name); put("mimeType", f.mime); put("size", f.bytes.size.toString()); put("md5Checksum", md5(f.bytes))
        put("trashed", f.trashed); putJsonArray("parents") { f.parents.forEach { add(it) } }
        putJsonObject("capabilities") { put("canCopy", true); put("canDownload", true); put("canShare", true); put("canEdit", true) }
        if (f.appProperties.isNotEmpty()) putJsonObject("appProperties") { f.appProperties.forEach { (k, v) -> put(k, v) } }
    }.toString()

    private fun ok(body: String) = MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(body).build()
    private fun err(code: Int, reason: String) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json")
        .body("""{"error":{"code":$code,"message":"$reason","errors":[{"reason":"$reason"}]}}""").build()

    override fun dispatch(request: RecordedRequest): MockResponse = synchronized(this) {
        val account = request.headers["Authorization"]?.removePrefix("Bearer tok-") ?: return err(401, "authError")
        val path = request.url.encodedPath
        val method = request.method
        val body = request.body?.toByteArray() ?: ByteArray(0)
        log += "$account $method $path"
        fun visible(f: File) = f.account == account || account in f.sharedWith
        when {
            method == "GET" && path == "/drive/v3/about" -> return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
                .body("""{"user":{"emailAddress":"$account","displayName":"Test"},"storageQuota":{"limit":"16106127360","usage":"0"}}""").build()
            method == "POST" && path == "/upload/drive/v3/files" -> {
                val meta = DriveJson.decodeFromString(DriveFileMetadata.serializer(), body.decodeToString())
                val sid = "s${ids.incrementAndGet()}"
                sessions[sid] = Session(account, meta, request.headers["X-Upload-Content-Type"] ?: "application/octet-stream",
                    request.headers["X-Upload-Content-Length"]?.toLong() ?: -1)
                MockResponse.Builder().code(200).addHeader("Location", baseUrl().resolve("/session/$sid").toString()).build()
            }
            method == "PUT" && path.startsWith("/session/") -> {
                val s = sessions[path.removePrefix("/session/")] ?: return err(404, "notFound")
                val range = request.headers["Content-Range"]!!  // "bytes a-b/total" or "bytes */total"
                if (!range.startsWith("bytes */")) {
                    val start = range.removePrefix("bytes ").substringBefore('-').toLong()
                    if (start != s.data.size.toLong()) return err(400, "badRange")
                    s.data += body
                }
                val total = range.substringAfter('/').toLongOrNull()
                if (total != null && s.data.size.toLong() == total) {
                    val stored = if (corruptUploads && s.data.isNotEmpty()) s.data.copyOf().also { it[0] = (it[0] + 1).toByte() } else s.data
                    val f = File("f${ids.incrementAndGet()}", s.account, s.meta.name ?: "untitled", s.mime, stored, s.meta.parents ?: listOf("root"),
                        appProperties = s.meta.appProperties ?: emptyMap())
                    files[f.id] = f
                    ok(json(f))
                } else {
                    val b = MockResponse.Builder().code(308)
                    if (s.data.isNotEmpty()) b.addHeader("Range", "bytes=0-${s.data.size - 1}")
                    b.build()
                }
            }
            path.matches(Regex("/drive/v3/files/[^/]+/permissions")) && method == "POST" -> {
                val f = files[path.split('/')[4]]?.takeIf { it.account == account } ?: return err(404, "notFound")
                val email = Regex("\"emailAddress\"\\s*:\\s*\"([^\"]+)\"").find(body.decodeToString())!!.groupValues[1]
                f.sharedWith += email
                ok("""{"id":"perm-$email","type":"user","role":"reader","emailAddress":"$email"}""")
            }
            path.matches(Regex("/drive/v3/files/[^/]+/permissions/[^/]+")) && method == "DELETE" -> {
                files[path.split('/')[4]]?.sharedWith?.remove(path.split('/')[6].removePrefix("perm-"))
                MockResponse.Builder().code(204).build()
            }
            // Listing: supports "'<id>' in parents", optional "name = '<n>'", folder filter and trashed = false.
            method == "GET" && path == "/drive/v3/files" -> {
                val q = request.url.queryParameter("q").orEmpty()
                val parent = Regex("'([^']+)' in parents").find(q)?.groupValues?.get(1)
                val name = Regex("name = '([^']+)'").find(q)?.groupValues?.get(1)
                val foldersOnly = q.contains("mimeType = 'application/vnd.google-apps.folder'")
                val hits = files.values.filter { visible(it) && !it.trashed && (parent == null || parent in it.parents) &&
                    (name == null || it.name == name) && (!foldersOnly || it.mime == "application/vnd.google-apps.folder") }.sortedBy { it.id }
                ok("""{"files":[${hits.joinToString(",") { json(it) }}]}""")
            }
            method == "POST" && path == "/drive/v3/files" -> {
                val meta = DriveJson.decodeFromString(DriveFileMetadata.serializer(), body.decodeToString())
                val f = File("f${ids.incrementAndGet()}", account, meta.name ?: "untitled", meta.mimeType ?: "application/octet-stream", ByteArray(0), meta.parents ?: listOf("root"))
                files[f.id] = f
                ok(json(f))
            }
            path.matches(Regex("/drive/v3/files/[^/]+/copy")) && method == "POST" -> {
                val src = files[path.split('/')[4]]?.takeIf(::visible) ?: return err(404, "notFound")
                val meta = DriveJson.decodeFromString(DriveFileMetadata.serializer(), body.decodeToString())
                val f = File("f${ids.incrementAndGet()}", account, meta.name ?: src.name, src.mime, src.bytes.copyOf(), meta.parents ?: listOf("root"))
                files[f.id] = f
                ok(json(f))
            }
            path.matches(Regex("/drive/v3/files/[^/]+")) -> {
                val f = files[path.split('/')[4]]?.takeIf(::visible) ?: return err(404, "notFound")
                when (method) {
                    "GET" -> if (request.url.queryParameter("alt") == "media") {
                        val from = request.headers["Range"]?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
                        MockResponse.Builder().code(if (from > 0) 206 else 200).body(okio.Buffer().write(f.bytes, from, f.bytes.size - from)).build()
                    } else ok(json(f))
                    "PATCH" -> {
                        val meta = DriveJson.decodeFromString(DriveFileMetadata.serializer(), body.decodeToString())
                        meta.trashed?.let { f.trashed = it }
                        meta.name?.let { f.name = it }
                        ok(json(f))
                    }
                    "DELETE" -> { files.remove(f.id); MockResponse.Builder().code(204).build() }
                    else -> err(405, "method")
                }
            }
            else -> err(404, "notFound")
        }
    }
}
