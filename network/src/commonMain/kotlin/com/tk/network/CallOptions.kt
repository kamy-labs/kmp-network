package com.tk.network

/** Settings for a single call. */
public data class CallOptions(
    /** Null uses the policy from [NetworkConfig]. */
    val retry: RetryPolicy? = null,
)
