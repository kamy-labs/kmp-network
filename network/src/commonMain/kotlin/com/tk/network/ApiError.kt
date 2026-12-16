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

    /**
     * The session this call belonged to is over, or there is none. A new session may already have started,
     * so use [NetworkConfigBuilder.onSessionExpired], not this error, to show the login screen.
     */
    public data object SessionExpired : ApiError {
        override val attempts: Int = 1
    }

    /**
     * Stopped because a logout, account deletion or link is running (see [ApiClient.afterPendingCalls]).
     * The user may still be signed in. The call can be made again when that is done.
     */
    public data object SessionChanging : ApiError {
        override val attempts: Int = 1
    }
}
