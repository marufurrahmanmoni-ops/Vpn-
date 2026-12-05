package com.moni.pocketmed

import com.moni.pocketmed.model.GatedModelException
import com.moni.pocketmed.model.HttpRangeDownloader
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HttpRangeDownloaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val payload = ByteArray(1_000_000) { (it % 251).toByte() }
    private val dl = HttpRangeDownloader(OkHttpClient())

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() = server.close()

    @Test fun freshDownloadSendsTokenAndNoRange() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).body(okio.Buffer().write(payload)).build())
        val part = tmp.newFile("m.part").apply { delete() }
        val size = dl.download(server.url("/m").toString(), part, "hf_abc", payload.size.toLong()) { _, _ -> }
        assertEquals(payload.size.toLong(), size)
        assertArrayEquals(payload, part.readBytes())
        val req = server.takeRequest()
        assertEquals("Bearer hf_abc", req.headers["Authorization"])
        assertNull(req.headers["Range"])
    }

    @Test fun resumesWithRangeAndAppends() = runBlocking {
        val part = tmp.newFile("m.part")
        part.writeBytes(payload.copyOfRange(0, 400_000))
        server.enqueue(MockResponse.Builder().code(206)
            .addHeader("Content-Range", "bytes 400000-999999/1000000")
            .body(okio.Buffer().write(payload.copyOfRange(400_000, payload.size))).build())
        var lastReported = 0L
        dl.download(server.url("/m").toString(), part, null, payload.size.toLong()) { d, _ -> lastReported = d }
        assertEquals("bytes=400000-", server.takeRequest().headers["Range"])
        assertArrayEquals(payload, part.readBytes())
        assertEquals(payload.size.toLong(), lastReported)
    }

    @Test fun restartsWhenServerIgnoresRange() = runBlocking {
        val part = tmp.newFile("m.part")
        part.writeBytes(ByteArray(300_000) { 7 }) // stale bytes that must be discarded
        server.enqueue(MockResponse.Builder().code(200).body(okio.Buffer().write(payload)).build())
        dl.download(server.url("/m").toString(), part, null, payload.size.toLong()) { _, _ -> }
        assertArrayEquals(payload, part.readBytes())
    }

    @Test fun gatedModelThrowsGatedException() {
        server.enqueue(MockResponse.Builder().code(401).build())
        val part = tmp.newFile("m.part").apply { delete() }
        try {
            runBlocking { dl.download(server.url("/m").toString(), part, null, 10) { _, _ -> } }
            fail("expected GatedModelException")
        } catch (e: GatedModelException) {
            assertEquals(401, e.code)
        }
    }

    @Test fun completePartFileNeedsNoRequest() = runBlocking {
        val part = tmp.newFile("m.part").apply { writeBytes(payload) }
        val size = dl.download(server.url("/m").toString(), part, null, payload.size.toLong()) { _, _ -> }
        assertEquals(payload.size.toLong(), size)
        assertEquals(0, server.requestCount)
    }

    @Test fun truncatedTransferIsReportedAsIncomplete() {
        server.enqueue(MockResponse.Builder().code(200).body(okio.Buffer().write(payload.copyOf(1000))).build())
        val part = tmp.newFile("m.part").apply { delete() }
        try {
            runBlocking { dl.download(server.url("/m").toString(), part, null, payload.size.toLong()) { _, _ -> } }
            fail("expected IOException")
        } catch (e: java.io.IOException) {
            // The partial bytes stay on disk so the next attempt resumes from them.
            assertEquals(1000L, part.length())
        }
    }
}
