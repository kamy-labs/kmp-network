package com.tk.network.internal

import com.tk.network.ApiError
import com.tk.network.RetryPolicy
import com.tk.network.RetryReason
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlin.math.pow
import kotlin.random.Random

/** If the server asks for a longer wait than this, the error is returned instead. */
private const val MAX_RETRY_AFTER_MS = 60_000L

/** Null when the error must not be retried. */
internal fun ApiError.retryReason(): RetryReason? = when (this) {
    is ApiError.Http -> when (status) {
        429 -> RetryReason.TOO_MANY_REQUESTS
        in 500..599 -> RetryReason.SERVER_5XX
        else -> null
    }
    is ApiError.Network -> when (cause) {
        is HttpRequestTimeoutException,
        is ConnectTimeoutException,
        is SocketTimeoutException,
            -> RetryReason.TIMEOUT
        else -> RetryReason.NETWORK
    }
    is ApiError.Serialization, ApiError.SessionExpired, ApiError.SessionChanging -> null
}

/** How long to wait before the next try, or null to stop. [attempt] is the number of tries made so far. */
internal fun RetryPolicy.nextDelayMs(
    error: ApiError,
    attempt: Int,
    retryAfterMs: Long?,
    random: Random = Random.Default,
): Long? {
    if (attempt > maxRetries || error.retryReason() !in retryOn) return null
    if (retryAfterMs != null) return retryAfterMs.takeIf { it <= MAX_RETRY_AFTER_MS }

    val delay = minOf(maxDelayMs.toDouble(), initialDelayMs * backoffFactor.pow(attempt - 1))
    return (delay * (0.8 + 0.4 * random.nextDouble())).toLong() // +/- 20 %
}

internal fun ApiError.withAttempts(attempts: Int): ApiError = when (this) {
    is ApiError.Http -> copy(attempts = attempts)
    is ApiError.Network -> copy(attempts = attempts)
    is ApiError.Serialization -> copy(attempts = attempts)
    ApiError.SessionExpired, ApiError.SessionChanging -> this
}
