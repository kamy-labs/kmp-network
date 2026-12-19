package com.tk.network.internal

import com.tk.network.ApiError
import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.util.AttributeKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

private val PendingCallsKey = AttributeKey<PendingCalls>("PendingCalls")

/** Null when the config has no token store. */
internal val HttpClient.pendingCalls: PendingCalls? get() = attributes.getOrNull(PendingCallsKey)

/** Installed before the retry plugin: a call counts as running until its last retry is done. */
internal val PendingCallsPlugin = createClientPlugin("PendingCalls") {
    val pendingCalls = PendingCalls { client.tokens?.awaitRunningRefresh() }
    client.attributes.put(PendingCallsKey, pendingCalls)

    on(Send) { request -> pendingCalls.track(request.apiCall) { proceed(request) } }
}

/** Knows which important calls are running, so that a logout can wait for them. */
internal class PendingCalls(private val awaitRunningRefresh: suspend () -> Unit = {}) {
    /** [logouts] is a number, because a logout and a link could overlap. */
    private data class State(val logouts: Int = 0, val importantCalls: Int = 0)

    private val state = MutableStateFlow(State())

    /** Locked while a block runs, so that a logout and a link never run at the same time. */
    private val blockMutex = Mutex()

    /** True from the moment a logout starts waiting until its block is done. */
    val refusesNewCalls: Boolean get() = state.value.logouts > 0

    /** Runs [send], or throws [ApiError.SessionChanging] when a logout is running. */
    suspend fun <T> track(call: ApiCall, send: suspend () -> T): T {
        if (!call.needsToken || call.route == Route.InsideLogout) return send()

        // Checking for a logout and counting the call is one atomic step, so no call slips through.
        val before = state.getAndUpdate {
            if (it.logouts == 0 && call.finishBeforeLogout) it.copy(importantCalls = it.importantCalls + 1) else it
        }
        if (before.logouts > 0) throw ApiErrorException(ApiError.SessionChanging)
        call.isSessionChanging = { blockMutex.isLocked }
        if (!call.finishBeforeLogout) return send()
        try {
            return send()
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
