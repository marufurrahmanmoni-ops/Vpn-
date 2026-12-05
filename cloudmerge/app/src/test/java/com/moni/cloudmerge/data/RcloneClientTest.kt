package com.moni.cloudmerge.data

import com.moni.cloudmerge.data.rclone.RcloneClient
import com.moni.cloudmerge.data.rclone.RcloneException
import com.moni.cloudmerge.data.rclone.RcloneProgress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections

/**
 * Runs the real rclone program (the host build from tools/build-rclone.sh) against its local and
 * in-memory backends. Skipped when the binary has not been built.
 */
class RcloneClientTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var rc: RcloneClient
    private lateinit var config: File
    private val password = "test-password-1234"

    @Before fun setUp() {
        val bin = System.getProperty("rclone.test.binary")?.let(::File)
        assumeTrue("rclone host binary not built (tools/build-rclone.sh build/rclone host)", bin != null && bin.canExecute())
        config = File(tmp.root, "conf/rclone.conf")
        rc = RcloneClient(bin!!, config, { password }, tmp.newFolder("work"))
    }

    @Test fun versionIsThePinnedRelease() = runBlocking {
        assertEquals("rclone v1.76.0", rc.version())
    }

    @Test fun configIsEncryptedAndPasswordsAreNeverStoredInPlainText() = runBlocking {
        rc.ensureEncryptedConfig()
        assertTrue(config.readText().contains("RCLONE_ENCRYPT_V0:"))
        rc.createRemote("box1", "sftp", mapOf("host" to "example.invalid", "user" to "me", "pass" to "hunter2-plain"))
        val text = config.readText()
        assertTrue("still encrypted after adding a remote", text.contains("RCLONE_ENCRYPT_V0:"))
        assertFalse(text.contains("hunter2-plain")); assertFalse(text.contains("example.invalid"))
        assertEquals(listOf("box1" to "sftp"), rc.remotes().map { it.name to it.type })
        // Readable only with the Keystore password.
        val wrong = RcloneClient(File(System.getProperty("rclone.test.binary")!!), config, { "wrong" }, tmp.newFolder("w2"))
        try { wrong.remotes(); fail("wrong password must not open the config") } catch (_: RcloneException) {}
        rc.deleteRemote("box1")
        assertTrue(rc.remotes().isEmpty())
    }

    @Test fun browseCopyRenameDeleteOnALocalRemote() = runBlocking {
        val root = tmp.newFolder("cloud")
        rc.createRemote("loc", "alias", mapOf("remote" to root.absolutePath))
        rc.mkdir("loc", "Photos/2026")
        val src = File(tmp.root, "big.bin").apply { writeBytes(ByteArray(3 * 1024 * 1024) { (it % 251).toByte() }) }
        val seen = Collections.synchronizedList(mutableListOf<RcloneProgress>())
        rc.copyFile(src.absolutePath, RcloneClient.target("loc", "/Photos/2026/big.bin")) { seen += it }
        assertTrue(File(root, "Photos/2026/big.bin").readBytes().contentEquals(src.readBytes()))
        assertTrue("progress reported", seen.isNotEmpty())
        assertEquals(src.length(), seen.last().totalBytes)

        val top = rc.list("loc", "")
        assertEquals(listOf("Photos"), top.map { it.name }); assertTrue(top.single().isDir)
        val files = rc.list("loc", "Photos/2026")
        assertEquals(src.length(), files.single().size)
        assertTrue(files.single().modified > 0)

        rc.rename("loc", "Photos/2026/big.bin", "Photos/2026/renamed.bin")
        assertEquals(listOf("renamed.bin"), rc.list("loc", "Photos/2026").map { it.name })
        val back = File(tmp.root, "back.bin")
        rc.copyFile(RcloneClient.target("loc", "Photos/2026/renamed.bin"), back.absolutePath)
        assertTrue(back.readBytes().contentEquals(src.readBytes()))
        rc.deleteFile("loc", "Photos/2026/renamed.bin")
        assertTrue(rc.list("loc", "Photos/2026").isEmpty())
    }

    @Test fun aboutReportsSpace() = runBlocking {
        rc.createRemote("loc", "alias", mapOf("remote" to tmp.newFolder("c").absolutePath))
        val a = rc.about("loc")
        assertNotNull(a.total); assertNotNull(a.free)
    }

    @Test fun failuresBecomeReadableErrors() = runBlocking {
        rc.createRemote("loc", "alias", mapOf("remote" to tmp.newFolder("c").absolutePath))
        try { rc.deleteFile("loc", "missing.txt"); fail() } catch (e: RcloneException) {
            assertTrue(e.exitCode != 0); assertTrue(e.message!!.isNotBlank())
        }
        try { rc.createRemote("bad name!", "alias", emptyMap()); fail() } catch (_: IllegalArgumentException) {}
    }

    @Test fun parsesStatsAndErrors() {
        val p = RcloneClient.parseProgress("""{"level":"notice","msg":"x","stats":{"bytes":1048576,"totalBytes":4194304,"speed":524288.5,"eta":6}}""")!!
        assertEquals(RcloneProgress(1048576, 4194304, 524288, 6), p)
        assertNull(RcloneClient.parseProgress("plain line"))
        assertEquals("Failed to copy: not found", RcloneClient.lastError("""{"level":"error","msg":"Failed to copy: not found"}"""))
        assertTrue(RcloneClient.AUTH_URL_RE.containsMatchIn("go to http://127.0.0.1:53682/auth?state=Ab_c-1 now"))
    }
}
