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
)

/** [error] is null when the server answered with a 2xx status. */
internal class ApiResponse(
    val status: Int = 0,
    val text: String = "",
    val error: ApiError? = null,
    val retryAfterMs: Long? = null,
    /** Number of times the request was sent. */
    val attempts: Int = 1,
) {
    fun withAttempts(attempts: Int) =
        ApiResponse(status, text, error?.withAttempts(attempts), retryAfterMs, attempts)
}