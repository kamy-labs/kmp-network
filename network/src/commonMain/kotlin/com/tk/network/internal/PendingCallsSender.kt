package com.tk.network.internal

import com.tk.network.ApiError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Knows which important calls are running, so that a logout can wait for them.
 * The first link in the chain: a call counts as running until its last retry is done.
 */
internal class PendingCallsSender(
    private val awaitRunningRefresh: suspend () -> Unit = {},
    val next: Sender,
) : Sender {
    /** [logouts] is a number, because a logout and a link could overlap. */
    private data class State(val logouts: Int = 0, val importantCalls: Int = 0)

    private val state = MutableStateFlow(State())

    /** Locked while a block runs, so that a logout and a link never run at the same time. */
    private val blockMutex = Mutex()

    /** True from the moment a logout starts waiting until its block is done. */
    val refusesNewCalls: Boolean get() = state.value.logouts > 0

    override suspend fun send(request: ApiRequest): ApiResponse {
        if (!request.needsToken) return next.send(request)

        // Checking for a logout and counting the call is one atomic step, so no call slips through.
        val before = state.getAndUpdate {
            if (it.logouts == 0 && request.finishBeforeLogout) it.copy(importantCalls = it.importantCalls + 1) else it
        }
        if (before.logouts > 0) return ApiResponse(error = ApiError.SessionChanging, canRetry = false)
        request.isSessionChanging = { blockMutex.isLocked }
        if (!request.finishBeforeLogout) return next.send(request)
        try {
            return next.send(request)
        } finally {
            state.update { it.copy(importantCalls = it.importantCalls - 1) }
        }
    }

    /**
     * Refuses new calls, waits up to [timeoutMs] for the important ones, then runs [block].
     * Also waits, without this limit, for another block and for a running token refresh: if that refresh
     * were rejected during [block], it would end the session.
     */
    suspend fun <T> afterPendingCalls(timeoutMs: Long, block: suspend () -> T): T {
        state.update { it.copy(logouts = it.logouts + 1) }
        try {
            withTimeoutOrNull(timeoutMs) { state.first { it.importantCalls == 0 } }
            return blockMutex.withLock {
                awaitRunningRefresh()
                block()
            }
        } finally { // also after a failure or cancellation
            state.update { it.copy(logouts = it.logouts - 1) }
        }
    }
}
