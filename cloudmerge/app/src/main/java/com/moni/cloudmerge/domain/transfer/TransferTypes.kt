package com.moni.cloudmerge.domain.transfer

enum class TransferStatus { QUEUED, RUNNING, PAUSED, COMPLETED, FAILED, CANCELLED, WAITING;
    val isFinished get() = this == COMPLETED || this == FAILED || this == CANCELLED
    val isActive get() = this == QUEUED || this == RUNNING || this == WAITING
}

enum class TransferOperation { COPY, MOVE }
enum class EndpointType { LOCAL, DRIVE, UNIFIED, CHUNKED }

/** Why a running transfer stopped early on user request. */
class TransferInterrupted(val newStatus: TransferStatus) : Exception("interrupted: $newStatus")

/** Integrity verification failed: the source is kept untouched. */
class VerificationFailed(message: String) : Exception(message)
