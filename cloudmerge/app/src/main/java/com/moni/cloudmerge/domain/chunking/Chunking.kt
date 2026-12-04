package com.moni.cloudmerge.domain.chunking

import com.moni.cloudmerge.domain.allocation.AccountCapacity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Manifest of an application-managed chunked file. Stored in the local database AND uploaded as
 * `<name>.cmmanifest.json` to every account that holds a chunk, so it can be recovered after a
 * reinstall. Chunk files alone cannot be opened by the official Google Drive app.
 */
@Serializable
data class ChunkManifest(
    val format: Int = 1,
    val id: String,
    val fileName: String,
    val mimeType: String,
    val totalSize: Long,
    val sha256: String?,             // whole-file hash (filled in when the upload finishes)
    val chunkSize: Long,
    val createdAt: Long,
    val encrypted: Boolean = false,
    val chunks: List<ChunkRef>,
) {
    fun isComplete(): Boolean = chunks.all { it.fileId != null && it.sha256 != null }
    fun validate(): List<String> {
        val problems = mutableListOf<String>()
        if (chunks.isEmpty()) problems += "no chunks"
        chunks.forEachIndexed { i, c -> if (c.index != i) problems += "chunk $i has index ${c.index}" }
        var expectedOffset = 0L
        for (c in chunks) {
            if (c.offset != expectedOffset) problems += "chunk ${c.index} offset ${c.offset} != $expectedOffset"
            expectedOffset += c.length
        }
        if (expectedOffset != totalSize) problems += "chunks cover $expectedOffset of $totalSize bytes"
        return problems
    }

    fun toJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
        fun fromJson(text: String): ChunkManifest = JSON.decodeFromString(serializer(), text)
    }
}

@Serializable
data class ChunkRef(
    val index: Int,
    val offset: Long,
    val length: Long,
    val accountId: String,
    val fileId: String? = null,
    val sha256: String? = null,
)

object ChunkPlanner {
    const val MIN_CHUNK = 8L * 1024 * 1024 // 8 MiB

    sealed interface Plan {
        data class Ok(val chunks: List<ChunkRef>) : Plan
        data class NotEnoughSpace(val needed: Long, val available: Long) : Plan
    }

    /**
     * Splits [totalSize] into chunks of at most [chunkSize] and assigns each to the account with the
     * most remaining free space (after [reserveBytes]). Accounts are "filled" as chunks are assigned so
     * that the plan never overcommits an account.
     */
    fun plan(totalSize: Long, chunkSize: Long, accounts: List<AccountCapacity>, reserveBytes: Long): Plan {
        require(totalSize >= 0)
        val size = chunkSize.coerceAtLeast(MIN_CHUNK)
        val remaining = accounts.filter { it.usable }.associate { it.accountId to it.free(reserveBytes) }.toMutableMap()
        val available = remaining.values.fold(0L) { acc, v -> (acc + v).coerceAtMost(Long.MAX_VALUE / 2) }
        if (available < totalSize) return Plan.NotEnoughSpace(totalSize, available)
        val chunks = mutableListOf<ChunkRef>()
        var offset = 0L
        var index = 0
        while (offset < totalSize || (totalSize == 0L && index == 0)) {
            val wanted = minOf(size, totalSize - offset)
            // Account with most room; if none can hold a full chunk, cut the chunk to the best account's room.
            val best = remaining.entries.maxWithOrNull(compareBy<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
                ?: return Plan.NotEnoughSpace(totalSize, available)
            val len = minOf(wanted, best.value)
            if (len <= 0 && wanted > 0) return Plan.NotEnoughSpace(totalSize, available)
            chunks += ChunkRef(index = index, offset = offset, length = len, accountId = best.key)
            remaining[best.key] = best.value - len
            offset += len
            index++
            if (totalSize == 0L) break
        }
        return Plan.Ok(chunks)
    }

    fun chunkFileName(manifestId: String, fileName: String, index: Int): String =
        "${fileName.take(80)}.$manifestId.cmchunk.${index.toString().padStart(4, '0')}"

    fun manifestFileName(fileName: String) = "$fileName.cmmanifest.json"
}
