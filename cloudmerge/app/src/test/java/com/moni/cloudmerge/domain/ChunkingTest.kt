package com.moni.cloudmerge.domain

import com.moni.cloudmerge.domain.allocation.AccountCapacity
import com.moni.cloudmerge.domain.chunking.ChunkManifest
import com.moni.cloudmerge.domain.chunking.ChunkPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChunkingTest {
    private val GB = 1L shl 30

    @Test fun twentyGbFileSpreadsAcrossThreeAccounts() {
        val accounts = listOf(
            AccountCapacity("a", 15 * GB, 7 * GB, true),  // 8 GB free
            AccountCapacity("b", 15 * GB, 7 * GB, true),  // 8 GB free
            AccountCapacity("c", 15 * GB, 10 * GB, true), // 5 GB free
        )
        val plan = ChunkPlanner.plan(20 * GB, GB, accounts, reserveBytes = 0) as ChunkPlanner.Plan.Ok
        assertEquals(20 * GB, plan.chunks.sumOf { it.length })
        val perAccount = plan.chunks.groupBy { it.accountId }.mapValues { (_, v) -> v.sumOf { it.length } }
        accounts.forEach { assertTrue(perAccount.getValue(it.accountId) <= it.free(0)) }
        val manifest = ChunkManifest(id = "m", fileName = "big.mkv", mimeType = "video/x-matroska", totalSize = 20 * GB, sha256 = null,
            chunkSize = GB, createdAt = 0, chunks = plan.chunks)
        assertEquals(emptyList<String>(), manifest.validate())
    }

    @Test fun notEnoughSpaceIsReported() {
        val r = ChunkPlanner.plan(20 * GB, GB, listOf(AccountCapacity("a", 15 * GB, 0, true)), 0)
        assertEquals(ChunkPlanner.Plan.NotEnoughSpace(20 * GB, 15 * GB), r)
    }

    @Test fun reserveIsRespected() {
        val r = ChunkPlanner.plan(10 * GB, GB, listOf(AccountCapacity("a", 10 * GB, 0, true)), reserveBytes = GB)
        assertTrue(r is ChunkPlanner.Plan.NotEnoughSpace)
    }

    @Test fun chunkSizeHasMinimum() {
        val plan = ChunkPlanner.plan(20L shl 20, 1, listOf(AccountCapacity("a", null, 0, true)), 0) as ChunkPlanner.Plan.Ok
        assertEquals(ChunkPlanner.MIN_CHUNK, plan.chunks.first().length)
        assertEquals(3, plan.chunks.size)
    }

    @Test fun emptyFileHasOneEmptyChunk() {
        val plan = ChunkPlanner.plan(0, GB, listOf(AccountCapacity("a", 15 * GB, 0, true)), 0) as ChunkPlanner.Plan.Ok
        assertEquals(1, plan.chunks.size)
        assertEquals(0L, plan.chunks.single().length)
    }

    @Test fun manifestJsonRoundTripAndValidation() {
        val plan = ChunkPlanner.plan(30L shl 20, 8L shl 20, listOf(AccountCapacity("a", null, 0, true)), 0) as ChunkPlanner.Plan.Ok
        val m = ChunkManifest(id = "x", fileName = "f.bin", mimeType = "application/octet-stream", totalSize = 30L shl 20, sha256 = "ab",
            chunkSize = 8L shl 20, createdAt = 1, chunks = plan.chunks.map { it.copy(fileId = "id${it.index}", sha256 = "h") })
        val back = ChunkManifest.fromJson(m.toJson())
        assertEquals(m, back)
        assertTrue(back.isComplete())
        val broken = m.copy(chunks = m.chunks.dropLast(1))
        assertFalse(broken.validate().isEmpty())
        assertFalse(m.copy(chunks = m.chunks.map { it.copy(fileId = null) }).isComplete())
    }

    @Test fun fileNames() {
        assertEquals("a.mp4.cmmanifest.json", ChunkPlanner.manifestFileName("a.mp4"))
        assertEquals("a.mp4.m1.cmchunk.0007", ChunkPlanner.chunkFileName("m1", "a.mp4", 7))
    }
}
