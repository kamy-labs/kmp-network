package com.tk.network

public sealed interface ApiError {
    /** Number of tries made, including the first one. */
    public val attempts: Int

    /** The server answered with a non-2xx status. */
    public data class Http(
        val status: Int,
        val code: String?,
        val message: String?,
        override val attempts: Int = 1,
    ) : ApiError

    /** No response: offline, timeout or connection failure. */
    public data class Network(
        val cause: Throwable,
        override val attempts: Int = 1,
    ) : ApiError

    /** The response body could not be parsed. */
    public data class Serialization(
        val cause: Throwable,
        override val attempts: Int = 1,
    ) : ApiError

    /** The token refresh was rejected; the user must sign in again. */
    public data object SessionExpired : ApiError {
        override val attempts: Int = 1
    }
}