package com.moni.cloudmerge.domain.analysis

import com.moni.cloudmerge.domain.model.FileKind
import com.moni.cloudmerge.domain.model.MimeKinds

/** Minimal metadata needed for analysis (comes from the local metadata index). */
data class IndexedFile(
    val accountId: String,
    val fileId: String,
    val parentId: String?,
    val name: String,
    val mimeType: String,
    val size: Long,
    val md5: String?,
    val modifiedTime: Long,
    val trashed: Boolean = false,
) {
    val isFolder get() = mimeType == MimeKinds.FOLDER
}

data class DuplicateGroup(val md5: String, val size: Long, val files: List<IndexedFile>) {
    /** Space freed by keeping one copy. */
    val reclaimable: Long get() = size * (files.size - 1)
    val crossAccount: Boolean get() = files.map { it.accountId }.distinct().size > 1
}

data class AnalysisReport(
    val totalFiles: Int,
    val totalFolders: Int,
    val totalBytes: Long,
    val bytesByKind: Map<FileKind, Long>,
    val countByKind: Map<FileKind, Int>,
    val largest: List<IndexedFile>,
    val duplicates: List<DuplicateGroup>,
    val emptyFolders: List<IndexedFile>,
    val trashBytes: Long,
    val reclaimableBytes: Long,
    val recommendations: List<Recommendation>,
)

sealed interface Recommendation {
    val bytes: Long
    data class RemoveDuplicates(val groups: Int, override val bytes: Long) : Recommendation
    data class EmptyTrash(override val bytes: Long) : Recommendation
    data class ReviewLargeFiles(val count: Int, override val bytes: Long) : Recommendation
    data class RemoveEmptyFolders(val count: Int) : Recommendation { override val bytes = 0L }
    data class AccountNearlyFull(val accountId: String, val fraction: Float) : Recommendation { override val bytes = 0L }
}

/** Pure analysis over the cached index. It only recommends; it never deletes anything. */
object StorageAnalyzer {
    const val LARGE_FILE_BYTES = 500L * 1024 * 1024

    fun analyze(
        files: List<IndexedFile>,
        accountFractions: Map<String, Float> = emptyMap(),
        largestCount: Int = 50,
        nearlyFullFraction: Float = 0.9f,
    ): AnalysisReport {
        val live = files.filter { !it.trashed }
        val regular = live.filter { !it.isFolder }
        val folders = live.filter { it.isFolder }
        val bytesByKind = regular.groupBy { MimeKinds.kindOf(it.mimeType, it.name) }.mapValues { (_, v) -> v.sumOf { it.size.coerceAtLeast(0) } }
        val countByKind = regular.groupBy { MimeKinds.kindOf(it.mimeType, it.name) }.mapValues { it.value.size }
        val duplicates = findDuplicates(regular)
        val empty = emptyFolders(live)
        val trash = files.filter { it.trashed && !it.isFolder }.sumOf { it.size.coerceAtLeast(0) }
        val large = regular.filter { it.size >= LARGE_FILE_BYTES }
        val dupBytes = duplicates.sumOf { it.reclaimable }

        val recs = buildList {
            if (duplicates.isNotEmpty()) add(Recommendation.RemoveDuplicates(duplicates.size, dupBytes))
            if (trash > 0) add(Recommendation.EmptyTrash(trash))
            if (large.isNotEmpty()) add(Recommendation.ReviewLargeFiles(large.size, large.sumOf { it.size }))
            if (empty.isNotEmpty()) add(Recommendation.RemoveEmptyFolders(empty.size))
            accountFractions.filter { it.value >= nearlyFullFraction }.forEach { add(Recommendation.AccountNearlyFull(it.key, it.value)) }
        }
        return AnalysisReport(
            totalFiles = regular.size,
            totalFolders = folders.size,
            totalBytes = regular.sumOf { it.size.coerceAtLeast(0) },
            bytesByKind = bytesByKind,
            countByKind = countByKind,
            largest = regular.sortedByDescending { it.size }.take(largestCount),
            duplicates = duplicates.sortedByDescending { it.reclaimable },
            emptyFolders = empty,
            trashBytes = trash,
            reclaimableBytes = dupBytes + trash,
            recommendations = recs,
        )
    }

    /** Same MD5 and same size = same content (Drive computes MD5 for every binary file). */
    fun findDuplicates(files: List<IndexedFile>): List<DuplicateGroup> =
        files.asSequence()
            .filter { !it.isFolder && !it.md5.isNullOrBlank() && it.size > 0 }
            .groupBy { it.md5!! to it.size }
            .filter { it.value.size > 1 }
            .map { (k, v) -> DuplicateGroup(k.first, k.second, v) }

    /** Folders with no live children (per account). */
    fun emptyFolders(files: List<IndexedFile>): List<IndexedFile> {
        val parents = files.mapNotNull { f -> f.parentId?.let { f.accountId to it } }.toHashSet()
        return files.filter { it.isFolder && (it.accountId to it.fileId) !in parents }
    }
}
