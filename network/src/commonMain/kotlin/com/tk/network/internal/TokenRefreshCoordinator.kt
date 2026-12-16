package com.tk.network.internal

import com.tk.network.ApiError
import com.tk.network.ApiResult
import com.tk.network.AuthErrorRules
import com.tk.network.TokenSnapshot
import com.tk.network.TokenStore
import com.tk.network.matches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A token that expires sooner than this is refreshed before it is used. */
private const val EXPIRY_MARGIN_MS = 60_000L

internal sealed interface TokenResult {
    data class Valid(val accessToken: String) : TokenResult
    data object SignedOut : TokenResult
    data class Failed(val error: ApiError) : TokenResult
}

/** Hands out valid access tokens. However, many calls need a new token, only one refresh runs. */
internal class TokenRefreshCoordinator(
    private val store: TokenStore,
    private val rules: AuthErrorRules,
    private val scope: CoroutineScope, // not the caller's, so a canceled call can't stop a shared refresh
    private val now: () -> Long,
    private val onSessionExpired: () -> Unit,
    private val refresh: suspend (TokenSnapshot) -> ApiResult<TokenSnapshot>,
) {
    private val mutex = Mutex()
    private var running: Deferred<TokenResult?>? = null

    /** Waits for a usable token. [rejected] is a token the server has just refused. */
    suspend fun validToken(rejected: String? = null): TokenResult {
        var waited = false
        // Ends at the first return. Only repeats if the user signed in or out during the refresh.
        while (true) {
            val refreshing = mutex.withLock {
                // Look for a running refresh before reading the store. The other way round, a refresh
                // finishing in between would leave us with the old, already used refresh token.
                running?.takeIf { it.isActive } ?: run {
                    val tokens = store.snapshot()
                    when {
                        tokens == null && waited -> return TokenResult.Failed(ApiError.SessionExpired)
                        tokens == null -> return TokenResult.SignedOut
                        tokens.isUsable(rejected) -> return TokenResult.Valid(tokens.accessToken)
                    }
                    scope.async { runRefresh(tokens) }.also { running = it }
                }
            }
            refreshing.await()?.let { return it }
            waited = true // the user signed in or out meanwhile, so look at the store again
        }
    }

    private fun TokenSnapshot.isUsable(rejected: String?): Boolean =
        accessToken != rejected && expiresAtEpochMs - now() > EXPIRY_MARGIN_MS

    /** Null means the result no longer matters, because the session changed during the refresh. */
    private suspend fun runRefresh(old: TokenSnapshot): TokenResult? = try {
        when (val result = refresh(old)) {
            is ApiResult.Success -> {
                val new = result.data.copy(generation = old.generation)
                if (store.replace(old.generation, new)) TokenResult.Valid(new.accessToken) else null
            }
            is ApiResult.Failure -> when {
                !rules.sessionInvalid.matches(result.error) -> TokenResult.Failed(result.error)
                store.replace(old.generation, null) -> {
                    onSessionExpired()
                    TokenResult.Failed(ApiError.SessionExpired)
                }
                else -> null
            }
        }
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        TokenResult.Failed(ApiError.Network(e))
    }
}