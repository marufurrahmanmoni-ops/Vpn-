package com.moni.cloudmerge.data

import android.content.Context
import androidx.room.Room
import android.database.sqlite.SQLiteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moni.cloudmerge.core.net.Backoff
import com.moni.cloudmerge.data.auth.GoogleAuthManager
import com.moni.cloudmerge.data.db.AppDatabase
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.drive.TokenProvider
import com.moni.cloudmerge.data.repo.AccountRepository
import com.moni.cloudmerge.data.settings.SettingsRepository
import com.moni.cloudmerge.domain.model.DriveAccess
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Each account remembers whether it has whole-Drive or limited (drive.file) access. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class AccessLevelTest {
    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var repo: AccountRepository

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        server = MockWebServer(); server.dispatcher = FakeDrive { server.url("/") }; server.start()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val tokens = object : TokenProvider {
            override suspend fun accessToken(accountId: String) = "tok-a@x.com"
            override suspend fun invalidate(accountId: String, token: String) = Unit
        }
        val auth = GoogleAuthManager(context, db.accounts(), noOwnClient())
        val api = DriveApi(OkHttpClient(), tokens, server.url("/"), Backoff(maxAttempts = 2), sleeper = {})
        repo = AccountRepository(db.accounts(), db.files(), db.transfers(), api, auth, SettingsRepository(context))
    }

    @After fun tearDown() { db.close(); server.close() }

    @Test fun accessLevelIsStoredAndCanBeChanged() = runBlocking {
        val a = repo.addAuthorized("tok", null, DriveAccess.LIMITED)
        assertEquals(DriveAccess.LIMITED, a.access)
        assertEquals("LIMITED", db.accounts().get(a.id)!!.access)
        // Reconnecting with whole-Drive access keeps the account and upgrades it.
        assertEquals(DriveAccess.FULL, repo.addAuthorized("tok", null, DriveAccess.FULL).access)
        assertEquals(1, db.accounts().all().size)
    }

    /** Builds a version-3 database exactly as the exported Room schema describes it, then opens it with the current app. */
    @Test fun existingAccountsKeepWholeDriveAccessAfterTheUpgrade() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val schema = Json.parseToJsonElement(File("schemas/com.moni.cloudmerge.data.db.AppDatabase/3.json").readText()).jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath("migrate.db").apply { parentFile!!.mkdirs(); delete() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            for (e in schema["entities"]!!.jsonArray) {
                val t = e.jsonObject; val name = t["tableName"]!!.jsonPrimitive.content
                old.execSQL(t["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", name))
                t["indices"]?.jsonArray?.forEach { old.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", name)) }
            }
            schema["setupQueries"]!!.jsonArray.forEach { old.execSQL(it.jsonPrimitive.content) }
            old.version = 3
            old.execSQL("INSERT INTO accounts (id, email, displayName, photoUrl, quotaLimit, quotaUsage, usageInDrive, usageInTrash, quotaUpdatedAt, authState, preferred, excludedFromUnified, addedAt, lastSyncAt, changesPageToken, indexComplete, sortIndex) VALUES ('a@x.com','a@x.com','A',NULL,1,0,0,0,0,'OK',1,0,0,0,NULL,0,0)")
        }
        val upgraded = Room.databaseBuilder(context, AppDatabase::class.java, "migrate.db").allowMainThreadQueries().build()
        try {
            assertEquals("FULL", runBlocking { upgraded.accounts().get("a@x.com")!!.access })
        } finally { upgraded.close() }
    }
}
