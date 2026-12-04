package com.moni.cloudmerge.data.rclone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit

/** One file or folder as `rclone lsjson` reports it. */
@Serializable
data class RcloneEntry(
    @SerialName("Path") val path: String,
    @SerialName("Name") val name: String,
    @SerialName("Size") val size: Long = -1,
    @SerialName("MimeType") val mimeType: String = "",
    @SerialName("ModTime") val modTime: String = "",
    @SerialName("IsDir") val isDir: Boolean = false,
) {
    val modified: Long get() = runCatching { OffsetDateTime.parse(modTime).toInstant().toEpochMilli() }.getOrDefault(0)
}

data class RcloneRemote(val name: String, val type: String)
data class RcloneAbout(val total: Long?, val used: Long?, val free: Long?)
data class RcloneProgress(val bytes: Long, val totalBytes: Long, val speed: Long, val etaSeconds: Long?)

class RcloneException(val exitCode: Int, message: String) : IOException(message)

/**
 * Runs the bundled, unmodified rclone program (https://rclone.org, MIT licence) as a child process.
 *
 * - The configuration (remotes and their tokens) is a file in the app's private no-backup storage,
 *   encrypted by rclone itself with a random password that is kept in the Android Keystore and
 *   passed to rclone through its environment only.
 * - Nothing goes through any server other than the cloud provider the user configured.
 */
class RcloneClient(
    private val binary: File,
    private val configFile: File,
    private val configPassword: () -> String,
    private val workDir: File,
) {
    private val json = Json { ignoreUnknownKeys = true }

    val available: Boolean get() = binary.isFile && binary.canExecute()

    private fun command(args: List<String>) = listOf(binary.absolutePath, "--config", configFile.absolutePath, "--ask-password=false") + args

    private fun process(args: List<String>): Process {
        if (!available) throw IOException("rclone is not included in this build")
        workDir.mkdirs()
        return ProcessBuilder(command(args)).directory(workDir).apply {
            environment().apply {
                put("RCLONE_CONFIG_PASS", configPassword())
                put("HOME", workDir.absolutePath)
                put("TMPDIR", workDir.absolutePath)
                put("RCLONE_CACHE_DIR", File(workDir, "cache").absolutePath)
                // No rclone remote is ever configured from the environment.
                keys.removeAll { it.startsWith("RCLONE_") && it != "RCLONE_CONFIG_PASS" && it != "RCLONE_CACHE_DIR" }
            }
        }.start()
    }

    data class Output(val code: Int, val stdout: String, val stderr: String)

    /**
     * Runs rclone and returns its output. Lines of standard error are passed to [onErrLine] as they
     * arrive (rclone logs and prints the OAuth link there). The process is killed on cancellation.
     */
    suspend fun run(args: List<String>, timeoutMs: Long = 10 * 60_000L, stdin: String? = null, onErrLine: (String) -> Unit = {}): Output = withContext(Dispatchers.IO) {
        val p = process(args)
        try {
            if (stdin != null) p.outputStream.use { it.write(stdin.toByteArray()) } else p.outputStream.close()
            val err = StringBuilder()
            val errThread = Thread {
                p.errorStream.bufferedReader().forEachLine { line -> synchronized(err) { err.appendLine(line) }; runCatching { onErrLine(line) } }
            }.apply { isDaemon = true; start() }
            val outBytes = java.io.ByteArrayOutputStream()
            val outThread = Thread { p.inputStream.copyTo(outBytes) }.apply { isDaemon = true; start() }
            val deadline = System.currentTimeMillis() + timeoutMs
            while (!p.waitFor(200, TimeUnit.MILLISECONDS)) {
                currentCoroutineContext().ensureActive()
                if (System.currentTimeMillis() > deadline) throw IOException("rclone timed out")
            }
            outThread.join(5000); errThread.join(5000)
            Output(p.exitValue(), outBytes.toString(Charsets.UTF_8.name()), synchronized(err) { err.toString() })
        } finally {
            if (p.isAlive) { p.destroy(); if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroyForcibly() }
        }
    }

    private suspend fun ok(args: List<String>, timeoutMs: Long = 10 * 60_000L, onErrLine: (String) -> Unit = {}): String {
        val r = run(args, timeoutMs, onErrLine = onErrLine)
        if (r.code != 0) throw RcloneException(r.code, lastError(r.stderr) ?: "rclone exited with code ${r.code}")
        return r.stdout
    }

    suspend fun version(): String = ok(listOf("version")).lineSequence().first().trim()

    /** Encrypts the configuration file with the Keystore-held password (first use only). */
    suspend fun ensureEncryptedConfig() {
        configFile.parentFile?.mkdirs()
        if (configFile.exists() && configFile.readText().contains("RCLONE_ENCRYPT_V0:")) return
        if (!configFile.exists()) configFile.writeText("")
        // RCLONE_PASSWORD_CHANGE + --password-command lets rclone set the password without a terminal.
        val r = withContext(Dispatchers.IO) {
            val p = ProcessBuilder(command(listOf("config", "encryption", "set", "--password-command", "cat"))).directory(workDir.apply { mkdirs() }).apply {
                environment().apply { remove("RCLONE_CONFIG_PASS"); put("RCLONE_PASSWORD_CHANGE", "1"); put("HOME", workDir.absolutePath) }
            }.start()
            p.outputStream.use { it.write(configPassword().toByteArray()) }
            val err = p.errorStream.bufferedReader().readText()
            p.waitFor(60, TimeUnit.SECONDS)
            p.exitValue() to err
        }
        if (r.first != 0 || !configFile.readText().contains("RCLONE_ENCRYPT_V0:")) throw RcloneException(r.first, "Could not encrypt the rclone configuration: ${lastError(r.second)}")
    }

    /** Remote names and types. Tokens and passwords stay in rclone's encrypted file. */
    suspend fun remotes(): List<RcloneRemote> {
        if (!configFile.exists()) return emptyList()
        val dump = json.parseToJsonElement(ok(listOf("config", "dump"))).jsonObject
        return dump.map { (name, v) -> RcloneRemote(name, (v as? JsonObject)?.get("type")?.jsonPrimitive?.content ?: "?") }.sortedBy { it.name }
    }

    /**
     * Creates a remote. For OAuth providers rclone starts its own sign-in listener on
     * 127.0.0.1:53682 and prints a link; [onAuthUrl] receives it to open in the browser.
     * Passwords in [params] are obscured by rclone before they are written.
     */
    suspend fun createRemote(name: String, type: String, params: Map<String, String>, onAuthUrl: (String) -> Unit = {}) {
        require(NAME_RE.matches(name)) { "Use letters, digits, - and _ for the name" }
        ensureEncryptedConfig()
        val args = listOf("config", "create", name, type) + params.map { (k, v) -> "$k=$v" } + "--obscure"
        var announced = false
        ok(args, timeoutMs = 10 * 60_000L) { line ->
            if (!announced) AUTH_URL_RE.find(line)?.let { announced = true; onAuthUrl(it.value) }
        }
    }

    suspend fun deleteRemote(name: String) { ok(listOf("config", "delete", name)) }

    suspend fun list(remote: String, path: String): List<RcloneEntry> =
        json.decodeFromString(ListSerializer, ok(listOf("lsjson", target(remote, path)), timeoutMs = 5 * 60_000L))
            .sortedWith(compareByDescending<RcloneEntry> { it.isDir }.thenBy { it.name.lowercase() })

    suspend fun about(remote: String): RcloneAbout {
        val o = json.parseToJsonElement(ok(listOf("about", "--json", "$remote:"), timeoutMs = 60_000)).jsonObject
        fun n(k: String) = o[k]?.jsonPrimitive?.longOrNull
        return RcloneAbout(n("total"), n("used"), n("free"))
    }

    suspend fun mkdir(remote: String, path: String) { ok(listOf("mkdir", target(remote, path))) }
    suspend fun deleteFile(remote: String, path: String) { ok(listOf("deletefile", target(remote, path))) }
    suspend fun rename(remote: String, from: String, to: String) { ok(listOf("moveto", target(remote, from), target(remote, to))) }

    /**
     * Copies one file between `remote:path` and a local file (either direction), checking the
     * transfer with rclone's own hash/size verification. Reports progress about once a second.
     */
    suspend fun copyFile(from: String, to: String, onProgress: (RcloneProgress) -> Unit = {}) {
        ok(listOf("copyto", from, to, "--use-json-log", "--stats", "1s", "--stats-log-level", "NOTICE", "-v"), timeoutMs = 24 * 3600_000L) { line ->
            parseProgress(line)?.let(onProgress)
        }
    }

    companion object {
        val NAME_RE = Regex("^[A-Za-z0-9_][A-Za-z0-9_\\-]{0,31}$")
        val AUTH_URL_RE = Regex("http://127\\.0\\.0\\.1:53682/auth\\?state=[A-Za-z0-9_\\-]+")
        private val ListSerializer = kotlinx.serialization.builtins.ListSerializer(RcloneEntry.serializer())

        fun target(remote: String, path: String) = "$remote:" + path.trim('/')

        /** Parses a `--use-json-log` stats line. */
        fun parseProgress(line: String): RcloneProgress? {
            if (!line.startsWith("{") || !line.contains("\"stats\"")) return null
            val stats = runCatching { Json.parseToJsonElement(line).jsonObject["stats"]?.jsonObject }.getOrNull() ?: return null
            fun n(k: String) = stats[k]?.jsonPrimitive?.content?.toDoubleOrNull()?.toLong()
            return RcloneProgress(n("bytes") ?: 0, n("totalBytes") ?: 0, n("speed") ?: 0, n("eta"))
        }

        /** The last error rclone logged, without secrets (rclone never logs tokens or passwords). */
        fun lastError(stderr: String): String? = stderr.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
            .map { l -> if (l.startsWith("{")) runCatching { Json.parseToJsonElement(l).jsonObject["msg"]?.jsonPrimitive?.content }.getOrNull() ?: l else l }
            .lastOrNull { it.contains("ERROR", true) || it.contains("Failed", true) || it.contains("error", true) }
            ?.substringAfter("ERROR : ")?.take(300)
    }
}
