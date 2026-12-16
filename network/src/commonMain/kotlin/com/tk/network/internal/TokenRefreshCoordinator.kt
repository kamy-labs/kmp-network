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
import kotlin.coroutines.cancellation.CancellationException

/** A token that expires sooner than this is refreshed before it is used. */
private const val EXPIRY_MARGIN_MS = 60_000L

internal sealed interface TokenResult {
    data class Valid(val accessToken: String, val generation: Long) : TokenResult
    data object SignedOut : TokenResult
    data class Failed(val error: ApiError) : TokenResult
}

/** Hands out valid access tokens. Only one refresh runs per session, even if many calls need a new token. */
internal class TokenRefreshCoordinator(
    private val store: TokenStore,
    private val rules: AuthErrorRules,
    private val scope: CoroutineScope, // not the caller's, so a canceled call can't stop a shared refresh
    private val now: () -> Long,
    private val onSessionExpired: () -> Unit,
    private val refresh: suspend (TokenSnapshot) -> ApiResult<TokenSnapshot>,
) {
    private class Refresh(val generation: Long, val result: Deferred<TokenResult>)

    private val mutex = Mutex()
    private var running: Refresh? = null

    /**
     * Waits for a usable token. A call passes the [generation] of its first token when it asks again.
     * If that session is over, the answer is [ApiError.SessionExpired], never a token of another session.
     * [rejected] is a token the server has just refused.
     * While [isSessionChanging] is true, the answer is [ApiError.SessionChanging] and no refresh is started.
     */
    suspend fun validToken(
        generation: Long? = null,
        rejected: String? = null,
        isSessionChanging: () -> Boolean = { false },
    ): TokenResult {
        val refresh = mutex.withLock {
            // Checked under the lock, so that awaitRunningRefresh can't miss a refresh that is about to start.
            if (isSessionChanging()) return TokenResult.Failed(ApiError.SessionChanging)
            // Look for a running refresh before reading the store. The other way round, a refresh
            // finishing in between would leave us with the old, already used refresh token.
            val active = running?.takeIf { it.result.isActive }
            val tokens = store.snapshot()
            when {
                tokens == null && generation == null -> return TokenResult.SignedOut
                tokens == null || (generation != null && generation != tokens.generation) ->
                    return TokenResult.Failed(ApiError.SessionExpired)
                // A refresh of an earlier session doesn't concern this call.
                active != null && active.generation == tokens.generation -> active
                tokens.isUsable(rejected) -> return TokenResult.Valid(tokens.accessToken, tokens.generation)
                else -> Refresh(tokens.generation, scope.async { runRefresh(tokens) }).also { running = it }
            }
        }
        return refresh.result.await()
    }

    private fun TokenSnapshot.isUsable(rejected: String?): Boolean =
        accessToken != rejected && expiresAtEpochMs - now() > EXPIRY_MARGIN_MS

    private suspend fun runRefresh(old: TokenSnapshot): TokenResult = try {
        when (val result = refresh(old)) {
            is ApiResult.Success -> {
                val new = result.data.copy(generation = old.generation)
                if (store.replace(old.generation, new)) {
                    TokenResult.Valid(new.accessToken, new.generation)
                } else {
                    TokenResult.Failed(ApiError.SessionExpired) // signed out or in again meanwhile
                }
            }
            is ApiResult.Failure -> if (rules.sessionInvalid.matches(result.error)) {
                // Only tell the app if this session was still the current one.
                if (store.replace(old.generation, null)) onSessionExpired()
                TokenResult.Failed(ApiError.SessionExpired)
            } else {
                TokenResult.Failed(result.error)
            }
        }
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        TokenResult.Failed(ApiError.Network(e))
    }

    /** Waits until no refresh is running, whatever its result. */
    suspend fun awaitRunningRefresh() {
        mutex.withLock { running }?.result?.join()
    }

    suspend fun refreshNow(isSessionChanging: () -> Boolean = { false }): TokenResult = try {
        when (val tokens = store.snapshot()) {
            null -> TokenResult.SignedOut
            else -> validToken(tokens.generation, rejected = tokens.accessToken, isSessionChanging)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) { // the token store can't be read
        TokenResult.Failed(ApiError.Network(e))
    }
}
