package com.tk.network.internal

import com.tk.network.NetworkConfig
import com.tk.network.includes
import kotlinx.coroutines.delay

/** Sends a failed request again, as its retry policy allows. */
internal class RetrySender(
    private val next: Sender,
    private val config: NetworkConfig,
) : Sender {
    override suspend fun send(request: ApiRequest): ApiResponse {
        val policy = policyFor(request)
        var attempt = 1
        var sent = 0 // more than attempt if a token was refreshed on the way
        // Ends at the first return: success, or an error that may not be retried (again).
        while (true) {
            val response = next.send(request)
            sent += response.attempts
            val delayMs = response.error
                ?.takeIf { response.canRetry }
                ?.let { policy.nextDelayMs(it, attempt, response.retryAfterMs) }
                ?: return response.withAttempts(sent)
            delay(delayMs)
            attempt++
        }
    }

    private fun policyFor(request: ApiRequest) = request.options.retry
        ?: request.group.retry
        ?: config.retryRules.firstOrNull { it.scope.includes(request.group.name) }?.policy
        ?: config.retryPolicy
}