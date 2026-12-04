package com.moni.cloudmerge.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moni.cloudmerge.core.util.SafeLog
import com.moni.cloudmerge.data.db.AppDatabase
import com.moni.cloudmerge.data.db.CachedFileEntity
import com.moni.cloudmerge.data.db.TransferEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class RobolectricTest {
    private lateinit var db: AppDatabase

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun tearDown() = db.close()

    private fun job(name: String, status: String, dest: String = "acc1", total: Long = 100, done: Long = 0, dType: String = "UNIFIED", scheduled: Long = 0, priority: Int = 0) =
        TransferEntity(operation = "COPY", sourceType = "LOCAL", sourceAccountId = null, sourceRef = name, sourceParentRef = null, sourceTreeUri = null,
            name = name, mimeType = "text/plain", totalBytes = total, bytesDone = done, destType = dType, destAccountId = dest, destParentRef = "",
            status = status, createdAt = name.hashCode().toLong(), updatedAt = 0, scheduledAt = scheduled, priority = priority)

    @Test fun transferQueueQueries() = runTest {
        val dao = db.transfers()
        dao.insertAll(listOf(
            job("a", "QUEUED"), job("b", "QUEUED", scheduled = Long.MAX_VALUE / 2), job("c", "RUNNING", done = 40),
            job("d", "COMPLETED"), job("e", "FAILED"), job("f", "COMPLETED", dType = "LOCAL", total = 7), job("p", "QUEUED", priority = 5),
        ))
        assertEquals(listOf("p", "a"), dao.nextQueued(1000, 10).map { it.name })
        val pending = dao.pendingBytesByAccount().single()
        assertEquals("acc1", pending.accountId)
        assertEquals(100 + 100 + 60 + 100L, pending.bytes)
        val totals = dao.observeTotals().first()
        assertEquals(100L, totals.uploaded); assertEquals(7L, totals.downloaded); assertEquals(2, totals.completed); assertEquals(1, totals.failed)
        dao.requeueInterrupted()
        assertTrue(dao.nextQueued(1000, 10).any { it.name == "c" })
        dao.clearFinished()
        assertFalse(dao.observeAll().first().any { it.status == "COMPLETED" })
    }

    @Test fun cacheSearchEscapesWildcards() = runTest {
        fun f(id: String, name: String) = CachedFileEntity("a", id, "root", name, "text/plain", 1, 0, null, false, false, false, true, null, null,
            true, true, true, null, false, 0)
        db.files().upsertAll(listOf(f("1", "100% done.txt"), f("2", "100 percent.txt"), f("3", "a_b.txt"), f("4", "axb.txt")))
        assertEquals(listOf("1"), db.files().search("100\\%").map { it.fileId })
        assertEquals(listOf("3"), db.files().search("a\\_b").map { it.fileId })
        assertEquals(2, db.files().search("100").size)
    }

    @Test fun safeLogRedactsSecrets() {
        val s = SafeLog.redact("Authorization: Bearer ya29.a0AfB_secret123 url?upload_id=XYZ&x=1 access_token=abc user me.person@gmail.com")
        assertFalse(s.contains("secret123")); assertFalse(s.contains("XYZ")); assertFalse(s.contains("abc ")); assertFalse(s.contains("me.person"))
        assertTrue(s.contains("x=1"))
    }
}
