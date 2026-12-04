package com.moni.cloudmerge.domain

import com.moni.cloudmerge.domain.sync.Baseline
import com.moni.cloudmerge.domain.sync.LocalEntry
import com.moni.cloudmerge.domain.sync.RemoteEntry
import com.moni.cloudmerge.domain.sync.SyncAction
import com.moni.cloudmerge.domain.sync.SyncDirection
import com.moni.cloudmerge.domain.sync.SyncDirection.DOWNLOAD
import com.moni.cloudmerge.domain.sync.SyncDirection.TWO_WAY
import com.moni.cloudmerge.domain.sync.SyncDirection.UPLOAD
import com.moni.cloudmerge.domain.sync.SyncMode
import com.moni.cloudmerge.domain.sync.SyncMode.COPY
import com.moni.cloudmerge.domain.sync.SyncMode.MIRROR
import com.moni.cloudmerge.domain.sync.SyncPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPlannerTest {
    private fun l(p: String, size: Long = 10, mod: Long = 100) = LocalEntry(p, size, mod, "content://doc/$p")
    private fun r(p: String, size: Long = 10, md5: String = "m1", id: String = "id-$p", mod: Long = 500) = RemoteEntry(p, size, mod, md5, id)
    private fun synced(p: String, size: Long = 10, mod: Long = 100, md5: String = "m1", id: String = "id-$p") = Baseline(p, size, mod, id, md5, size, 500)

    private fun plan(dir: SyncDirection, mode: SyncMode = COPY, deletes: Boolean = false, local: List<LocalEntry> = emptyList(), remote: List<RemoteEntry> = emptyList(), base: List<Baseline> = emptyList()) =
        SyncPlanner.plan(dir, mode, deletes, local, remote, base).actions

    private inline fun <reified T : SyncAction> List<SyncAction>.only(): T { assertEquals(this.toString(), 1, size); assertTrue(this.toString(), this[0] is T); return this[0] as T }

    // ---- one-way: phone -> Drive ----

    @Test fun uploadNewFiles() {
        val a = plan(UPLOAD, local = listOf(l("a.jpg"), l("dir/b.jpg"))).map { it.path to it::class.simpleName }
        assertEquals(listOf("a.jpg" to "Upload", "dir/b.jpg" to "Upload"), a)
    }

    @Test fun firstRunWithMatchingFilesCopiesNothing() {
        plan(UPLOAD, local = listOf(l("a")), remote = listOf(r("a"))).only<SyncAction.Adopt>()
        plan(DOWNLOAD, local = listOf(l("a")), remote = listOf(r("a"))).only<SyncAction.Adopt>()
        plan(TWO_WAY, local = listOf(l("a")), remote = listOf(r("a"))).only<SyncAction.Adopt>()
    }

    @Test fun firstRunWithDifferentSizeReplacesInOneWayButConflictsInTwoWay() {
        val up = plan(UPLOAD, local = listOf(l("a", size = 11)), remote = listOf(r("a"))).only<SyncAction.Upload>()
        assertEquals("id-a", up.replaceRemoteId)
        val down = plan(DOWNLOAD, local = listOf(l("a", size = 11)), remote = listOf(r("a"))).only<SyncAction.Download>()
        assertEquals("content://doc/a", down.replaceLocalRef)
        plan(TWO_WAY, local = listOf(l("a", size = 11)), remote = listOf(r("a"))).only<SyncAction.Conflict>()
    }

    @Test fun unchangedFilesDoNothing() {
        for (d in SyncDirection.entries) assertEquals(d.name, emptyList<SyncAction>(), plan(d, local = listOf(l("a")), remote = listOf(r("a")), base = listOf(synced("a"))))
    }

    @Test fun changedLocalFileIsUploadedAndOldVersionReplaced() {
        val a = plan(UPLOAD, local = listOf(l("a", mod = 200)), remote = listOf(r("a")), base = listOf(synced("a"))).only<SyncAction.Upload>()
        assertEquals("id-a", a.replaceRemoteId)
    }

    @Test fun copyModeNeverDeletes() {
        assertEquals(emptyList<SyncAction>(), plan(UPLOAD, COPY, deletes = true, remote = listOf(r("gone")), base = listOf(synced("gone"))))
        assertEquals(emptyList<SyncAction>(), plan(DOWNLOAD, COPY, deletes = true, local = listOf(l("gone")), base = listOf(synced("gone"))))
    }

    @Test fun mirrorDeletesOnlyWhenSwitchedOn() {
        assertEquals(emptyList<SyncAction>(), plan(UPLOAD, MIRROR, deletes = false, remote = listOf(r("x"))))
        plan(UPLOAD, MIRROR, deletes = true, remote = listOf(r("x"))).only<SyncAction.TrashRemote>()
        plan(DOWNLOAD, MIRROR, deletes = true, local = listOf(l("x"))).only<SyncAction.DeleteLocal>()
    }

    @Test fun oneWayRestoresDestinationEditedOnTheOtherSide() {
        plan(UPLOAD, local = listOf(l("a")), remote = listOf(r("a", md5 = "edited")), base = listOf(synced("a"))).only<SyncAction.Upload>()
        plan(DOWNLOAD, local = listOf(l("a", mod = 999)), remote = listOf(r("a")), base = listOf(synced("a"))).only<SyncAction.Download>()
    }

    // ---- two-way ----

    @Test fun twoWayCopiesNewFilesBothWays() {
        val a = plan(TWO_WAY, local = listOf(l("phone.txt")), remote = listOf(r("drive.txt")))
        assertEquals(listOf("drive.txt" to "Download", "phone.txt" to "Upload"), a.map { it.path to it::class.simpleName })
    }

    @Test fun twoWayPropagatesEditsFromTheChangedSide() {
        plan(TWO_WAY, local = listOf(l("a", mod = 200)), remote = listOf(r("a")), base = listOf(synced("a"))).only<SyncAction.Upload>()
        plan(TWO_WAY, local = listOf(l("a")), remote = listOf(r("a", md5 = "m2")), base = listOf(synced("a"))).only<SyncAction.Download>()
        // Replaced on Drive by a different file id (e.g. re-uploaded from the web).
        plan(TWO_WAY, local = listOf(l("a")), remote = listOf(r("a", id = "new")), base = listOf(synced("a"))).only<SyncAction.Download>()
    }

    @Test fun twoWayConflictTouchesNothing() {
        val a = plan(TWO_WAY, deletes = true, local = listOf(l("a", mod = 200)), remote = listOf(r("a", md5 = "m2")), base = listOf(synced("a")))
        a.only<SyncAction.Conflict>()
    }

    @Test fun twoWayDeletionsNeedOptIn() {
        // Deleted on Drive, unchanged on the phone.
        assertEquals(emptyList<SyncAction>(), plan(TWO_WAY, deletes = false, local = listOf(l("a")), base = listOf(synced("a"))))
        plan(TWO_WAY, deletes = true, local = listOf(l("a")), base = listOf(synced("a"))).only<SyncAction.DeleteLocal>()
        // Deleted on the phone, unchanged on Drive.
        assertEquals(emptyList<SyncAction>(), plan(TWO_WAY, deletes = false, remote = listOf(r("a")), base = listOf(synced("a"))))
        plan(TWO_WAY, deletes = true, remote = listOf(r("a")), base = listOf(synced("a"))).only<SyncAction.TrashRemote>()
    }

    @Test fun twoWayEditBeatsDelete() {
        plan(TWO_WAY, deletes = true, local = listOf(l("a", mod = 300)), base = listOf(synced("a"))).only<SyncAction.Upload>()
        plan(TWO_WAY, deletes = true, remote = listOf(r("a", md5 = "m9")), base = listOf(synced("a"))).only<SyncAction.Download>()
    }

    @Test fun goneEverywhereForgetsBaseline() {
        for (d in SyncDirection.entries) plan(d, base = listOf(synced("a"))).only<SyncAction.Forget>()
    }

    @Test fun openBaselineSideIsAdoptedNotTransferred() {
        // After an upload completed: the Drive side was not read back yet (md5/modified unknown).
        val afterUpload = Baseline("a", 10, 100, "id-a", null, null, null)
        for (d in SyncDirection.entries) plan(d, local = listOf(l("a")), remote = listOf(r("a")), base = listOf(afterUpload)).only<SyncAction.Adopt>()
        // After a download completed: the phone side is open.
        val afterDownload = Baseline("a", null, null, "id-a", "m1", 10, 500)
        for (d in SyncDirection.entries) plan(d, local = listOf(l("a", mod = 12345)), remote = listOf(r("a")), base = listOf(afterDownload)).only<SyncAction.Adopt>()
    }

    @Test fun md5DecidesWhenPresentOtherwiseSizeAndTime() {
        // Same md5, different modified time on Drive (metadata touch): not a change.
        assertEquals(emptyList<SyncAction>(), plan(TWO_WAY, local = listOf(l("a")), remote = listOf(r("a", mod = 9999)), base = listOf(synced("a"))))
        val noMd5 = Baseline("a", 10, 100, "id-a", null, 10, 500)
        val remote = RemoteEntry("a", 10, 600, null, "id-a")
        plan(TWO_WAY, local = listOf(l("a")), remote = listOf(remote), base = listOf(noMd5)).only<SyncAction.Download>()
    }
}
