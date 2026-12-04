package com.moni.cloudmerge.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moni.cloudmerge.core.net.Backoff
import com.moni.cloudmerge.data.auth.GoogleAuthManager
import com.moni.cloudmerge.data.db.AccountEntity
import com.moni.cloudmerge.data.db.AppDatabase
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.drive.TokenProvider
import com.moni.cloudmerge.data.repo.APP_PROP_ENCRYPTED
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.repo.CloudFileRepository
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.data.serve.VirtualFs
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.data.transfer.TransferRepository
import com.moni.cloudmerge.data.transfer.TransferScheduler
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** The path tree used by the Files app and WebDAV, against the fake Drive and real repositories. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class VirtualFsTest {
    private lateinit var server: MockWebServer
    private lateinit var fake: FakeDrive
    private lateinit var db: AppDatabase
    private lateinit var fs: VirtualFs
    private lateinit var context: Context

    @Before fun setUp() = runTest {
        context = ApplicationProvider.getApplicationContext()
        server = MockWebServer(); fake = FakeDrive { server.url("/") }; server.dispatcher = fake; server.start()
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
        fs = VirtualFs(cloud, accounts, api, TransferRepository(db.transfers(), api, local, settings, TransferScheduler(context, settings)), local)
        for (a in listOf("a@x.com", "b@x.com")) db.accounts().upsert(AccountEntity(a, a, a, null, 15L shl 30, 0, 0, 0, 1, "OK", addedAt = 0))
    }

    @After fun tearDown() { db.close(); server.close() }

    private val folder = "application/vnd.google-apps.folder"

    @Test fun rootsListAccountsAndUnified() = runTest {
        assertEquals(listOf("/Unified Drive", "/a@x.com", "/b@x.com"), fs.list("/").map { it.path })
        assertTrue(fs.stat("/a@x.com")!!.isDir)
        assertNull(fs.stat("/nobody@x.com"))
    }

    @Test fun unifiedMergesFoldersAndDisambiguatesSameNamedFiles() = runTest {
        val pa = fake.add("a@x.com", "Photos", ByteArray(0), folder)
        val pb = fake.add("b@x.com", "Photos", ByteArray(0), folder)
        fake.add("a@x.com", "x.jpg", "AAAA".toByteArray(), "image/jpeg", parent = pa.id)
        fake.add("b@x.com", "x.jpg", "BBBBBB".toByteArray(), "image/jpeg", parent = pb.id)
        fake.add("b@x.com", "only-b.txt", "hi".toByteArray(), "text/plain", parent = pb.id)
        fake.add("a@x.com", "Report", ByteArray(0), "application/vnd.google-apps.document", parent = pa.id)
        fake.files.values.first { it.name == "only-b.txt" }.let { fake.files[it.id] = it } // keep
        fake.add("a@x.com", "secret.bin.cme", "zz".toByteArray(), parent = pa.id).let {
            fake.files[it.id] = FakeDrive.File(it.id, it.account, it.name, it.mime, it.bytes, it.parents, appProperties = mapOf(APP_PROP_ENCRYPTED to "1"))
        }

        assertEquals(listOf("Photos"), fs.list("/Unified Drive").map { it.name })
        val names = fs.list("/Unified Drive/Photos").map { it.name }.sorted()
        assertEquals("Google Docs and encrypted files are hidden; duplicates get the account",
            listOf("only-b.txt", "x [a@x.com].jpg", "x [b@x.com].jpg"), names)

        val b = fs.stat("/Unified Drive/Photos/x [b@x.com].jpg")!!
        assertEquals(6, b.size)
        assertEquals("BBB", fs.open(b, 0, 2).use { String(it.readBytes()) })
        assertEquals("BBBB", fs.open(b, 2, null).use { String(it.readBytes()) })
    }

    @Test fun accountPathsResolveFoldersByName() = runTest {
        val docs = fake.add("a@x.com", "Docs", ByteArray(0), folder)
        val inner = fake.add("a@x.com", "2026", ByteArray(0), folder, parent = docs.id)
        fake.add("a@x.com", "tax.pdf", "%PDF".toByteArray(), "application/pdf", parent = inner.id)
        assertEquals(listOf("/a@x.com/Docs/2026/tax.pdf"), fs.list("/a@x.com/Docs/2026").map { it.path })
        assertEquals(4, fs.stat("/a@x.com/Docs/2026/tax.pdf")!!.size)

        fs.rename("/a@x.com/Docs/2026/tax.pdf", "tax-2026.pdf")
        assertEquals("tax-2026.pdf", fake.files.values.single { it.mime == "application/pdf" }.name)
        fs.delete("/a@x.com/Docs/2026/tax-2026.pdf")
        assertTrue("deletes go to Drive trash", fake.files.values.single { it.mime == "application/pdf" }.trashed)
    }

    @Test fun uploadsAreQueuedFromAPrivateTempFile() = runTest {
        val temp: File = fs.newUploadFile("hello.txt").apply { writeText("hi") }
        assertTrue(LocalFileRepository(context).isInboxCopy(android.net.Uri.fromFile(temp).toString()))
        val id = fs.upload("/a@x.com/Inbox/hello.txt", temp, "text/plain")
        val job = db.transfers().get(id)!!
        assertEquals("hello.txt", job.name)
        assertEquals("a@x.com", job.destAccountId)
        assertEquals("created on demand", "Inbox", fake.files[job.destParentRef]!!.name)
        assertEquals("SERVE", job.origin)
    }
}
