package com.tk.network

public data class TokenSnapshot(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochMs: Long,
    /** Changes on every login, link, logout and account deletion, but not on a refresh. */
    val generation: Long,
) {
    /** Hides the tokens, so they can't end up in a log by accident. */
    override fun toString(): String =
        "TokenSnapshot(expiresAtEpochMs=$expiresAtEpochMs, generation=$generation)"
}

/** Where the tokens are kept. Implemented by the auth module. */
public interface TokenStore {
    /** Null when signed out. */
    public suspend fun snapshot(): TokenSnapshot?

    /**
     * Saves [tokens], or clears the store when null, only if the stored generation is still
     * [expectedGeneration]. The check and the write must be one atomic step.
     * Returns false if nothing was changed.
     */
    public suspend fun replace(expectedGeneration: Long, tokens: TokenSnapshot?): Boolean
}