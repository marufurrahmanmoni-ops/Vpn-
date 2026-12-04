package com.moni.cloudmerge.data

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moni.cloudmerge.core.crypto.KeystoreCipher
import com.moni.cloudmerge.core.net.Backoff
import com.moni.cloudmerge.core.net.Throttle
import com.moni.cloudmerge.data.auth.GoogleAuthManager
import com.moni.cloudmerge.data.crypto.FileKeyStore
import com.moni.cloudmerge.data.db.AccountEntity
import com.moni.cloudmerge.data.db.AppDatabase
import com.moni.cloudmerge.data.db.TransferEntity
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.drive.TokenProvider
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.repo.CloudFileRepository
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.data.transfer.TransferEngine
import com.moni.cloudmerge.domain.allocation.AllocationEngine
import com.moni.cloudmerge.domain.transfer.VerificationFailed
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import kotlin.random.Random

/**
 * End-to-end: the real TransferEngine, Room database and Drive client, with a fake Drive server.
 * Verifies the data-safety rules: uploads are checksum-verified, and a move never removes the
 * source unless the destination copy was verified.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class TransferEngineIntegrationTest {
    private lateinit var server: MockWebServer
    private lateinit var fake: FakeDrive
    private lateinit var db: AppDatabase
    private lateinit var engine: TransferEngine
    private lateinit var context: Context

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        server = MockWebServer()
        fake = FakeDrive { server.url("/") }
        server.dispatcher = fake
        server.start()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val tokens = object : TokenProvider {
            override suspend fun accessToken(accountId: String) = "tok-$accountId"
            override suspend fun invalidate(accountId: String, token: String) = Unit
        }
        val api = DriveApi(OkHttpClient(), tokens, server.url("/"), Backoff(maxAttempts = 2), sleeper = {})
        val settings = SettingsRepository(context)
        val accounts = AccountRepository(db.accounts(), db.files(), db.transfers(), api, GoogleAuthManager(context, db.accounts(), noOwnClient()), settings)
        engine = TransferEngine(api, CloudFileRepository(api, db.files(), db.accounts()), LocalFileRepository(context), accounts,
            db.transfers(), db.chunks(), settings, FileKeyStore(context, KeystoreCipher()), Throttle(), AllocationEngine())
    }

    @After fun tearDown() { db.close(); server.close() }

    private fun job(op: String, srcType: String, srcAccount: String?, ref: String, name: String, size: Long, destAccount: String) = TransferEntity(
        operation = op, sourceType = srcType, sourceAccountId = srcAccount, sourceRef = ref, sourceParentRef = null, sourceTreeUri = null,
        name = name, mimeType = "application/octet-stream", totalBytes = size, destType = "DRIVE", destAccountId = destAccount, destParentRef = "root",
        status = "QUEUED", createdAt = 0, updatedAt = 0)

    private suspend fun insert(j: TransferEntity) = db.transfers().get(db.transfers().insert(j))!!

    private suspend fun addAccount(id: String) = db.accounts().upsert(AccountEntity(id, id, id, null, 15L shl 30, 0, 0, 0, 0, "OK", addedAt = 0))

    @Test fun localFileUploadIsVerifiedAndCompleted() = runTest {
        val data = Random(1).nextBytes(700_000) // > 2 resumable chunks of 256 KiB
        val file = File(context.cacheDir, "upload.bin").apply { writeBytes(data) }
        val j = insert(job("COPY", "LOCAL", null, Uri.fromFile(file).toString(), "upload.bin", data.size.toLong(), "b@x.com"))
        engine.execute(j)
        val stored = fake.files.values.single { it.account == "b@x.com" }
        assertArrayEquals(data, stored.bytes)
        assertEquals("COMPLETED", db.transfers().get(j.id)!!.status)
        assertTrue(file.exists()) // COPY keeps the source
    }

    @Test fun sharedInboxCopyIsRemovedAfterUpload() = runTest {
        val local = LocalFileRepository(context)
        val shared = File(context.cacheDir, "shared.txt").apply { writeText("hello from another app") }
        val item = local.importShared(Uri.fromFile(shared))!!
        val ref = (item.source as com.moni.cloudmerge.domain.model.FileSource.Local).documentUri
        assertTrue(local.isInboxCopy(ref))
        engine.execute(insert(job("COPY", "LOCAL", null, ref, item.name, item.size, "b@x.com")))
        assertEquals("hello from another app", fake.files.values.single().bytes.decodeToString())
        assertFalse(File(Uri.parse(ref).path!!).exists())
        assertTrue(shared.exists())
    }

    @Test fun corruptedUploadFailsAndMoveKeepsLocalSource() = runTest {
        fake.corruptUploads = true
        val file = File(context.cacheDir, "keep.bin").apply { writeBytes(Random(2).nextBytes(10_000)) }
        val j = insert(job("MOVE", "LOCAL", null, Uri.fromFile(file).toString(), "keep.bin", 10_000, "b@x.com"))
        try { engine.execute(j); fail("expected verification failure") } catch (_: VerificationFailed) {}
        assertTrue("local source must survive a failed move", file.exists())
    }

    @Test fun crossAccountMoveStreamsVerifiesThenTrashesSource() = runTest {
        val src = fake.add("a@x.com", "video.mp4", Random(3).nextBytes(300_000))
        engine.execute(insert(job("MOVE", "DRIVE", "a@x.com", src.id, "video.mp4", 300_000, "b@x.com")))
        val copy = fake.files.values.single { it.account == "b@x.com" }
        assertArrayEquals(src.bytes, copy.bytes)
        assertTrue("source goes to trash, not deleted", fake.files.getValue(src.id).trashed)
    }

    @Test fun crossAccountServerSideCopyRemovesTemporaryShare() = runTest {
        addAccount("a@x.com"); addAccount("b@x.com")
        val src = fake.add("a@x.com", "doc.pdf", Random(4).nextBytes(5000))
        engine.execute(insert(job("COPY", "DRIVE", "a@x.com", src.id, "doc.pdf", 5000, "b@x.com")))
        assertTrue(fake.log.any { it.startsWith("b@x.com POST") && it.endsWith("/copy") })
        assertFalse(fake.log.any { it.startsWith("b@x.com GET") && it.contains("alt=media") })
        assertTrue("temporary share removed", fake.files.getValue(src.id).sharedWith.isEmpty())
        assertFalse(fake.files.getValue(src.id).trashed)
    }

    @Test fun failedCrossAccountMoveNeverTouchesSource() = runTest {
        fake.corruptUploads = true
        val src = fake.add("a@x.com", "photo.jpg", Random(5).nextBytes(50_000))
        try { engine.execute(insert(job("MOVE", "DRIVE", "a@x.com", src.id, "photo.jpg", 50_000, "b@x.com"))); fail() } catch (_: VerificationFailed) {}
        val after = fake.files.getValue(src.id)
        assertFalse(after.trashed)
        assertArrayEquals(src.bytes, after.bytes)
    }
}

/** An own-client auth with nothing stored: every account uses the default token path. */
internal fun noOwnClient() = com.moni.cloudmerge.data.auth.OwnClientAuth(
    com.moni.cloudmerge.data.auth.LoopbackOAuth(OkHttpClient()),
    object : com.moni.cloudmerge.data.auth.SecretStore {
        override fun read(name: String): String? = null
        override fun write(name: String, value: String?) = Unit
        override fun names(prefix: String) = emptyList<String>()
    },
)
