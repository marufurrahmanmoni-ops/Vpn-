package com.moni.cloudmerge.data.serve

import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** What the WebDAV server needs from the file tree ([VirtualFs] in the app, an in-memory tree in tests). */
interface DavFs {
    suspend fun stat(path: String): VNode?
    suspend fun list(path: String): List<VNode>
    suspend fun open(node: VNode, offset: Long, end: Long?): InputStream
    suspend fun mkdir(path: String)
    suspend fun delete(path: String)
    suspend fun rename(path: String, newName: String)
    suspend fun upload(path: String, file: File, mime: String): Long
    fun newUploadFile(name: String): File
}

/**
 * A small WebDAV (class 1) server for the local network: browse, download (with Range), upload,
 * create folders, rename and delete (to Drive trash). It speaks plain HTTP, so it is meant for a
 * trusted home Wi-Fi; every request needs the user name and password shown in the app.
 *
 * Implemented: OPTIONS, PROPFIND (Depth 0/1), GET, HEAD, PUT, DELETE, MKCOL, MOVE (rename within a
 * folder). Not implemented: COPY, moves between folders, LOCK (so macOS Finder mounts read-only).
 */
class WebDavServer(
    private val fs: DavFs,
    private val user: String,
    private val password: String,
    private val readOnly: Boolean,
    private val bindAddress: InetAddress,
    private val port: Int,
) {
    private var server: ServerSocket? = null
    private var pool: ExecutorService? = null
    private val running = AtomicBoolean(false)
    private val failures = ConcurrentHashMap<String, Pair<Int, Long>>() // ip -> (count, blockedUntil)
    private val expectedAuth = "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))

    val localPort: Int get() = server?.localPort ?: -1

    fun start() {
        check(running.compareAndSet(false, true)) { "already running" }
        val s = ServerSocket(port, 50, bindAddress).apply { reuseAddress = true }
        server = s
        val p = Executors.newFixedThreadPool(8) { r -> Thread(r, "webdav").apply { isDaemon = true } }
        pool = p
        Thread({
            while (running.get()) {
                val socket = try { s.accept() } catch (_: SocketException) { break }
                p.execute { handle(socket) }
            }
        }, "webdav-accept").apply { isDaemon = true }.start()
    }

    fun stop() {
        running.set(false)
        runCatching { server?.close() }
        pool?.shutdownNow()
    }

    // ---- HTTP -------------------------------------------------------------------------------------

    private class Request(val method: String, val path: String, val headers: Map<String, String>, val body: InputStream)

    private fun handle(socket: Socket) = socket.use { s ->
        s.soTimeout = 60_000
        val input = BufferedInputStream(s.getInputStream(), 64 * 1024)
        val out = s.getOutputStream()
        try {
            // One request per connection keeps the parser simple; clients reconnect transparently.
            val req = readRequest(input) ?: return@use
            val ip = s.inetAddress.hostAddress ?: "?"
            if (!authorized(ip, req.headers["authorization"])) {
                send(out, 401, "Unauthorized", extra = mapOf("WWW-Authenticate" to "Basic realm=\"CloudMerge\", charset=\"UTF-8\""))
                return@use
            }
            route(req, out)
        } catch (e: Exception) {
            if (e is SocketException || e is EOFException) return@use
            runCatching { send(out, status(e), e.message ?: e.javaClass.simpleName) }
        }
    }

    private fun status(e: Exception) = when (e) {
        is FileNotFoundException -> 404
        is IllegalArgumentException -> 400
        is SecurityException -> 403
        else -> 502 // Drive or network error behind us
    }

    private fun authorized(ip: String, header: String?): Boolean {
        val now = System.currentTimeMillis()
        failures[ip]?.let { (_, until) -> if (until > now) return false }
        val ok = header != null && MessageDigest.isEqual(header.trim().toByteArray(), expectedAuth.toByteArray())
        if (ok) failures.remove(ip) else {
            val count = (failures[ip]?.first ?: 0) + 1
            failures[ip] = count to (if (count >= 10) now + 60_000 else 0)
        }
        return ok
    }

    private fun readRequest(input: InputStream): Request? {
        val line = readLine(input) ?: return null
        val parts = line.split(' ')
        if (parts.size < 3) throw IllegalArgumentException("Bad request line")
        val headers = HashMap<String, String>()
        var total = 0
        while (true) {
            val h = readLine(input) ?: break
            if (h.isEmpty()) break
            total += h.length
            if (total > 32 * 1024) throw IllegalArgumentException("Headers too large")
            val i = h.indexOf(':')
            if (i > 0) headers[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim()
        }
        val rawPath = parts[1].substringBefore('?').let { if (it.startsWith("http://") || it.startsWith("https://")) "/" + it.substringAfter("://").substringAfter('/', "") else it }
        val path = VirtualFs.join(VirtualFs.split(URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8")))
        val body: InputStream = when {
            headers["transfer-encoding"]?.contains("chunked", true) == true -> ChunkedInput(input)
            else -> BoundedInput(input, headers["content-length"]?.toLongOrNull() ?: 0)
        }
        return Request(parts[0].uppercase(), path, headers, body)
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 16 * 1024) throw IllegalArgumentException("Line too long")
        }
    }

    private fun route(req: Request, out: OutputStream) = runBlocking {
        when (req.method) {
            "OPTIONS" -> send(out, 200, null, extra = mapOf("DAV" to "1", "Allow" to ALLOW, "MS-Author-Via" to "DAV"))
            "PROPFIND" -> propfind(req, out)
            "GET", "HEAD" -> get(req, out, head = req.method == "HEAD")
            "PUT" -> { writable(); put(req, out) }
            "DELETE" -> { writable(); fs.delete(req.path); send(out, 204, null) }
            "MKCOL" -> {
                writable()
                if (fs.stat(req.path) != null) send(out, 405, "Already exists") else { fs.mkdir(req.path); send(out, 201, null) }
            }
            "MOVE" -> { writable(); move(req, out) }
            else -> send(out, 405, "Not supported", extra = mapOf("Allow" to ALLOW))
        }
    }

    private fun writable() { if (readOnly) throw SecurityException("Read-only share") }

    private suspend fun propfind(req: Request, out: OutputStream) {
        req.body.readBytes() // the requested property list is ignored: all live properties are returned
        val node = fs.stat(req.path) ?: throw FileNotFoundException(req.path)
        val depth = req.headers["depth"] ?: "1"
        val nodes = if (node.isDir && depth != "0") listOf(node) + fs.list(req.path) else listOf(node)
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<D:multistatus xmlns:D=\"DAV:\">")
            for (n in nodes) {
                append("<D:response><D:href>").append(href(n.path, n.isDir)).append("</D:href><D:propstat><D:prop>")
                append("<D:displayname>").append(esc(if (n.path == "/") "CloudMerge" else n.name)).append("</D:displayname>")
                if (n.isDir) append("<D:resourcetype><D:collection/></D:resourcetype>")
                else {
                    append("<D:resourcetype/><D:getcontentlength>").append(n.size).append("</D:getcontentlength>")
                    append("<D:getcontenttype>").append(esc(n.mime)).append("</D:getcontenttype>")
                }
                if (n.modified > 0) append("<D:getlastmodified>").append(httpDate(n.modified)).append("</D:getlastmodified>")
                append("</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>")
            }
            append("</D:multistatus>")
        }
        send(out, 207, xml, type = "application/xml; charset=utf-8")
    }

    private suspend fun get(req: Request, out: OutputStream, head: Boolean) {
        val node = fs.stat(req.path) ?: throw FileNotFoundException(req.path)
        if (node.isDir) {
            val html = buildString {
                append("<!doctype html><meta charset=utf-8><title>CloudMerge</title><h3>").append(esc(node.path)).append("</h3><ul>")
                if (node.path != "/") append("<li><a href=\"../\">..</a></li>")
                for (c in fs.list(req.path)) append("<li><a href=\"").append(href(c.path, c.isDir)).append("\">").append(esc(c.name)).append(if (c.isDir) "/" else "").append("</a></li>")
                append("</ul>")
            }
            send(out, 200, html, type = "text/html; charset=utf-8", head = head)
            return
        }
        val range = parseRange(req.headers["range"], node.size)
        val headers = linkedMapOf("Accept-Ranges" to "bytes", "Last-Modified" to httpDate(node.modified))
        if (range == null && req.headers["range"] != null) {
            headers["Content-Range"] = "bytes */${node.size}"
            writeHead(out, 416, "text/plain", 0, headers); return
        }
        val (from, to) = range ?: (0L to node.size - 1)
        if (range != null) headers["Content-Range"] = "bytes $from-$to/${node.size}"
        val length = if (node.size == 0L) 0 else to - from + 1
        writeHead(out, if (range != null) 206 else 200, node.mime, length, headers)
        if (head || length == 0L) return
        fs.open(node, from, to).use { input ->
            val buf = ByteArray(64 * 1024)
            var left = length
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                out.write(buf, 0, n); left -= n
            }
        }
        out.flush()
    }

    private suspend fun put(req: Request, out: OutputStream) {
        if (VirtualFs.split(req.path).size < 2) throw SecurityException("Upload into Unified Drive or an account folder")
        val existing = fs.stat(req.path)
        if (existing?.isDir == true) throw SecurityException("A folder has this name")
        val name = req.path.substringAfterLast('/')
        val temp = fs.newUploadFile(name)
        try {
            temp.outputStream().use { req.body.copyTo(it, 256 * 1024) }
            fs.upload(req.path, temp, req.headers["content-type"]?.substringBefore(';')?.trim()?.ifEmpty { null } ?: "application/octet-stream")
        } catch (e: Exception) {
            temp.delete(); throw e
        }
        // The upload is queued (and verified) in the background; an existing file with the same
        // name is kept, as Drive allows duplicates.
        send(out, 201, null)
    }

    private suspend fun move(req: Request, out: OutputStream) {
        val dest = req.headers["destination"] ?: throw IllegalArgumentException("No Destination")
        val destPath = VirtualFs.join(VirtualFs.split(URLDecoder.decode(
            dest.substringAfter("://", dest).let { if (dest.contains("://")) "/" + it.substringAfter('/', "") else it }.replace("+", "%2B"), "UTF-8")))
        val from = req.path
        if (from.substringBeforeLast('/') != destPath.substringBeforeLast('/')) throw SecurityException("Only renaming within the same folder is supported")
        fs.rename(from, destPath.substringAfterLast('/'))
        send(out, 201, null)
    }

    // ---- helpers ----------------------------------------------------------------------------------

    private fun send(out: OutputStream, code: Int, body: String?, type: String = "text/plain; charset=utf-8", extra: Map<String, String> = emptyMap(), head: Boolean = false) {
        val bytes = body?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        writeHead(out, code, type, bytes.size.toLong(), extra)
        if (!head) out.write(bytes)
        out.flush()
    }

    private fun writeHead(out: OutputStream, code: Int, type: String, length: Long, extra: Map<String, String>) {
        val sb = StringBuilder("HTTP/1.1 $code ${reason(code)}\r\n")
        sb.append("Content-Type: $type\r\nContent-Length: $length\r\nConnection: close\r\nServer: CloudMerge\r\n")
        extra.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
    }

    companion object {
        private const val ALLOW = "OPTIONS, PROPFIND, GET, HEAD, PUT, DELETE, MKCOL, MOVE"

        fun reason(code: Int) = when (code) {
            200 -> "OK"; 201 -> "Created"; 204 -> "No Content"; 206 -> "Partial Content"; 207 -> "Multi-Status"
            400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"
            416 -> "Range Not Satisfiable"; 502 -> "Bad Gateway"; else -> "Status"
        }

        /** Single byte range ("bytes=a-b", "bytes=a-", "bytes=-n"); null when absent or unsatisfiable. */
        fun parseRange(header: String?, size: Long): Pair<Long, Long>? {
            val spec = header?.trim()?.removePrefix("bytes=") ?: return null
            if (spec.contains(',') || size <= 0) return null
            val a = spec.substringBefore('-').trim()
            val b = spec.substringAfter('-', "").trim()
            val (from, to) = when {
                a.isEmpty() -> { val n = b.toLongOrNull() ?: return null; (size - n).coerceAtLeast(0) to size - 1 }
                else -> (a.toLongOrNull() ?: return null) to (b.toLongOrNull()?.coerceAtMost(size - 1) ?: (size - 1))
            }
            return if (from > to || from >= size) null else from to to
        }

        fun href(path: String, dir: Boolean): String {
            val enc = VirtualFs.split(path).joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
            return "/" + enc + if (dir && enc.isNotEmpty()) "/" else ""
        }

        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        fun httpDate(ms: Long): String = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }.format(Date(ms))
    }
}

/** Reads exactly [length] bytes, then reports end of stream. */
private class BoundedInput(private val inner: InputStream, private var left: Long) : InputStream() {
    override fun read(): Int = if (left <= 0) -1 else inner.read().also { if (it >= 0) left-- else throw EOFException() }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (left <= 0) return -1
        val n = inner.read(b, off, minOf(len.toLong(), left).toInt())
        if (n < 0) throw EOFException("Connection closed before the body was complete")
        left -= n
        return n
    }
}

/** HTTP/1.1 chunked transfer decoding (used by macOS and some WebDAV clients for PUT). */
private class ChunkedInput(private val inner: InputStream) : InputStream() {
    private var left = 0L
    private var done = false

    private fun line(): String {
        val sb = StringBuilder()
        while (true) {
            val c = inner.read()
            if (c < 0) throw EOFException()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 1024) throw IllegalArgumentException("Bad chunk")
        }
    }

    private fun next(): Boolean {
        if (done) return false
        if (left == 0L) {
            val size = line().substringBefore(';').trim().toLong(16)
            if (size == 0L) {
                while (line().isNotEmpty()) { /* trailers */ }
                done = true; return false
            }
            left = size
        }
        return true
    }

    override fun read(): Int {
        val b = ByteArray(1)
        return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (!next()) return -1
        val n = inner.read(b, off, minOf(len.toLong(), left).toInt())
        if (n < 0) throw EOFException()
        left -= n
        if (left == 0L) line() // CRLF after the chunk
        return n
    }
}
