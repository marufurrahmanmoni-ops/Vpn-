package com.moni.cloudmerge.domain.sync

/** Which way a sync task copies files. */
enum class SyncDirection { UPLOAD, DOWNLOAD, TWO_WAY }

/**
 * - COPY: add new and changed files to the destination; never delete anything.
 * - MIRROR: like COPY, and (only with `deleteExtras`) remove destination files that no longer exist
 *   in the source. Drive files go to Drive trash; phone files are deleted.
 * For TWO_WAY the mode is ignored; deletions are propagated only with `deleteExtras`.
 */
enum class SyncMode { COPY, MIRROR }

/** A file on the phone side, by path relative to the task's folder. */
data class LocalEntry(val path: String, val size: Long, val modified: Long, val ref: String)

/** A file on the Drive side. */
data class RemoteEntry(val path: String, val size: Long, val modified: Long, val md5: String?, val id: String)

/**
 * The state of a path after the last successful sync. A null side means "accept whatever is
 * there at the next scan" (set after a transfer whose exact result was not read back).
 */
data class Baseline(
    val path: String,
    val localSize: Long?, val localModified: Long?,
    val remoteId: String?, val remoteMd5: String?, val remoteSize: Long?, val remoteModified: Long?,
)

sealed interface SyncAction {
    val path: String
    /** Upload the phone file; [replaceRemoteId] is trashed only after the new upload is verified. */
    data class Upload(override val path: String, val local: LocalEntry, val replaceRemoteId: String?) : SyncAction
    /** Download the Drive file; [replaceLocalRef] is deleted only after the download is verified. */
    data class Download(override val path: String, val remote: RemoteEntry, val replaceLocalRef: String?) : SyncAction
    data class TrashRemote(override val path: String, val remote: RemoteEntry) : SyncAction
    data class DeleteLocal(override val path: String, val local: LocalEntry) : SyncAction
    /** Both sides changed since the last sync: nothing is touched, the user decides. */
    data class Conflict(override val path: String) : SyncAction
    /** Both sides exist and match: record them as the new baseline. */
    data class Adopt(override val path: String, val local: LocalEntry, val remote: RemoteEntry) : SyncAction
    /** Gone from both sides: drop the baseline. */
    data class Forget(override val path: String) : SyncAction
}

data class SyncPlan(val actions: List<SyncAction>) {
    val uploads get() = actions.filterIsInstance<SyncAction.Upload>()
    val downloads get() = actions.filterIsInstance<SyncAction.Download>()
    val deletions get() = actions.count { it is SyncAction.TrashRemote || it is SyncAction.DeleteLocal }
    val conflicts get() = actions.filterIsInstance<SyncAction.Conflict>()
}

/**
 * Decides what a sync run does. Pure and deterministic, so every rule is unit-tested.
 *
 * Change detection:
 * - Phone: size or modification time differs from the baseline.
 * - Drive: MD5 (or, for files without MD5, size and modification time) differs from the baseline.
 * - Without a baseline, two files of the same size are treated as equal (rclone's default
 *   "size only" check after a first run), so the first sync of folders that already match copies nothing.
 */
object SyncPlanner {

    fun plan(
        direction: SyncDirection,
        mode: SyncMode,
        deleteExtras: Boolean,
        local: List<LocalEntry>,
        remote: List<RemoteEntry>,
        baseline: List<Baseline>,
    ): SyncPlan {
        val l = local.associateBy { it.path }
        val r = remote.associateBy { it.path }
        val b = baseline.associateBy { it.path }
        val paths = (l.keys + r.keys + b.keys).toSortedSet()
        val actions = paths.mapNotNull { p ->
            when (direction) {
                SyncDirection.UPLOAD -> oneWay(p, l[p], r[p], b[p], mode, deleteExtras, upload = true)
                SyncDirection.DOWNLOAD -> oneWay(p, l[p], r[p], b[p], mode, deleteExtras, upload = false)
                SyncDirection.TWO_WAY -> twoWay(p, l[p], r[p], b[p], deleteExtras)
            }
        }
        return SyncPlan(actions)
    }

    fun localChanged(e: LocalEntry, base: Baseline?): Boolean {
        if (base == null) return true
        if (base.localSize == null || base.localModified == null) return false // adopt
        return e.size != base.localSize || e.modified != base.localModified
    }

    fun remoteChanged(e: RemoteEntry, base: Baseline?): Boolean {
        if (base == null) return true
        if (base.remoteId == null) return false // adopt
        if (e.id != base.remoteId) return true
        if (base.remoteMd5 == null && base.remoteModified == null) return false // adopt
        if (e.md5 != null && base.remoteMd5 != null) return !e.md5.equals(base.remoteMd5, ignoreCase = true)
        return e.size != base.remoteSize || e.modified != base.remoteModified
    }

    /** A side of the baseline was left open after a transfer: record what is there now. */
    private fun needsAdopt(base: Baseline) = base.localSize == null || base.localModified == null ||
        base.remoteId == null || (base.remoteMd5 == null && base.remoteModified == null)

    private fun oneWay(p: String, lo: LocalEntry?, re: RemoteEntry?, base: Baseline?, mode: SyncMode, deleteExtras: Boolean, upload: Boolean): SyncAction? {
        val mirrorDeletes = mode == SyncMode.MIRROR && deleteExtras
        if (upload) {
            return when {
                lo == null && re == null -> if (base != null) SyncAction.Forget(p) else null
                lo == null -> if (mirrorDeletes) SyncAction.TrashRemote(p, re!!) else null
                re == null -> SyncAction.Upload(p, lo, null)
                base == null -> if (lo.size == re.size) SyncAction.Adopt(p, lo, re) else SyncAction.Upload(p, lo, re.id)
                localChanged(lo, base) -> SyncAction.Upload(p, lo, re.id)
                // The destination was edited on Drive: a one-way sync makes it match the source again.
                remoteChanged(re, base) -> SyncAction.Upload(p, lo, re.id)
                else -> if (needsAdopt(base)) SyncAction.Adopt(p, lo, re) else null
            }
        }
        return when {
            lo == null && re == null -> if (base != null) SyncAction.Forget(p) else null
            re == null -> if (mirrorDeletes) SyncAction.DeleteLocal(p, lo!!) else null
            lo == null -> SyncAction.Download(p, re, null)
            base == null -> if (lo.size == re.size) SyncAction.Adopt(p, lo, re) else SyncAction.Download(p, re, lo.ref)
            remoteChanged(re, base) -> SyncAction.Download(p, re, lo.ref)
            localChanged(lo, base) -> SyncAction.Download(p, re, lo.ref)
            else -> if (needsAdopt(base)) SyncAction.Adopt(p, lo, re) else null
        }
    }

    private fun twoWay(p: String, lo: LocalEntry?, re: RemoteEntry?, base: Baseline?, deleteExtras: Boolean): SyncAction? = when {
        lo == null && re == null -> if (base != null) SyncAction.Forget(p) else null

        // Only on the phone.
        re == null -> when {
            base == null -> SyncAction.Upload(p, lo!!, null)                       // new on phone
            localChanged(lo!!, base) -> SyncAction.Upload(p, lo, null)              // deleted on Drive but edited on phone: edit wins
            deleteExtras -> SyncAction.DeleteLocal(p, lo)                           // deleted on Drive
            else -> null                                                            // keep, don't re-upload
        }

        // Only on Drive.
        lo == null -> when {
            base == null -> SyncAction.Download(p, re, null)
            remoteChanged(re, base) -> SyncAction.Download(p, re, null)
            deleteExtras -> SyncAction.TrashRemote(p, re)
            else -> null
        }

        else -> {
            val lc = localChanged(lo, base)
            val rc = remoteChanged(re, base)
            when {
                base == null -> if (lo.size == re.size) SyncAction.Adopt(p, lo, re) else SyncAction.Conflict(p)
                lc && rc -> SyncAction.Conflict(p)
                lc -> SyncAction.Upload(p, lo, re.id)
                rc -> SyncAction.Download(p, re, lo.ref)
                needsAdopt(base) -> SyncAction.Adopt(p, lo, re)
                else -> null
            }
        }
    }
}
