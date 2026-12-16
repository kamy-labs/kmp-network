package com.tk.network.internal

import com.tk.network.ApiError
import com.tk.network.ApiResult
import com.tk.network.AuthErrorRules
import com.tk.network.ErrorMatch
import com.tk.network.TokenSnapshot
import com.tk.network.TokenStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

private const val NOW = 1_000_000L

@OptIn(ExperimentalCoroutinesApi::class) // runCurrent
class TokenRefreshCoordinatorTest {
    private class FakeStore(var tokens: TokenSnapshot?) : TokenStore {
        override suspend fun snapshot() = tokens

        override suspend fun replace(expectedGeneration: Long, tokens: TokenSnapshot?): Boolean {
            if (this.tokens?.generation != expectedGeneration) return false
            this.tokens = tokens
            return true
        }
    }

    private fun tokens(name: String, expiresInMs: Long = 900_000, generation: Long = 1) =
        TokenSnapshot(name, "refresh-$name", NOW + expiresInMs, generation)

    private fun valid(name: String, generation: Long = 1) = TokenResult.Valid(name, generation)

    private val expired = tokens("old", expiresInMs = 0)
    private val rejection = ApiResult.Failure(ApiError.Http(401, "INVALID", null))
    private val sessionExpired = TokenResult.Failed(ApiError.SessionExpired)

    private var refreshes = 0
    private var expiredEvents = 0

    private fun TestScope.coordinator(
        store: TokenStore,
        rules: AuthErrorRules = AuthErrorRules(),
        refresh: suspend (TokenSnapshot) -> ApiResult<TokenSnapshot> = { ApiResult.Success(tokens("new"), 200) },
    ) = TokenRefreshCoordinator(store, rules, backgroundScope, { NOW }, { expiredEvents++ }) {
        refreshes++
        refresh(it)
    }

    @Test
    fun validTokenIsUsedWithoutRefresh() = runTest {
        assertEquals(valid("a"), coordinator(FakeStore(tokens("a"))).validToken())
        assertEquals(0, refreshes)
    }

    @Test
    fun signedOutNeedsNoRefresh() = runTest {
        assertEquals(TokenResult.SignedOut, coordinator(FakeStore(null)).validToken())
        assertEquals(0, refreshes)
    }

    @Test
    fun tokenCloseToExpiryIsRefreshedFirst() = runTest {
        val store = FakeStore(tokens("old", expiresInMs = 59_000))

        assertEquals(valid("new"), coordinator(store).validToken())
        assertEquals("refresh-new", store.tokens?.refreshToken)
    }

    @Test
    fun twentyCallsShareOneRefresh() = runTest {
        val coordinator = coordinator(FakeStore(expired)) {
            delay(1_000)
            ApiResult.Success(tokens("new"), 200)
        }

        val results = List(20) { async { coordinator.validToken() } }.awaitAll()

        assertEquals(setOf<TokenResult>(valid("new")), results.toSet())
        assertEquals(1, refreshes)
    }

    @Test
    fun rejectedTokenIsRefreshedOnlyIfItIsStillTheCurrentOne() = runTest {
        val coordinator = coordinator(FakeStore(tokens("old")))

        assertEquals(valid("new"), coordinator.validToken(rejected = "old"))
        assertEquals(valid("new"), coordinator.validToken(rejected = "old"))
        assertEquals(1, refreshes)
    }

    @Test
    fun newCallsWaitWhileARejectedTokenIsRefreshed() = runTest {
        val coordinator = coordinator(FakeStore(tokens("old"))) {
            delay(1_000)
            ApiResult.Success(tokens("new"), 200)
        }
        launch { coordinator.validToken(rejected = "old") }
        runCurrent()

        assertEquals(valid("new"), coordinator.validToken())
        assertEquals(1, refreshes)
    }

    @Test
    fun rejectedRefreshEndsTheSessionForAllWaitingCalls() = runTest {
        val store = FakeStore(expired)
        val coordinator = coordinator(store) {
            delay(1_000)
            rejection
        }

        val results = List(5) { async { coordinator.validToken() } }.awaitAll()

        assertEquals(setOf<TokenResult>(sessionExpired), results.toSet())
        assertNull(store.tokens)
        assertEquals(1, refreshes)
        assertEquals(1, expiredEvents)
    }

    @Test
    fun onlyTheConfiguredErrorEndsTheSession() = runTest {
        val store = FakeStore(expired)
        val rules = AuthErrorRules(sessionInvalid = setOf(ErrorMatch(401, "OTHER")))

        assertEquals(TokenResult.Failed(rejection.error), coordinator(store, rules) { rejection }.validToken())
        assertEquals(expired, store.tokens)
        assertEquals(0, expiredEvents)
    }

    @Test
    fun networkFailureKeepsTheTokensAndTheNextCallTriesAgain() = runTest {
        val store = FakeStore(expired)
        val coordinator = coordinator(store) {
            if (refreshes == 1) error("offline") else ApiResult.Success(tokens("new"), 200)
        }

        assertIs<ApiError.Network>(assertIs<TokenResult.Failed>(coordinator.validToken()).error)
        assertEquals(expired, store.tokens)
        assertEquals(valid("new"), coordinator.validToken())
    }

    @Test
    fun refreshNowJoinsARunningRefresh() = runTest {
        val coordinator = coordinator(FakeStore(expired)) {
            delay(1_000)
            ApiResult.Success(tokens("new"), 200)
        }
        launch { coordinator.validToken() }
        runCurrent()

        assertEquals(valid("new"), coordinator.refreshNow())
        assertEquals(1, refreshes)
    }

    @Test
    fun cancellingOneCallKeepsTheRefreshRunning() = runTest {
        val coordinator = coordinator(FakeStore(expired)) {
            delay(1_000)
            ApiResult.Success(tokens("new"), 200)
        }
        val first = launch { coordinator.validToken() }
        val second = async { coordinator.validToken() }
        runCurrent()

        first.cancel()

        assertEquals(valid("new"), second.await())
        assertEquals(1, refreshes)
    }

    @Test
    fun logoutDuringARefreshIsNotUndone() = runTest {
        val store = FakeStore(expired)
        val answer = CompletableDeferred<ApiResult<TokenSnapshot>>()
        val call = coordinator(store) { answer.await() }.let { async { it.validToken() } }
        runCurrent()

        store.tokens = null
        answer.complete(ApiResult.Success(tokens("new"), 200))

        assertEquals(sessionExpired, call.await())
        assertNull(store.tokens)
        assertEquals(0, expiredEvents)
    }

    @Test
    fun rejectedRefreshDoesNotRemoveANewerLogin() = runTest {
        val store = FakeStore(expired)
        val answer = CompletableDeferred<ApiResult<TokenSnapshot>>()
        val call = coordinator(store) { answer.await() }.let { async { it.validToken() } }
        runCurrent()

        store.tokens = tokens("other user", generation = 2)
        answer.complete(rejection)

        assertEquals(sessionExpired, call.await())
        assertEquals("other user", store.tokens?.accessToken)
        assertEquals(0, expiredEvents)
    }

    @Test
    fun lateRefreshDoesNotReplaceANewerLogin() = runTest {
        val store = FakeStore(expired)
        val answer = CompletableDeferred<ApiResult<TokenSnapshot>>()
        val call = coordinator(store) { answer.await() }.let { async { it.validToken() } }
        runCurrent()

        store.tokens = tokens("other user", generation = 2)
        answer.complete(ApiResult.Success(tokens("new"), 200))

        assertEquals(sessionExpired, call.await())
        assertEquals("other user", store.tokens?.accessToken)
        assertEquals(0, expiredEvents)
    }

    @Test
    fun callOfAnEarlierSessionGetsNoToken() = runTest {
        val store = FakeStore(tokens("other user", generation = 2))
        val coordinator = coordinator(store)

        assertEquals(sessionExpired, coordinator.validToken(generation = 1, rejected = "old"))
        store.tokens = null
        assertEquals(sessionExpired, coordinator.validToken(generation = 1, rejected = "old"))
        assertEquals(0, refreshes)
        assertEquals(0, expiredEvents)
    }

    @Test
    fun newSessionDoesNotWaitForTheOldRefresh() = runTest {
        val store = FakeStore(expired)
        val coordinator = coordinator(store) {
            if (it.generation == 1L) awaitCancellation() else ApiResult.Success(tokens("newer"), 200)
        }
        launch { coordinator.validToken() }.also { runCurrent() }.cancel()

        store.tokens = tokens("other user", generation = 2)
        assertEquals(valid("other user", generation = 2), coordinator.validToken())
        assertEquals(valid("newer", generation = 2), coordinator.validToken(generation = 2, rejected = "other user"))
    }

    @Test
    fun tokensAreNotPrinted() {
        assertFalse("secret" in tokens("secret").toString())
    }
}
