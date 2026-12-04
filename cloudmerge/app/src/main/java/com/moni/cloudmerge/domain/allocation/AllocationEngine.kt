package com.moni.cloudmerge.domain.allocation

import com.moni.cloudmerge.domain.model.FileKind
import kotlinx.serialization.Serializable

/** How the unified drive chooses the account that receives a new upload. */
@Serializable
enum class AllocationPolicy { MOST_FREE, LEAST_USED, ROUND_ROBIN, PREFERRED, MANUAL }

/** A rule "files of this kind go to that account" (Advanced: allocation rules by file type). */
@Serializable
data class TypeRule(val kind: FileKind, val accountId: String)

/** What the allocator knows about one account. */
data class AccountCapacity(
    val accountId: String,
    val limit: Long?,      // null = unlimited
    val usage: Long,
    val usable: Boolean,   // authenticated and taking part in unified storage
    val preferred: Boolean = false,
    /** Bytes already promised to queued uploads that have not finished yet. */
    val pendingBytes: Long = 0,
) {
    fun free(reserve: Long): Long =
        if (limit == null) Long.MAX_VALUE / 4 else (limit - usage - pendingBytes - reserve).coerceAtLeast(0)
}

data class AllocationRequest(
    val sizeBytes: Long,
    val kind: FileKind,
    val manualAccountId: String? = null,
)

sealed interface AllocationResult {
    data class Account(val accountId: String, val reason: String) : AllocationResult
    /** No single account can hold it; [totalFree] is what all accounts could hold together (chunking). */
    data class NoSingleAccount(val totalFree: Long) : AllocationResult
    data object NoAccounts : AllocationResult
}

/**
 * Pure, deterministic account selection. Holds the round-robin cursor; everything else is input.
 * An account is "full" when its free space minus [reserveBytes] cannot hold the file, and then the
 * engine redirects to the next suitable account automatically.
 */
class AllocationEngine(
    private var roundRobinCursor: Int = 0,
) {
    fun choose(
        request: AllocationRequest,
        accounts: List<AccountCapacity>,
        policy: AllocationPolicy,
        reserveBytes: Long,
        typeRules: List<TypeRule> = emptyList(),
    ): AllocationResult {
        val usable = accounts.filter { it.usable }
        if (usable.isEmpty()) return AllocationResult.NoAccounts
        val size = request.sizeBytes.coerceAtLeast(0)
        val fits = usable.filter { it.free(reserveBytes) >= size }

        fun pick(id: String?, reason: String): AllocationResult? =
            fits.firstOrNull { it.accountId == id }?.let { AllocationResult.Account(it.accountId, reason) }

        // 1. An explicit manual choice always wins when it fits.
        request.manualAccountId?.let { manual -> pick(manual, "manual")?.let { return it } }

        // 2. File-type rule.
        typeRules.firstOrNull { it.kind == request.kind }?.let { rule -> pick(rule.accountId, "type-rule")?.let { return it } }

        if (fits.isEmpty()) {
            val total = usable.sumOf { it.free(reserveBytes).coerceAtMost(Long.MAX_VALUE / (usable.size + 1)) }
            return AllocationResult.NoSingleAccount(total)
        }

        val chosen: AccountCapacity = when (policy) {
            AllocationPolicy.MOST_FREE, AllocationPolicy.MANUAL ->
                fits.maxWith(compareBy<AccountCapacity> { it.free(reserveBytes) }.thenBy { it.accountId })
            AllocationPolicy.LEAST_USED ->
                fits.minWith(compareBy<AccountCapacity> { usedFraction(it) }.thenBy { it.accountId })
            AllocationPolicy.ROUND_ROBIN -> {
                val ordered = usable.sortedBy { it.accountId }
                var result: AccountCapacity? = null
                for (step in ordered.indices) {
                    val candidate = ordered[(roundRobinCursor + step).mod(ordered.size)]
                    if (candidate.free(reserveBytes) >= size) {
                        result = candidate
                        roundRobinCursor = (roundRobinCursor + step + 1).mod(ordered.size)
                        break
                    }
                }
                result!!
            }
            AllocationPolicy.PREFERRED ->
                fits.firstOrNull { it.preferred }
                    ?: fits.maxWith(compareBy<AccountCapacity> { it.free(reserveBytes) }.thenBy { it.accountId })
        }
        val reason = when {
            policy == AllocationPolicy.PREFERRED && !chosen.preferred -> "preferred-full-redirect"
            else -> policy.name.lowercase()
        }
        return AllocationResult.Account(chosen.accountId, reason)
    }

    private fun usedFraction(a: AccountCapacity): Double =
        if (a.limit == null || a.limit == 0L) 0.0 else (a.usage + a.pendingBytes).toDouble() / a.limit

    val cursor: Int get() = roundRobinCursor
}

/**
 * Storage balancing proposal (never executed without user confirmation): move files from the
 * fullest accounts to the emptiest until every account is within [toleranceFraction] of the mean.
 */
object BalancePlanner {
    data class Movable(val accountId: String, val fileId: String, val size: Long)
    data class Move(val fileId: String, val from: String, val to: String, val size: Long)

    fun plan(accounts: List<AccountCapacity>, files: List<Movable>, toleranceFraction: Double = 0.05): List<Move> {
        val limited = accounts.filter { it.usable && it.limit != null && it.limit > 0 }
        if (limited.size < 2) return emptyList()
        val usage = limited.associate { it.accountId to it.usage }.toMutableMap()
        val limits = limited.associate { it.accountId to it.limit!! }
        val meanFraction = usage.values.sum().toDouble() / limits.values.sum()
        val moves = mutableListOf<Move>()
        val byAccount = files.groupBy { it.accountId }.mapValues { (_, v) -> v.sortedByDescending { it.size }.toMutableList() }
        repeat(10_000) {
            val fullest = usage.maxByOrNull { (id, u) -> u.toDouble() / limits.getValue(id) } ?: return moves
            val emptiest = usage.minByOrNull { (id, u) -> u.toDouble() / limits.getValue(id) } ?: return moves
            val fullFrac = fullest.value.toDouble() / limits.getValue(fullest.key)
            if (fullFrac - meanFraction <= toleranceFraction || fullest.key == emptiest.key) return moves
            val excess = fullest.value - (meanFraction * limits.getValue(fullest.key)).toLong()
            val room = (meanFraction * limits.getValue(emptiest.key)).toLong() - emptiest.value
            val candidates = byAccount[fullest.key] ?: return moves
            val file = candidates.firstOrNull { it.size in 1..minOf(excess, room) } ?: return moves
            candidates.remove(file)
            moves += Move(file.fileId, fullest.key, emptiest.key, file.size)
            usage[fullest.key] = fullest.value - file.size
            usage[emptiest.key] = emptiest.value + file.size
        }
        return moves
    }
}
