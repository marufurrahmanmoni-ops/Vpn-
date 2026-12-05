package com.moni.cloudmerge.domain.media

import java.time.Instant
import java.time.ZoneId

/** One photo or video in the phone's media library (MediaStore). */
data class MediaEntry(
    val id: Long,
    val uri: String,              // content:// URI to read the original bytes
    val name: String,
    val mime: String,
    val size: Long,
    val dateTaken: Long,          // epoch ms (falls back to date added)
    val modified: Long,           // epoch ms
    val bucket: String,           // album folder on the phone, e.g. "Camera", "Screenshots"
    val isVideo: Boolean,
)

/** Where a photo is backed up. [key] is stored with each record. */
sealed interface BackupTarget {
    val key: String
    /** The Unified Drive (CloudMerge picks the account). */
    data object Drive : BackupTarget { override val key = "DRIVE" }
    /** One account's Google Photos library. */
    data class Photos(val accountId: String) : BackupTarget { override val key = "PHOTOS:" + accountId.lowercase() }
}

/** What has already happened to one media item for one target. */
data class MediaRecord(val mediaId: Long, val target: String, val size: Long, val modified: Long, val state: State, val transferId: Long?) {
    /** SKIPPED: refused for good (for example a format Google Photos doesn't take); not retried. */
    enum class State { QUEUED, DONE, FAILED, SKIPPED }
}

data class CameraBackupConfig(
    val includeVideos: Boolean = true,
    /** Phone albums to back up; empty = all. */
    val buckets: Set<String> = emptySet(),
    /** Only items taken at or after this time (0 = everything already on the phone too). */
    val since: Long = 0,
    val drive: Boolean = true,
    val photosAccountId: String? = null,
    /** Google Photos refuses larger files (200 MB photos, 20 GB videos). */
    val photosMaxImageBytes: Long = 200L * 1024 * 1024,
    val photosMaxVideoBytes: Long = 20L * 1024 * 1024 * 1024,
)

/**
 * Pure decisions for automatic photo backup (like Google Photos' "Backup"): which items still
 * need to go to which target, and where they go in the Unified Drive.
 */
object CameraBackupPlanner {

    fun targets(cfg: CameraBackupConfig): List<BackupTarget> = buildList {
        if (cfg.drive) add(BackupTarget.Drive)
        cfg.photosAccountId?.let { add(BackupTarget.Photos(it)) }
    }

    fun selected(cfg: CameraBackupConfig, e: MediaEntry): Boolean =
        (cfg.includeVideos || !e.isVideo) &&
            (cfg.buckets.isEmpty() || e.bucket in cfg.buckets) &&
            e.dateTaken >= cfg.since && e.size > 0

    fun fitsPhotos(cfg: CameraBackupConfig, e: MediaEntry): Boolean =
        e.size <= if (e.isVideo) cfg.photosMaxVideoBytes else cfg.photosMaxImageBytes

    /**
     * True when [e] must be (re)sent to a target. Done items are skipped unless the file changed
     * (an edited photo is backed up again). A queued Drive item is left to the transfer queue
     * unless that transfer has [transferFinishedWithoutSuccess]. Failed items are retried.
     */
    fun needs(record: MediaRecord?, e: MediaEntry, transferFinishedWithoutSuccess: (Long) -> Boolean = { false }): Boolean = when {
        record == null -> true
        record.size != e.size || record.modified != e.modified -> true
        record.state == MediaRecord.State.DONE || record.state == MediaRecord.State.SKIPPED -> false
        record.state == MediaRecord.State.FAILED -> true
        else -> record.transferId == null || transferFinishedWithoutSuccess(record.transferId)
    }

    data class Work(val target: BackupTarget, val entry: MediaEntry)

    fun plan(
        cfg: CameraBackupConfig,
        media: List<MediaEntry>,
        records: Map<Pair<Long, String>, MediaRecord>,
        transferFinishedWithoutSuccess: (Long) -> Boolean = { false },
    ): List<Work> {
        val targets = targets(cfg)
        return media.asSequence()
            .filter { selected(cfg, it) }
            .sortedBy { it.dateTaken } // oldest first, like Google Photos
            .flatMap { e ->
                targets.asSequence()
                    .filter { t -> t !is BackupTarget.Photos || fitsPhotos(cfg, e) }
                    .filter { t -> needs(records[e.id to t.key], e, transferFinishedWithoutSuccess) }
                    .map { Work(it, e) }
            }.toList()
    }

    /** Unified Drive folder for an item: `<root>/<year>/<month>`, by the date it was taken. */
    fun drivePath(root: String, e: MediaEntry, zone: ZoneId = ZoneId.systemDefault()): List<String> {
        val d = Instant.ofEpochMilli(e.dateTaken).atZone(zone)
        return root.split('/').filter { it.isNotBlank() } + d.year.toString() + "%02d".format(d.monthValue)
    }
}
