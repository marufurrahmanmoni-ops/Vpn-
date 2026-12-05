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
import com.moni.cloudmerge.data.db.SyncStateEntity
import com.moni.cloudmerge.data.db.SyncTaskEntity
import com.moni.cloudmerge.data.db.TransferEntity
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.drive.TokenProvider
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.repo.CloudFileRepository
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.data.sync.SyncRepository
import com.moni.cloudmerge.data.transfer.TransferEngine
import com.moni.cloudmerge.data.transfer.TransferRepository
import com.moni.cloudmerge.data.transfer.TransferScheduler
import com.moni.cloudmerge.domain.allocation.AllocationEngine
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * Sync bookkeeping with the real transfer engine and a fake Drive: a changed file is uploaded,
 * verified, and only then the old Drive version is trashed; failed transfers reset the path.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class SyncBookkeepingTest {
    private lateinit var server: MockWebServer
    private lateinit var fake: FakeDrive
    private lateinit var db: AppDatabase
    private lateinit var engine: TransferEngine
    private lateinit var sync: SyncRepository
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
        val local = LocalFileRepository(context)
        val cloud = CloudFileRepository(api, db.files(), db.accounts())
        val accounts = AccountRepository(db.accounts(), db.files(), db.transfers(), api, GoogleAuthManager(context, db.accounts(), noOwnClient()), settings)
        engine = TransferEngine(api, cloud, local, accounts, db.transfers(), db.chunks(), settings, FileKeyStore(context, KeystoreCipher()), Throttle(), AllocationEngine())
        sync = SyncRepository(context, db.sync(), db.transfers(), local, cloud, api, TransferRepository(db.transfers(), api, local, settings, TransferScheduler(context, settings)))
    }

    @After fun tearDown() { db.close(); server.close() }

    private suspend fun task(): Long {
        db.accounts().upsert(AccountEntity("a@x.com", "a@x.com", "A", null, 15L shl 30, 0, 0, 0, 0, "OK", addedAt = 0))
        return db.sync().insertTask(SyncTaskEntity(name = "t", localTreeUri = "content://none/tree/x", localLabel = "x", accountId = "a@x.com",
            remoteFolderId = "root", remoteLabel = "/", direction = "UPLOAD", mode = "COPY", createdAt = 0))
    }

    private suspend fun uploadJob(file: File) = db.transfers().insert(TransferEntity(
        operation = "COPY", sourceType = "LOCAL", sourceAccountId = null, sourceRef = Uri.fromFile(file).toString(), sourceParentRef = null, sourceTreeUri = null,
        name = file.name, mimeType = "text/plain", totalBytes = file.length(), destType = "DRIVE", destAccountId = "a@x.com", destParentRef = "root",
        status = "QUEUED", createdAt = 0, updatedAt = 0, origin = SyncRepository.ORIGIN))

    @Test fun changedFileReplacesOldDriveVersionOnlyAfterVerifiedUpload() = runTest {
        val taskId = task()
        val old = fake.add("a@x.com", "notes.txt", "old".toByteArray())
        val file = File(context.cacheDir, "notes.txt").apply { writeText("new content") }
        val jobId = uploadJob(file)
        db.sync().upsertState(SyncStateEntity(taskId, "notes.txt", synced = true, localSize = 3, localModified = 1, remoteId = old.id, remoteMd5 = "x",
            pendingTransferId = jobId, pendingKind = "UPLOAD", pendingLocalSize = file.length(), pendingLocalModified = file.lastModified(), replaceRef = old.id))

        // Before the transfer ran, nothing changes and the old version is untouched.
        sync.onTransferCompleted(jobId)
        assertFalse(fake.files.getValue(old.id).trashed)

        engine.execute(db.transfers().get(jobId)!!)
        sync.onTransferCompleted(jobId)

        val uploaded = fake.files.values.single { it.name == "notes.txt" && !it.trashed }
        assertEquals("new content", uploaded.bytes.decodeToString())
        assertTrue("old version goes to Drive trash", fake.files.getValue(old.id).trashed)
        val state = db.sync().states(taskId).single()
        assertTrue(state.synced)
        assertEquals(uploaded.id, state.remoteId)
        assertEquals(file.length(), state.localSize)
        assertNull("Drive side is adopted at the next scan", state.remoteMd5)
        assertNull(state.pendingTransferId)
    }

    @Test fun failedTransferClearsNewPathAndKeepsSyncedBaseline() = runTest {
        val taskId = task()
        val fresh = uploadJob(File(context.cacheDir, "new.txt").apply { writeText("x") })
        val edit = uploadJob(File(context.cacheDir, "edit.txt").apply { writeText("y") })
        db.transfers().setStatus(fresh, "FAILED", "boom", 0)
        db.transfers().setStatus(edit, "CANCELLED", null, 0)
        db.sync().upsertState(SyncStateEntity(taskId, "new.txt", pendingTransferId = fresh, pendingKind = "UPLOAD"))
        db.sync().upsertState(SyncStateEntity(taskId, "edit.txt", synced = true, localSize = 1, localModified = 1, remoteId = "r", remoteMd5 = "m",
            pendingTransferId = edit, pendingKind = "UPLOAD", replaceRef = "r"))

        fake.add("a@x.com", "edit.txt", "on drive".toByteArray())
        // The phone folder has no document provider here, so it scans as empty. Copy mode never deletes,
        // and a phone-side file that is missing is not re-downloaded by an upload task.
        val run = sync.run(taskId)!!
        assertNull(run.error)
        assertEquals(0, run.uploads + run.downloads + run.deletions)

        val states = db.sync().states(taskId).associateBy { it.path }
        assertNull("never-synced path is forgotten, so it is planned again", states["new.txt"])
        val kept = states.getValue("edit.txt")
        assertTrue(kept.synced)
        assertEquals("r", kept.remoteId)
        assertNull(kept.pendingTransferId)
        assertNull(kept.replaceRef)
        assertEquals("↑0 ↓0", db.sync().task(taskId)!!.lastResult)
        assertFalse(fake.files.values.any { it.trashed })
    }

    @Test fun downloadThatCannotReplaceTheOldFileKeepsBothAndForgetsBaseline() = runTest {
        val taskId = task()
        val oldFile = File(context.cacheDir, "doc.txt").apply { writeText("old") }
        val newFile = File(context.cacheDir, "doc (1).txt").apply { writeText("new") }
        val jobId = db.transfers().insert(TransferEntity(
            operation = "COPY", sourceType = "DRIVE", sourceAccountId = "a@x.com", sourceRef = "f1", sourceParentRef = null, sourceTreeUri = null,
            name = "doc.txt", mimeType = "text/plain", totalBytes = 3, destType = "LOCAL", destAccountId = null, destParentRef = "p",
            status = "COMPLETED", resultRef = Uri.fromFile(newFile).toString(), createdAt = 0, updatedAt = 0, origin = SyncRepository.ORIGIN))
        db.sync().upsertState(SyncStateEntity(taskId, "doc.txt", synced = true, localSize = 3, localModified = 1, remoteId = "f1", remoteMd5 = "m",
            pendingTransferId = jobId, pendingKind = "DOWNLOAD", pendingRemoteId = "f1", pendingRemoteMd5 = "m2", replaceRef = Uri.fromFile(oldFile).toString()))

        sync.onTransferCompleted(jobId)

        // file:// documents can be deleted but not renamed through the document API: the new copy stays,
        // and the baseline is dropped so the next run copies instead of deleting anything.
        assertTrue(newFile.exists())
        assertTrue(db.sync().states(taskId).isEmpty())
    }
}
