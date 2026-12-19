package com.tk.network.internal

import com.tk.network.NetworkConfig
import com.tk.network.RetryPolicy
import com.tk.network.RetryReason
import com.tk.network.includes
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestRetryConfig
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.statement.HttpResponse
import io.ktor.client.utils.unwrapCancellationException
import io.ktor.http.HttpHeaders
import kotlin.coroutines.cancellation.CancellationException

/** If the server asks for a longer wait than this, the error is returned instead. */
private const val MAX_RETRY_AFTER_SECONDS = 60L

internal fun NetworkConfig.retryPolicyFor(call: ApiCall): RetryPolicy = when (call.route) {
    Route.Bare -> RetryPolicy.NONE
    else -> call.options.retry
        ?: call.group.retry
        ?: retryRules.firstOrNull { it.scope.includes(call.group.name) }?.policy
        ?: retryPolicy
}

/** Translates our policy into settings of Ktor's retry plugin, which does the work. */
internal fun HttpRequestRetryConfig.use(policy: RetryPolicy) {
    maxRetries = policy.maxRetries
    retryIf { _, response -> response.retryReason() in policy.retryOn && !response.asksForALongWait() }
    retryOnExceptionIf { _, cause -> cause.retryReason() in policy.retryOn }
    // Waits for the time in Retry-After if that is longer.
    exponentialDelay(
        base = policy.backoffFactor,
        baseDelayMs = policy.initialDelayMs.coerceAtLeast(1), // Ktor doesn't accept 0
        maxDelayMs = policy.maxDelayMs.coerceAtLeast(1),
        randomizationMs = policy.initialDelayMs / 5,
    )
}

private fun HttpResponse.retryReason(): RetryReason? = when (status.value) {
    429 -> RetryReason.TOO_MANY_REQUESTS
    in 500..599 -> RetryReason.SERVER_5XX
    else -> null
}

private fun HttpResponse.asksForALongWait(): Boolean =
    (headers[HttpHeaders.RetryAfter]?.toLongOrNull() ?: 0) > MAX_RETRY_AFTER_SECONDS

/** Null when the failure must not be retried. */
internal fun Throwable.retryReason(): RetryReason? = when (val cause = unwrapCancellationException()) {
    is HttpRequestTimeoutException,
    is ConnectTimeoutException,
    is SocketTimeoutException,
        -> RetryReason.TIMEOUT
    is ApiErrorException, is CancellationException -> null
    is Exception -> RetryReason.NETWORK
    else -> null
}
