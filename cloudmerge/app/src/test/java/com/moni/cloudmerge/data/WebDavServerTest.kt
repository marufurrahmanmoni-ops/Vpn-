package com.moni.cloudmerge.data

import com.moni.cloudmerge.data.serve.DavFs
import com.moni.cloudmerge.data.serve.VNode
import com.moni.cloudmerge.data.serve.VirtualFs
import com.moni.cloudmerge.data.serve.WebDavServer
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket

/** The WebDAV server over real HTTP on 127.0.0.1, backed by an in-memory tree. */
class WebDavServerTest {
    @get:Rule val tmp = TemporaryFolder()

    /** In-memory tree: directories and files by path. */
    private inner class MemFs : DavFs {
        val dirs = mutableSetOf("/", "/Unified Drive", "/Unified Drive/Photos", "/a@x.com")
        val files = linkedMapOf("/Unified Drive/Photos/ছবি 1.jpg" to ByteArray(1000) { it.toByte() }, "/a@x.com/notes.txt" to "hello".toByteArray())
        val uploads = mutableListOf<Pair<String, String>>()
        val trashed = mutableListOf<String>()

        private fun node(p: String): VNode? = when {
            p in dirs -> VNode(p, p.substringAfterLast('/'), true, 0, 0, "dir")
            p in files -> VNode(p, p.substringAfterLast('/'), false, files.getValue(p).size.toLong(), 1_700_000_000_000, "image/jpeg")
            else -> null
        }
        override suspend fun stat(path: String) = node(path)
        override suspend fun list(path: String) = (dirs + files.keys).filter { it != path && it.substringBeforeLast('/').ifEmpty { "/" } == path }.sorted().map { node(it)!! }
        override suspend fun open(node: VNode, offset: Long, end: Long?): InputStream {
            val b = files.getValue(node.path)
            return ByteArrayInputStream(b, offset.toInt(), ((end ?: (b.size - 1L)) - offset + 1).toInt())
        }
        override suspend fun mkdir(path: String) { dirs += path }
        override suspend fun delete(path: String) { if (files.remove(path) == null && !dirs.remove(path)) throw FileNotFoundException(path); trashed += path }
        override suspend fun rename(path: String, newName: String) { files[path.substringBeforeLast('/') + "/" + newName] = files.remove(path) ?: throw FileNotFoundException(path) }
        override suspend fun upload(path: String, file: File, mime: String): Long { uploads += path to file.readText(); file.delete(); return 1 }
        override fun newUploadFile(name: String): File = tmp.newFile()
    }

    private lateinit var fs: MemFs
    private lateinit var server: WebDavServer
    private val http = OkHttpClient()
    private val auth = Credentials.basic("cloudmerge", "s3cret-PW")
    private fun url(p: String) = "http://127.0.0.1:${server.localPort}$p"

    private fun start(readOnly: Boolean = false) {
        fs = MemFs()
        server = WebDavServer(fs, "cloudmerge", "s3cret-PW", readOnly, InetAddress.getByName("127.0.0.1"), 0)
        server.start()
    }

    @Before fun setUp() = start()
    @After fun tearDown() = server.stop()

    private fun call(method: String, path: String, body: RequestBody? = null, vararg headers: Pair<String, String>, authorized: Boolean = true) =
        http.newCall(Request.Builder().url(url(path)).method(method, body).apply {
            if (authorized) header("Authorization", auth)
            headers.forEach { header(it.first, it.second) }
        }.build()).execute()

    @Test fun everyRequestNeedsThePassword() {
        call("GET", "/", authorized = false).use { assertEquals(401, it.code); assertTrue(it.header("WWW-Authenticate")!!.startsWith("Basic")) }
        http.newCall(Request.Builder().url(url("/")).header("Authorization", Credentials.basic("cloudmerge", "wrong")).build()).execute().use { assertEquals(401, it.code) }
        call("GET", "/").use { assertEquals(200, it.code) }
    }

    @Test fun repeatedWrongPasswordsBlockTheAddressForAMinute() {
        repeat(10) { http.newCall(Request.Builder().url(url("/")).header("Authorization", Credentials.basic("x", "y")).build()).execute().close() }
        call("GET", "/").use { assertEquals("even the right password is refused while blocked", 401, it.code) }
    }

    @Test fun propfindListsChildrenWithEncodedHrefs() {
        call("PROPFIND", "/Unified%20Drive/Photos/", "".toRequestBody(), "Depth" to "1").use {
            assertEquals(207, it.code)
            val xml = it.body.string()
            assertTrue(xml, xml.contains("<D:href>/Unified%20Drive/Photos/</D:href>"))
            assertTrue(xml, xml.contains("/Unified%20Drive/Photos/%E0%A6%9B%E0%A6%AC%E0%A6%BF%201.jpg"))
            assertTrue(xml, xml.contains("<D:getcontentlength>1000</D:getcontentlength>"))
            assertTrue(xml, xml.contains("<D:displayname>ছবি 1.jpg</D:displayname>"))
        }
        call("PROPFIND", "/", "".toRequestBody(), "Depth" to "0").use {
            val xml = it.body.string()
            assertEquals(1, Regex("<D:response>").findAll(xml).count())
        }
        call("PROPFIND", "/missing", "".toRequestBody()).use { assertEquals(404, it.code) }
    }

    @Test fun getSupportsRanges() {
        val all = fs.files.getValue("/Unified Drive/Photos/ছবি 1.jpg")
        call("GET", "/Unified%20Drive/Photos/%E0%A6%9B%E0%A6%AC%E0%A6%BF%201.jpg").use {
            assertEquals(200, it.code); assertEquals("bytes", it.header("Accept-Ranges"))
            assertTrue(all.contentEquals(it.body.bytes()))
        }
        call("GET", "/Unified%20Drive/Photos/%E0%A6%9B%E0%A6%AC%E0%A6%BF%201.jpg", null, "Range" to "bytes=100-199").use {
            assertEquals(206, it.code)
            assertEquals("bytes 100-199/1000", it.header("Content-Range"))
            assertTrue(all.copyOfRange(100, 200).contentEquals(it.body.bytes()))
        }
        call("GET", "/Unified%20Drive/Photos/%E0%A6%9B%E0%A6%AC%E0%A6%BF%201.jpg", null, "Range" to "bytes=5000-").use { assertEquals(416, it.code) }
        call("HEAD", "/a@x.com/notes.txt").use { assertEquals(200, it.code); assertEquals("5", it.header("Content-Length")) }
    }

    @Test fun putUploadsThroughTheQueueIncludingChunkedBodies() {
        call("PUT", "/a@x.com/new.txt", "plain body".toRequestBody("text/plain".toMediaType())).use { assertEquals(201, it.code) }
        val chunked = object : RequestBody() {
            override fun contentType() = "text/plain".toMediaType()
            override fun contentLength() = -1L // forces Transfer-Encoding: chunked
            override fun writeTo(sink: BufferedSink) { sink.writeUtf8("part one, "); sink.flush(); sink.writeUtf8("part two") }
        }
        call("PUT", "/Unified%20Drive/c.txt", chunked).use { assertEquals(201, it.code) }
        assertEquals(listOf("/a@x.com/new.txt" to "plain body", "/Unified Drive/c.txt" to "part one, part two"), fs.uploads)
        call("PUT", "/top-level.txt", "x".toRequestBody()).use { assertEquals("not at the root", 403, it.code) }
    }

    @Test fun mkcolDeleteAndRename() {
        call("MKCOL", "/a@x.com/New%20folder").use { assertEquals(201, it.code) }
        assertTrue("/a@x.com/New folder" in fs.dirs)
        call("MKCOL", "/a@x.com/New%20folder").use { assertEquals(405, it.code) }
        call("MOVE", "/a@x.com/notes.txt", null, "Destination" to url("/a@x.com/renamed.txt")).use { assertEquals(201, it.code) }
        assertTrue("/a@x.com/renamed.txt" in fs.files)
        call("MOVE", "/a@x.com/renamed.txt", null, "Destination" to url("/Unified%20Drive/renamed.txt")).use { assertEquals(403, it.code) }
        call("DELETE", "/a@x.com/renamed.txt").use { assertEquals(204, it.code) }
        assertEquals(listOf("/a@x.com/renamed.txt"), fs.trashed)
    }

    @Test fun readOnlyShareRefusesChanges() {
        server.stop(); start(readOnly = true)
        call("PUT", "/a@x.com/x.txt", "x".toRequestBody()).use { assertEquals(403, it.code) }
        call("DELETE", "/a@x.com/notes.txt").use { assertEquals(403, it.code) }
        call("MKCOL", "/a@x.com/d").use { assertEquals(403, it.code) }
        assertTrue(fs.uploads.isEmpty() && fs.trashed.isEmpty())
        call("GET", "/a@x.com/notes.txt").use { assertEquals("hello", it.body.string()) }
    }

    @Test fun pathTraversalIsRejected() {
        // OkHttp normalises "..", so send the raw request line.
        Socket("127.0.0.1", server.localPort).use { s ->
            s.getOutputStream().write("GET /a@x.com/../../etc/passwd HTTP/1.1\r\nHost: x\r\nAuthorization: $auth\r\n\r\n".toByteArray())
            val status = s.getInputStream().bufferedReader().readLine()
            assertTrue(status, status.startsWith("HTTP/1.1 400"))
        }
    }

    @Test fun rangeParsing() {
        assertEquals(0L to 99L, WebDavServer.parseRange("bytes=0-99", 1000))
        assertEquals(900L to 999L, WebDavServer.parseRange("bytes=-100", 1000))
        assertEquals(500L to 999L, WebDavServer.parseRange("bytes=500-", 1000))
        assertEquals(500L to 999L, WebDavServer.parseRange("bytes=500-5000", 1000))
        assertEquals(null, WebDavServer.parseRange("bytes=1000-", 1000))
        assertEquals(null, WebDavServer.parseRange("bytes=0-1,5-6", 1000))
        assertEquals("/Unified%20Drive/a%2Bb.txt", WebDavServer.href("/Unified Drive/a+b.txt", false))
        assertEquals("photo [a@x.com].jpg", VirtualFs.withAccount("photo.jpg", "a@x.com"))
        assertFalse(WebDavServer.esc("<a&b>").contains("<"))
    }
}
