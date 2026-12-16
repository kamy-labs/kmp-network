package com.tk.network

/** Why a failed call may be tried again. */
public enum class RetryReason {
    NETWORK,
    TIMEOUT,
    SERVER_5XX,
    TOO_MANY_REQUESTS,
    ;

    public companion object {
        public val DEFAULT: Set<RetryReason> = entries.toSet()
    }
}

/** [maxRetries] counts the tries after the first one: 0 = one try, 2 = up to three. */
public data class RetryPolicy(
    val maxRetries: Int,
    val initialDelayMs: Long = 500,
    val maxDelayMs: Long = 5_000,
    val backoffFactor: Double = 2.0,
    val retryOn: Set<RetryReason> = RetryReason.DEFAULT,
) {
    init {
        require(maxRetries >= 0) { "maxRetries can't be negative" }
        require(initialDelayMs >= 0 && maxDelayMs >= 0) { "Retry delays can't be negative" }
        require(backoffFactor >= 1.0) { "backoffFactor must be at least 1" }
    }

    public companion object {
        public val NONE: RetryPolicy = RetryPolicy(maxRetries = 0)
    }
}

