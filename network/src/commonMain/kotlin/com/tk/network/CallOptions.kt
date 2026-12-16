package com.tk.network

/** Settings for a single call. */
public data class CallOptions(
    /** Null uses the policy from [NetworkConfig]. */
    val retry: RetryPolicy? = null,
    /** Time limit for each try. Null uses the limit from [NetworkConfig]. */
    val requestTimeoutMs: Long? = null,
)