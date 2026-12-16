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
        // Ends at the first return: success, or an error that may not be retried (again).
        while (true) {
            val response = next.send(request)
            val delayMs = response.error?.let { policy.nextDelayMs(it, attempt, response.retryAfterMs) }
                ?: return response.withAttempts(attempt)
            delay(delayMs)
            attempt++
        }
    }

    private fun policyFor(request: ApiRequest) = request.options.retry
        ?: request.group.retry
        ?: config.retryRules.firstOrNull { it.scope.includes(request.group.name) }?.policy
        ?: config.retryPolicy
}