package com.moni.cloudmerge.domain

import com.moni.cloudmerge.domain.allocation.AccountCapacity
import com.moni.cloudmerge.domain.allocation.AllocationEngine
import com.moni.cloudmerge.domain.allocation.AllocationPolicy
import com.moni.cloudmerge.domain.allocation.AllocationRequest
import com.moni.cloudmerge.domain.allocation.AllocationResult
import com.moni.cloudmerge.domain.allocation.BalancePlanner
import com.moni.cloudmerge.domain.allocation.TypeRule
import com.moni.cloudmerge.domain.model.FileKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AllocationEngineTest {
    private val GB = 1L shl 30
    private val a = AccountCapacity("a", 15 * GB, 14 * GB, usable = true)          // 1 GB free
    private val b = AccountCapacity("b", 15 * GB, 5 * GB, usable = true)           // 10 GB free
    private val c = AccountCapacity("c", 100 * GB, 60 * GB, usable = true)         // 40 GB free, 60% used
    private val req = AllocationRequest(100L shl 20, FileKind.IMAGE)

    private fun id(r: AllocationResult) = (r as AllocationResult.Account).accountId

    @Test fun mostFreePicksLargestFreeSpace() =
        assertEquals("c", id(AllocationEngine().choose(req, listOf(a, b, c), AllocationPolicy.MOST_FREE, 0)))

    @Test fun leastUsedPicksLowestFraction() =
        assertEquals("b", id(AllocationEngine().choose(req, listOf(a, b, c), AllocationPolicy.LEAST_USED, 0)))

    @Test fun reserveExcludesAccountsThatWouldDropBelowIt() {
        val r = AllocationEngine().choose(AllocationRequest(GB / 2, FileKind.OTHER), listOf(a), AllocationPolicy.MOST_FREE, reserveBytes = GB)
        assertTrue(r is AllocationResult.NoSingleAccount)
    }

    @Test fun preferredUsedWhenItFitsAndRedirectsWhenFull() {
        val e = AllocationEngine()
        val pa = a.copy(preferred = true)
        assertEquals("a", id(e.choose(req, listOf(pa, b), AllocationPolicy.PREFERRED, 0)))
        val big = AllocationRequest(5 * GB, FileKind.VIDEO)
        val r = e.choose(big, listOf(pa, b), AllocationPolicy.PREFERRED, 0) as AllocationResult.Account
        assertEquals("b", r.accountId)
        assertEquals("preferred-full-redirect", r.reason)
    }

    @Test fun roundRobinCyclesAndSkipsFullAccounts() {
        val e = AllocationEngine()
        val picks = (1..4).map { id(e.choose(req, listOf(c, b, a), AllocationPolicy.ROUND_ROBIN, 0)) }
        assertEquals(listOf("a", "b", "c", "a"), picks)
        val big = AllocationRequest(5 * GB, FileKind.OTHER)
        val e2 = AllocationEngine()
        assertEquals(listOf("b", "c", "b"), (1..3).map { id(e2.choose(big, listOf(a, b, c), AllocationPolicy.ROUND_ROBIN, 0)) })
    }

    @Test fun manualChoiceWinsWhenItFits() =
        assertEquals("a", id(AllocationEngine().choose(req.copy(manualAccountId = "a"), listOf(a, b, c), AllocationPolicy.MOST_FREE, 0)))

    @Test fun manualChoiceThatDoesNotFitFallsBackToPolicy() =
        assertEquals("c", id(AllocationEngine().choose(AllocationRequest(2 * GB, FileKind.OTHER, "a"), listOf(a, b, c), AllocationPolicy.MOST_FREE, 0)))

    @Test fun typeRuleRoutesByKind() =
        assertEquals("b", id(AllocationEngine().choose(req, listOf(a, b, c), AllocationPolicy.MOST_FREE, 0, listOf(TypeRule(FileKind.IMAGE, "b")))))

    @Test fun pendingBytesCountAgainstFreeSpace() {
        val busyC = c.copy(pendingBytes = 35 * GB) // 5 GB effectively free
        assertEquals("b", id(AllocationEngine().choose(req, listOf(a, b, busyC), AllocationPolicy.MOST_FREE, 0)))
    }

    @Test fun unusableAccountsAreIgnored() {
        assertEquals(AllocationResult.NoAccounts, AllocationEngine().choose(req, listOf(a.copy(usable = false)), AllocationPolicy.MOST_FREE, 0))
    }

    @Test fun tooLargeForAnySingleAccountReportsTotalFree() {
        val r = AllocationEngine().choose(AllocationRequest(45 * GB, FileKind.VIDEO), listOf(a, b, c), AllocationPolicy.MOST_FREE, 0)
        assertEquals(AllocationResult.NoSingleAccount(51 * GB), r)
    }

    @Test fun unlimitedAccountAlwaysFits() {
        val u = AccountCapacity("u", null, 999 * GB, usable = true)
        assertEquals("u", id(AllocationEngine().choose(AllocationRequest(500 * GB, FileKind.OTHER), listOf(b, u), AllocationPolicy.MOST_FREE, 0)))
    }

    @Test fun balancePlannerMovesFromFullestToEmptiest() {
        val full = AccountCapacity("full", 10 * GB, 9 * GB, usable = true)
        val empty = AccountCapacity("empty", 10 * GB, 1 * GB, usable = true)
        val files = (1..9).map { BalancePlanner.Movable("full", "f$it", GB) }
        val moves = BalancePlanner.plan(listOf(full, empty), files)
        assertTrue(moves.isNotEmpty())
        assertTrue(moves.all { it.from == "full" && it.to == "empty" })
        assertEquals(4 * GB, moves.sumOf { it.size })
    }

    @Test fun balancePlannerDoesNothingWhenBalanced() {
        val x = AccountCapacity("x", 10 * GB, 5 * GB, usable = true)
        val y = AccountCapacity("y", 10 * GB, 5 * GB, usable = true)
        assertTrue(BalancePlanner.plan(listOf(x, y), listOf(BalancePlanner.Movable("x", "1", GB))).isEmpty())
    }
}
