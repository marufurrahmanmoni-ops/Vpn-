package com.moni.cloudmerge.data

import com.moni.cloudmerge.data.backup.BackupPlanner
import com.moni.cloudmerge.data.db.BackupFolderEntity
import com.moni.cloudmerge.data.db.BackupRecordEntity
import com.moni.cloudmerge.data.repo.CloudFileRepository
import com.moni.cloudmerge.data.repo.LocalFileRepository
import com.moni.cloudmerge.domain.analysis.IndexedFile
import com.moni.cloudmerge.domain.analysis.Recommendation
import com.moni.cloudmerge.domain.analysis.StorageAnalyzer
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.domain.model.MimeKinds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PureLogicTest {
    private fun drive(acc: String, id: String, name: String, folder: Boolean = false) =
        FileItem("$acc/$id", name, if (folder) MimeKinds.FOLDER else "text/plain", folder, if (folder) -1 else 10, 1, FileSource.Drive(acc, id, "root"))

    @Test fun unifiedMergesSameNamedFoldersAndFlagsFileConflicts() {
        val merged = CloudFileRepository.mergeUnified(listOf(
            drive("a", "1", "Photos", true), drive("b", "2", "Photos", true), drive("b", "3", "Docs", true),
            drive("a", "4", "notes.txt"), drive("b", "5", "notes.txt"), drive("a", "6", "unique.txt"),
        ))
        val photos = merged.single { it.name == "Photos" }
        assertEquals(2, photos.mergedSources.size)
        assertEquals(2, merged.count { it.isFolder })
        assertTrue(merged.filter { it.name == "notes.txt" }.all { it.nameConflict })
        assertFalse(merged.single { it.name == "unique.txt" }.nameConflict)
    }

    @Test fun zipSlipPathsAreRejected() {
        assertNull(LocalFileRepository.safeZipPath("../evil"))
        assertNull(LocalFileRepository.safeZipPath("a/../../evil"))
        assertNull(LocalFileRepository.safeZipPath("/etc/passwd"))
        assertNull(LocalFileRepository.safeZipPath("C:\\Windows\\x"))
        assertNull(LocalFileRepository.safeZipPath("..\\evil"))
        assertEquals(listOf("a", "b", "c.txt"), LocalFileRepository.safeZipPath("a/./b//c.txt"))
    }

    @Test fun sanitizeFileNames() {
        assertEquals("a_b_c", LocalFileRepository.sanitize("a/b:c"))
        assertEquals("unnamed", LocalFileRepository.sanitize("   "))
        assertEquals(200, LocalFileRepository.sanitize("x".repeat(500)).length)
    }

    @Test fun backupIsIncrementalAndRespectsTypes() {
        val folder = BackupFolderEntity(treeUri = "t", label = "Camera", destUnifiedPath = "Backup", destAccountId = null, includeOther = false)
        val rec = BackupRecordEntity(1, "doc", "a.jpg", 100, 5, "acc", "id", null, 0)
        assertFalse(BackupPlanner.needsBackup(rec, 100, 5))
        assertTrue(BackupPlanner.needsBackup(rec, 101, 5))
        assertTrue(BackupPlanner.needsBackup(rec, 100, 6))
        assertTrue(BackupPlanner.needsBackup(null, 100, 5))
        val jpg = FileItem("k", "a.jpg", "image/jpeg", false, 1, 1, FileSource.Local("t", "d"))
        val zip = FileItem("k", "a.zip", "application/zip", false, 1, 1, FileSource.Local("t", "d"))
        assertTrue(BackupPlanner.include(folder, jpg))
        assertFalse(BackupPlanner.include(folder, zip))
        assertFalse(BackupPlanner.include(folder.copy(includeImages = false), jpg))
    }

    @Test fun analyzerFindsDuplicatesEmptyFoldersAndRecommends() {
        val big = 600L shl 20
        val files = listOf(
            IndexedFile("a", "f1", "root", "x.mp4", "video/mp4", big, "md5x", 1),
            IndexedFile("b", "f2", "root", "x copy.mp4", "video/mp4", big, "md5x", 2),
            IndexedFile("a", "f3", "root", "y.jpg", "image/jpeg", 100, "md5y", 3),
            IndexedFile("a", "d1", "root", "Empty", MimeKinds.FOLDER, -1, null, 4),
            IndexedFile("a", "d2", "root", "Full", MimeKinds.FOLDER, -1, null, 4),
            IndexedFile("a", "f4", "d2", "z.jpg", "image/jpeg", 100, "md5z", 5),
            IndexedFile("a", "t1", "root", "old.zip", "application/zip", 50, "md5t", 6, trashed = true),
        )
        val r = StorageAnalyzer.analyze(files, mapOf("a" to 0.95f, "b" to 0.1f))
        assertEquals(1, r.duplicates.size)
        assertTrue(r.duplicates.single().crossAccount)
        assertEquals(big, r.duplicates.single().reclaimable)
        assertEquals(listOf("d1"), r.emptyFolders.map { it.fileId })
        assertEquals(50L, r.trashBytes)
        assertEquals("f1", r.largest.first().fileId)
        assertTrue(r.recommendations.any { it is Recommendation.EmptyTrash })
        assertTrue(r.recommendations.any { it is Recommendation.ReviewLargeFiles && it.count == 2 })
        assertTrue(r.recommendations.any { it is Recommendation.AccountNearlyFull && it.accountId == "a" })
        assertEquals(4, r.totalFiles)
    }
}
