package com.moni.cloudmerge.domain

import com.moni.cloudmerge.domain.media.BackupTarget
import com.moni.cloudmerge.domain.media.CameraBackupConfig
import com.moni.cloudmerge.domain.media.CameraBackupPlanner
import com.moni.cloudmerge.domain.media.MediaEntry
import com.moni.cloudmerge.domain.media.MediaRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class CameraBackupPlannerTest {
    private fun e(id: Long, taken: Long = 1_000, size: Long = 10, video: Boolean = false, bucket: String = "Camera", modified: Long = 5) =
        MediaEntry(id, "content://media/$id", "IMG_$id.jpg", if (video) "video/mp4" else "image/jpeg", size, taken, modified, bucket, video)

    @Test fun everythingNewGoesToEveryTargetOldestFirst() {
        val cfg = CameraBackupConfig(photosAccountId = "A@x.com")
        val work = CameraBackupPlanner.plan(cfg, listOf(e(2, taken = 2_000), e(1, taken = 1_000)), emptyMap())
        assertEquals(listOf(1L to "DRIVE", 1L to "PHOTOS:a@x.com", 2L to "DRIVE", 2L to "PHOTOS:a@x.com"), work.map { it.entry.id to it.target.key })
    }

    @Test fun filtersVideosAlbumsDateAndEmptyFiles() {
        val cfg = CameraBackupConfig(includeVideos = false, buckets = setOf("Camera"), since = 1_500)
        val media = listOf(e(1, taken = 2_000), e(2, taken = 2_000, video = true), e(3, taken = 2_000, bucket = "WhatsApp"), e(4, taken = 1_000), e(5, taken = 2_000, size = 0))
        assertEquals(listOf(1L), CameraBackupPlanner.plan(cfg, media, emptyMap()).map { it.entry.id })
    }

    @Test fun doneAndSkippedAreLeftAloneUnlessTheFileChanged() {
        val cfg = CameraBackupConfig()
        val done = MediaRecord(1, "DRIVE", 10, 5, MediaRecord.State.DONE, 7)
        assertFalse(CameraBackupPlanner.needs(done, e(1)))
        assertFalse(CameraBackupPlanner.needs(done.copy(state = MediaRecord.State.SKIPPED), e(1)))
        assertTrue("edited photo", CameraBackupPlanner.needs(done, e(1, modified = 6)))
        assertTrue(CameraBackupPlanner.needs(done, e(1, size = 11)))
        assertTrue(CameraBackupPlanner.needs(done.copy(state = MediaRecord.State.FAILED), e(1)))
        assertEquals(0, CameraBackupPlanner.plan(cfg, listOf(e(1)), mapOf((1L to "DRIVE") to done)).size)
    }

    @Test fun queuedDriveItemsAreRequeuedOnlyWhenTheirTransferDidNotSucceed() {
        val queued = MediaRecord(1, "DRIVE", 10, 5, MediaRecord.State.QUEUED, 42)
        assertFalse(CameraBackupPlanner.needs(queued, e(1)) { false })
        assertTrue(CameraBackupPlanner.needs(queued, e(1)) { it == 42L })
        assertTrue(CameraBackupPlanner.needs(queued.copy(transferId = null), e(1)))
    }

    @Test fun googlePhotosSizeLimits() {
        val cfg = CameraBackupConfig(drive = false, photosAccountId = "a", photosMaxImageBytes = 100, photosMaxVideoBytes = 1000)
        val work = CameraBackupPlanner.plan(cfg, listOf(e(1, size = 101), e(2, size = 999, video = true), e(3, size = 100)), emptyMap())
        assertEquals(listOf(2L, 3L), work.map { it.entry.id }.sorted())
        assertTrue(work.all { it.target is BackupTarget.Photos })
    }

    @Test fun drivePathIsYearAndMonthTaken() {
        val taken = java.time.LocalDate.of(2026, 3, 9).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals(listOf("Photos", "Phone", "2026", "03"), CameraBackupPlanner.drivePath("/Photos/Phone/", e(1, taken = taken), ZoneOffset.UTC))
    }
}
