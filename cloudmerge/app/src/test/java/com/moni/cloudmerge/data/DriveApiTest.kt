package com.moni.cloudmerge.data

import com.moni.cloudmerge.core.net.Backoff
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.drive.DriveException
import com.moni.cloudmerge.data.drive.DriveFileMetadata
import com.moni.cloudmerge.data.drive.ReauthRequiredException
import com.moni.cloudmerge.data.drive.TokenProvider
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** DriveApi against a local MockWebServer: no real Google endpoint and no real tokens. */
class DriveApiTest {
    private lateinit var server: MockWebServer
    private val sleeps = mutableListOf<Long>()
    private val tokens = object : TokenProvider {
        var issued = 0
        val invalidated = mutableListOf<String>()
        override suspend fun accessToken(accountId: String) = "tok${++issued}"
        override suspend fun invalidate(accountId: String, token: String) { invalidated += token }
    }
    private lateinit var api: DriveApi

    @Before fun setUp() {
        server = MockWebServer(); server.start()
        api = DriveApi(OkHttpClient(), tokens, server.url("/"), Backoff(maxAttempts = 4), sleeper = { sleeps += it })
    }

    @After fun tearDown() = server.close()

    private fun json(code: Int, body: String, vararg headers: Pair<String, String>) =
        MockResponse.Builder().code(code).body(body).addHeader("Content-Type", "application/json").apply { headers.forEach { addHeader(it.first, it.second) } }.build()

    private val LIST = """{"files":[{"id":"1","name":"a.txt","mimeType":"text/plain","size":"12","md5Checksum":"abc","modifiedTime":"2024-05-01T10:00:00.000Z","parents":["root"]},
        {"id":"2","name":"Folder","mimeType":"application/vnd.google-apps.folder"}],"nextPageToken":"p2"}"""

    @Test fun listFilesParsesAndSendsBearerAndQuery() = runTest {
        server.enqueue(json(200, LIST))
        val list = api.listFiles("acc", "'root' in parents and trashed = false")
        assertEquals(2, list.files.size)
        assertEquals(12L, list.files[0].sizeBytes)
        assertEquals("p2", list.nextPageToken)
        val req = server.takeRequest()
        assertEquals("Bearer tok1", req.headers["Authorization"])
        assertEquals("'root' in parents and trashed = false", req.url.queryParameter("q"))
        assertEquals("true", req.url.queryParameter("supportsAllDrives"))
    }

    @Test fun retriesOn429And503ThenSucceeds() = runTest {
        server.enqueue(json(429, """{"error":{"code":429,"message":"slow","errors":[{"reason":"rateLimitExceeded"}]}}""", "Retry-After" to "2"))
        server.enqueue(json(503, """{"error":{"code":503,"message":"down"}}"""))
        server.enqueue(json(200, LIST))
        assertEquals(2, api.listFiles("acc", null).files.size)
        assertEquals(3, server.requestCount)
        assertEquals(2000L, sleeps.first())
        assertEquals(2, sleeps.size)
    }

    @Test fun rateLimit403IsRetriedButPermission403IsNot() = runTest {
        server.enqueue(json(403, """{"error":{"code":403,"message":"x","errors":[{"reason":"userRateLimitExceeded"}]}}"""))
        server.enqueue(json(200, LIST))
        api.listFiles("acc", null)
        server.enqueue(json(403, """{"error":{"code":403,"message":"no","errors":[{"reason":"insufficientFilePermissions"}]}}"""))
        try { api.getFile("acc", "1"); fail() } catch (e: DriveException) {
            assertEquals(403, e.code); assertEquals("insufficientFilePermissions", e.reason); assertTrue(e.isPermission)
        }
    }

    @Test fun givesUpAfterMaxAttempts() = runTest {
        repeat(4) { server.enqueue(json(500, "{}")) }
        try { api.listFiles("acc", null); fail() } catch (e: DriveException) { assertEquals(500, e.code) }
        assertEquals(4, server.requestCount)
    }

    @Test fun unauthorizedRefreshesOnceThenRequiresReauth() = runTest {
        server.enqueue(json(401, """{"error":{"code":401,"message":"expired"}}"""))
        server.enqueue(json(200, LIST))
        api.listFiles("acc", null)
        assertEquals(listOf("tok1"), tokens.invalidated)
        assertEquals("Bearer tok2", server.takeRequest().let { server.takeRequest() }.headers["Authorization"])

        server.enqueue(json(401, "{}")); server.enqueue(json(401, "{}"))
        try { api.listFiles("acc", null); fail() } catch (e: ReauthRequiredException) { assertEquals("acc", e.accountId) }
    }

    @Test fun resumableUploadSessionAndChunks() = runTest {
        server.enqueue(MockResponse.Builder().code(200).addHeader("Location", server.url("/session/1").toString()).build())
        val session = api.startResumableUpload("acc", DriveFileMetadata(name = "f.bin", parents = listOf("root")), "application/octet-stream", 600_000)
        val start = server.takeRequest()
        assertEquals("resumable", start.url.queryParameter("uploadType"))
        assertEquals("600000", start.headers["X-Upload-Content-Length"])

        server.enqueue(MockResponse.Builder().code(308).addHeader("Range", "bytes=0-262143").build())
        val chunk = ByteArray(DriveApi.UPLOAD_GRANULARITY)
        val s1 = api.uploadChunk("acc", session, chunk, chunk.size, 0, 600_000, isLast = false)
        assertEquals(DriveApi.UploadStatus.Incomplete(262_144), s1)
        assertEquals("bytes 0-262143/600000", server.takeRequest().headers["Content-Range"])

        server.enqueue(MockResponse.Builder().code(308).build()) // nothing persisted yet
        assertEquals(DriveApi.UploadStatus.Incomplete(0), api.queryUpload("acc", session, 600_000))
        assertEquals("bytes */600000", server.takeRequest().headers["Content-Range"])

        server.enqueue(json(200, """{"id":"new","name":"f.bin","mimeType":"application/octet-stream","md5Checksum":"m"}"""))
        val done = api.uploadChunk("acc", session, ByteArray(10), 10, 599_990, 600_000, isLast = true) as DriveApi.UploadStatus.Complete
        assertEquals("new", done.file.id)
    }

    @Test fun queryEscaping() {
        assertEquals("'it\\'s'", DriveApi.q("it's"))
        assertEquals("'a\\\\b'", DriveApi.q("a\\b"))
    }
}
