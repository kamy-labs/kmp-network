package com.tk.network.internal

import com.tk.network.ApiError
import com.tk.network.ApiGroup
import com.tk.network.CallOptions

/** One link in the chain that handles a call. Each link does one job and passes the request on. */
internal fun interface Sender {
    suspend fun send(request: ApiRequest): ApiResponse
}

internal class ApiRequest(
    val method: String,
    val path: String,
    val query: Map<String, Any?>,
    val jsonBody: String?,
    val group: ApiGroup,
    val options: CallOptions,
    /** Set by [AuthSender], sent by [HttpSender]. */
    val accessToken: String? = null,
) {
    /** The session this call belongs to. Set by [AuthSender] on the first try and kept for the next ones. */
    var generation: Long? = null

    /**
     * True while a logout or link that this call is not part of is running. The call then gets no token,
     * because a refresh could end the session. Set by [PendingCallsSender].
     */
    var isSessionChanging: () -> Boolean = { false }

    val needsToken: Boolean get() = options.auth ?: group.auth
    val finishBeforeLogout: Boolean get() = options.finishBeforeLogout ?: group.finishBeforeLogout

    fun withAccessToken(token: String) =
        ApiRequest(method, path, query, jsonBody, group, options, accessToken = token)
}

/** [error] is null when the server answered with a 2xx status. */
internal class ApiResponse(
    val status: Int = 0,
    val text: String = "",
    val error: ApiError? = null,
    val retryAfterMs: Long? = null,
    /** Number of times the request was sent. */
    val attempts: Int = 1,
    /** False when no valid token could be had: another try would repeat the refresh. */
    val canRetry: Boolean = true,
) {
    fun withAttempts(attempts: Int) =
        ApiResponse(status, text, error?.withAttempts(attempts), retryAfterMs, attempts, canRetry)
}
