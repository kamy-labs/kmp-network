package com.tk.network

/** Gets new tokens from the backend. Implemented by the auth module. */
public fun interface TokenRefresher {
    /**
     * Make the refresh call with [bareClient]. It sends the usual headers, but no token, and never retries.
     * Any other client would wait for this refresh to finish, and so never return.
     */
    public suspend fun refresh(current: TokenSnapshot, bareClient: ApiClient): ApiResult<TokenSnapshot>
}