package com.tk.network

/** Settings for a single call. */
public data class CallOptions(
    /** Null uses the group's policy, then the one from [NetworkConfig]. */
    val retry: RetryPolicy? = null,
    /** Time limit for each try. Null uses the limit from [NetworkConfig]. */
    val requestTimeoutMs: Long? = null,
    /** Extra headers for this call. They replace global and group headers with the same name. */
    val headers: Map<String, String> = emptyMap(),
    /** Names of headers to leave out of this call. */
    val skipHeaders: Set<String> = emptySet(),
    /** Whether to send the access token. Null uses the group's setting. */
    val auth: Boolean? = null,
    /** Whether a logout waits for this call, for example an order. Null uses the group's setting. */
    val finishBeforeLogout: Boolean? = null,
)
