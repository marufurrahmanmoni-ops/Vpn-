package com.moni.cloudmerge.data

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.moni.cloudmerge.data.crypto.FileKeyStore
import com.moni.cloudmerge.core.crypto.KeystoreCipher
import com.moni.cloudmerge.core.net.Backoff
import com.moni.cloudmerge.core.net.Throttle
import com.moni.cloudmerge.data.auth.GoogleAuthManager
import com.moni.cloudmerge.data.auth.ScopeConsentRequired
import com.moni.cloudmerge.data.db.AccountEntity
import com.moni.cloudmerge.data.db.AppDatabase
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.drive.TokenProvider
import com.moni.cloudmerge.data.media.MediaSource
import com.moni.cloudmerge.data.media.PhotoBackupEngine
import com.moni.cloudmerge.data.media.PhotosException
import com.moni.cloudmerge.data.media.PhotosLibraryApi
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.repo.CloudFileRepository
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.data.transfer.TransferEngine
import com.moni.cloudmerge.data.transfer.TransferRepository
import com.moni.cloudmerge.data.transfer.TransferScheduler
import com.moni.cloudmerge.domain.allocation.AllocationEngine
import com.moni.cloudmerge.domain.media.CameraBackupConfig
import com.moni.cloudmerge.domain.media.MediaEntry
import com.moni.cloudmerge.domain.transfer.TransferStatus
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/** Fake Google Photos upload endpoints (resumable upload + batchCreate). */
class FakePhotos(private val base: () -> okhttp3.HttpUrl) : Dispatcher() {
    val uploads = ConcurrentHashMap<String, ByteArray>()       // upload token -> bytes
    val library = ConcurrentHashMap<String, Pair<String, ByteArray>>() // media id -> (name, bytes)
    val authHeaders = mutableListOf<String?>()
    var rejectNames: Set<String> = emptySet()
    var failFirstUploads = 0
    @Volatile private var n = 0

    override fun dispatch(request: RecordedRequest): MockResponse {
        authHeaders += request.headers["Authorization"]
        val path = request.url.encodedPath
        val cmd = request.headers["X-Goog-Upload-Command"]
        return when {
            path == "/v1/uploads" && cmd == "start" -> {
                require(request.headers["X-Goog-Upload-Protocol"] == "resumable")
                MockResponse.Builder().code(200).headers(Headers.headersOf("X-Goog-Upload-URL", base().resolve("/session/${++n}").toString())).build()
            }
            path.startsWith("/session/") && cmd == "upload, finalize" -> {
                if (failFirstUploads > 0) { failFirstUploads--; return MockResponse.Builder().code(503).build() }
                val token = "UT-" + path.substringAfterLast('/')
                uploads[token] = request.body!!.toByteArray()
                MockResponse.Builder().code(200).body(token).build()
            }
            path == "/v1/mediaItems:batchCreate" -> {
                val body = request.body!!.utf8()
                val token = Regex("\"uploadToken\":\"([^\"]+)\"").find(body)!!.groupValues[1]
                val name = Regex("\"fileName\":\"([^\"]+)\"").find(body)!!.groupValues[1]
                val json = if (name in rejectNames) """{"newMediaItemResults":[{"uploadToken":"$token","status":{"code":3,"message":"Failed: unsupported file"}}]}"""
                else {
                    val id = "M-$token"; library[id] = name to uploads.getValue(token)
                    """{"newMediaItemResults":[{"uploadToken":"$token","status":{"message":"Success"},"mediaItem":{"id":"$id"}}]}"""
                }
                MockResponse.Builder().code(200).body(json).build()
            }
            else -> MockResponse.Builder().code(404).build()
        }
    }
}

/**
 * Automatic photo backup end to end: a fake phone gallery, the real transfer queue and engine
 * against a fake Drive, and a fake Google Photos upload API.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class PhotoBackupTest {
    private lateinit var driveServer: MockWebServer
    private lateinit var photosServer: MockWebServer
    private lateinit var drive: FakeDrive
    private lateinit var photos: FakePhotos
    private lateinit var db: AppDatabase
    private lateinit var transferEngine: TransferEngine
    private lateinit var context: Context
    private val gallery = mutableListOf<MediaEntry>()
    private var photosConsent = true

    private val media = object : MediaSource {
        override fun scan(includeVideos: Boolean) = gallery.filter { includeVideos || !it.isVideo }
        override fun open(uri: String, offset: Long): InputStream = File(Uri.parse(uri).path!!).inputStream().also { it.skip(offset) }
    }

    private fun engine(withPhotos: Boolean = true): PhotoBackupEngine {
        val tokens = object : TokenProvider {
            override suspend fun accessToken(accountId: String) = "tok-$accountId"
            override suspend fun invalidate(accountId: String, token: String) = Unit
        }
        val photoTokens = object : TokenProvider {
            override suspend fun accessToken(accountId: String): String = if (photosConsent) "ptok-$accountId" else throw ScopeConsentRequired(accountId, PhotosLibraryApi.SCOPE)
            override suspend fun invalidate(accountId: String, token: String) = Unit
        }
        val api = DriveApi(OkHttpClient(), tokens, driveServer.url("/"), Backoff(maxAttempts = 2), sleeper = {})
        val settings = SettingsRepository(context)
        val local = LocalFileRepository(context)
        val accounts = AccountRepository(db.accounts(), db.files(), db.transfers(), api, GoogleAuthManager(context, db.accounts(), noOwnClient()), settings)
        transferEngine = TransferEngine(api, CloudFileRepository(api, db.files(), db.accounts()), local, accounts, db.transfers(), db.chunks(), settings,
            FileKeyStore(context, KeystoreCipher()), Throttle(), AllocationEngine())
        val transfers = TransferRepository(db.transfers(), api, local, settings, TransferScheduler(context, settings))
        val photosApi = PhotosLibraryApi(OkHttpClient(), photoTokens, photosServer.url("/"), Backoff(maxAttempts = 3), sleeper = {})
        return PhotoBackupEngine(media, db.media(), transfers, db.transfers(), if (withPhotos) photosApi else null) { 1_000 }
    }

    @Before fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        driveServer = MockWebServer(); drive = FakeDrive { driveServer.url("/") }; driveServer.dispatcher = drive; driveServer.start()
        photosServer = MockWebServer(); photos = FakePhotos { photosServer.url("/") }; photosServer.dispatcher = photos; photosServer.start()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        db.accounts().upsert(AccountEntity("a@x.com", "a@x.com", "A", null, 15L shl 30, 0, 0, 0, 1, "OK", addedAt = 0))
    }

    @After fun tearDown() { db.close(); driveServer.close(); photosServer.close() }

    private val march2026 = LocalDate.of(2026, 3, 9).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun photo(id: Long, name: String, bytes: ByteArray, video: Boolean = false, modified: Long = 5): MediaEntry {
        val f = File(context.cacheDir, name).apply { writeBytes(bytes) }
        return MediaEntry(id, Uri.fromFile(f).toString(), name, if (video) "video/mp4" else "image/jpeg", f.length(), march2026, modified, "Camera", video)
    }

    private suspend fun runQueue() {
        for (t in db.transfers().nextQueued(Long.MAX_VALUE, 1000)) {
            transferEngine.execute(t)
            db.transfers().get(t.id)  // engine marks it completed
            PhotoBackupEngineHolder.engine!!.onTransferCompleted(t.id)
        }
    }

    private object PhotoBackupEngineHolder { var engine: PhotoBackupEngine? = null }

    @Test fun newPhotosGoToDriveByMonthAndToGooglePhotos() = runBlocking {
        val eng = engine().also { PhotoBackupEngineHolder.engine = it }
        gallery += photo(1, "IMG_1.jpg", ByteArray(3000) { 1 })
        gallery += photo(2, "VID_2.mp4", ByteArray(5000) { 2 }, video = true)
        val cfg = CameraBackupConfig(photosAccountId = "a@x.com")

        val r = eng.run(cfg, "Photos")
        assertEquals(2, r.queuedToDrive); assertEquals(2, r.uploadedToPhotos); assertEquals(0, r.failed)
        assertEquals(setOf("IMG_1.jpg", "VID_2.mp4"), photos.library.values.map { it.first }.toSet())
        assertTrue(photos.library.values.first { it.first == "IMG_1.jpg" }.second.contentEquals(ByteArray(3000) { 1 }))
        assertTrue("photos uploads use the Photos token", photos.authHeaders.all { it == "Bearer ptok-a@x.com" })

        runQueue()
        val img = drive.files.values.single { it.name == "IMG_1.jpg" }
        val month = drive.files.getValue(img.parents.single()); val year = drive.files.getValue(month.parents.single())
        assertEquals("03", month.name); assertEquals("2026", year.name)
        assertEquals("Photos", drive.files.getValue(year.parents.single()).name)
        assertTrue(img.bytes.contentEquals(ByteArray(3000) { 1 }))
        assertTrue(db.media().all().all { it.state == "DONE" })

        // Nothing new: nothing happens.
        val again = eng.run(cfg, "Photos")
        assertEquals(0, again.queuedToDrive); assertEquals(0, again.uploadedToPhotos)
        assertEquals(2, photos.library.size)
    }

    @Test fun editedPhotoIsBackedUpAgain() = runBlocking {
        val eng = engine(withPhotos = false).also { PhotoBackupEngineHolder.engine = it }
        gallery += photo(1, "IMG_1.jpg", ByteArray(100) { 1 })
        eng.run(CameraBackupConfig(), "Photos"); runQueue()
        gallery[0] = photo(1, "IMG_1.jpg", ByteArray(120) { 3 }, modified = 9)
        assertEquals(1, eng.run(CameraBackupConfig(), "Photos").queuedToDrive)
    }

    @Test fun failedDriveTransferIsRequeuedButAQueuedOneIsNot() = runBlocking {
        val eng = engine(withPhotos = false)
        gallery += photo(1, "IMG_1.jpg", ByteArray(100) { 1 })
        assertEquals(1, eng.run(CameraBackupConfig(), "Photos").queuedToDrive)
        assertEquals("still queued", 0, eng.run(CameraBackupConfig(), "Photos").queuedToDrive)
        val t = db.transfers().nextQueued(Long.MAX_VALUE, 1000).single()
        db.transfers().setStatus(t.id, TransferStatus.FAILED.name, "boom", 0)
        assertEquals(1, eng.run(CameraBackupConfig(), "Photos").queuedToDrive)
    }

    @Test fun googlePhotosRefusalIsNotRetriedAndMissingConsentStopsQuietly() = runBlocking {
        val eng = engine()
        photos.rejectNames = setOf("weird.jpg")
        photos.failFirstUploads = 1 // a 503 is retried within the same run
        gallery += photo(1, "weird.jpg", ByteArray(10) { 1 })
        gallery += photo(2, "ok.jpg", ByteArray(10) { 2 })
        val cfg = CameraBackupConfig(drive = false, photosAccountId = "a@x.com")
        val r = eng.run(cfg, "Photos")
        assertEquals(1, r.uploadedToPhotos); assertEquals(1, r.failed)
        assertEquals("SKIPPED", db.media().all().single { it.name == "weird.jpg" }.state)
        assertEquals(0, eng.run(cfg, "Photos").failed)

        photosConsent = false
        gallery += photo(3, "new.jpg", ByteArray(10) { 3 })
        val r2 = eng.run(cfg, "Photos")
        assertTrue(r2.photosNeedsPermission); assertEquals(0, r2.uploadedToPhotos)
        assertFalse(db.media().all().any { it.name == "new.jpg" })
    }

    @Test fun photosApiReportsPerItemErrors() = runBlocking {
        val api = PhotosLibraryApi(OkHttpClient(), object : TokenProvider {
            override suspend fun accessToken(accountId: String) = "t"
            override suspend fun invalidate(accountId: String, token: String) = Unit
        }, photosServer.url("/"), Backoff(maxAttempts = 2), sleeper = {})
        photos.rejectNames = setOf("bad.png")
        val token = api.upload("a", "bad.png", "image/png", 3, { ByteArray(3).inputStream() })
        try { api.create("a", token, "bad.png"); fail() } catch (e: PhotosException) { assertTrue(e.message!!.contains("unsupported")) }
    }
}
