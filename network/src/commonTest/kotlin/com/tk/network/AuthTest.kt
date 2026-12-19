package com.tk.network

import com.tk.network.internal.createHttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.serialization.Serializable

private const val REFRESH = "/api/auth/refresh"

class AuthTest {
    @Serializable
    data class RefreshResponse(val accessToken: String, val refreshToken: String)

    private class MemoryStore(var tokens: TokenSnapshot?) : TokenStore {
        override suspend fun snapshot() = tokens

        override suspend fun replace(expectedGeneration: Long, tokens: TokenSnapshot?): Boolean {
            if (this.tokens?.generation != expectedGeneration) return false
            this.tokens = tokens
            return true
        }
    }

    private val store = MemoryStore(TokenSnapshot("old", "refresh-old", Long.MAX_VALUE, 1))
    private var expiredEvents = 0

    /** Accepts only the token "new". */
    private var api: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = {
        if (it.headers["Authorization"] == "Bearer new") respond("") else respond("", HttpStatusCode.Unauthorized)
    }
    private var refresh: suspend MockRequestHandleScope.() -> HttpResponseData = {
        respond("""{"accessToken":"new","refreshToken":"refresh-new"}""")
    }
    private val engine = MockEngine { if (it.url.encodedPath == REFRESH) refresh() else api(it) }

    private fun client(block: NetworkConfigBuilder.() -> Unit = {}): ApiClient {
        val config = networkConfig {
            baseUrl = "https://api.test"
            defaultHeaders = mapOf("X-Platform" to "test")
            retryPolicy = RetryPolicy.NONE
            tokenStore = store
            tokenRefresher = TokenRefresher { current, bareClient ->
                when (val result = bareClient.post<RefreshResponse, Map<String, String>>(REFRESH, emptyMap())) {
                    is ApiResult.Failure -> result
                    is ApiResult.Success -> ApiResult.Success(
                        current.copy(accessToken = result.data.accessToken, refreshToken = result.data.refreshToken),
                        result.status,
                    )
                }
            }
            onSessionExpired = { expiredEvents++ }
            block()
        }
        return ApiClient(config, createHttpClient(config, engine))
    }

    /** The token of each API call, without the refresh calls. */
    private fun sentTokens() =
        engine.requestHistory.filter { it.url.encodedPath != REFRESH }.map { it.headers["Authorization"] }

    private fun refreshCalls() = engine.requestHistory.filter { it.url.encodedPath == REFRESH }

    private fun ApiResult<*>.error() = assertIs<ApiResult.Failure>(this).error

    @Test
    fun rejectedTokenIsRefreshedAndTheCallSentAgain() = runTest {
        assertEquals(ApiResult.Success(Unit, 200), client().get<Unit>("/x"))

        assertEquals(listOf<String?>("Bearer old", "Bearer new"), sentTokens())
        assertEquals("refresh-new", store.tokens?.refreshToken)
    }

    @Test
    fun expiredTokenIsNeverSent() = runTest {
        store.tokens = store.tokens?.copy(expiresAtEpochMs = 0)
        val client = client {
            val inner = tokenRefresher!!
            tokenRefresher = TokenRefresher { current, bare -> inner.refresh(current.copy(expiresAtEpochMs = Long.MAX_VALUE), bare) }
        }

        List(20) { async { client.group("g$it").get<Unit>("/x") } }.awaitAll()

        assertEquals(List<String?>(20) { "Bearer new" }, sentTokens())
        assertEquals(1, refreshCalls().size)
    }

    @Test
    fun refreshCallHasTheUsualHeadersButNoToken() = runTest {
        client().get<Unit>("/x")

        assertEquals("test", refreshCalls().single().headers["X-Platform"])
        assertNull(refreshCalls().single().headers["Authorization"])
    }

    @Test
    fun secondRejectionIsReturned() = runTest {
        api = { respond("", HttpStatusCode.Unauthorized) }

        assertEquals(ApiError.Http(401, null, null, attempts = 2), client().get<Unit>("/x").error())
        assertEquals(1, refreshCalls().size)
    }

    @Test
    fun rejectedRefreshEndsTheSession() = runTest {
        refresh = { respond("", HttpStatusCode.Unauthorized) }

        assertEquals(ApiError.SessionExpired, client().get<Unit>("/x").error())
        assertNull(store.tokens)
        assertEquals(1, expiredEvents)
    }

    @Test
    fun failedRefreshIsNotRetriedAndKeepsTheSession() = runTest {
        refresh = { respond("", HttpStatusCode.ServiceUnavailable) }

        val error = client { retryPolicy = RetryPolicy(maxRetries = 2) }.get<Unit>("/x").error()

        assertEquals(503, assertIs<ApiError.Http>(error).status)
        assertEquals(1, refreshCalls().size)
        assertEquals("old", store.tokens?.accessToken)
    }

    @Test
    fun refreshDoesNotUseUpARetry() = runTest {
        val answers = ArrayDeque(listOf(503, 401, 503, 200))
        api = { respond("", HttpStatusCode.fromValue(answers.removeFirst())) }

        val result = client { retryPolicy = RetryPolicy(maxRetries = 2) }.get<Unit>("/x")

        assertEquals(ApiResult.Success(Unit, 200), result)
        assertEquals(listOf<String?>("Bearer old", "Bearer old", "Bearer new", "Bearer new"), sentTokens())
    }

    @Test
    fun otherErrorsDoNotRefresh() = runTest {
        val rules = AuthErrorRules(tokenExpired = setOf(ErrorMatch(401, "EXPIRED")))

        assertEquals(401, assertIs<ApiError.Http>(client { authErrorRules = rules }.get<Unit>("/x").error()).status)
        assertEquals(0, refreshCalls().size)
    }

    @Test
    fun authCanBeTurnedOffForAGroupOrACall() = runTest {
        val public = client().group("public") { auth = false }

        public.get<Unit>("/x")
        client().get<Unit>("/x", options = CallOptions(auth = false))
        assertEquals(listOf<String?>(null, null), sentTokens())
        assertEquals(0, refreshCalls().size)

        public.get<Unit>("/x", options = CallOptions(auth = true))
        assertEquals("Bearer new", sentTokens().last())
    }

    @Test
    fun signedOutCallsAreSentWithoutAToken() = runTest {
        store.tokens = null

        assertEquals(401, assertIs<ApiError.Http>(client().get<Unit>("/x").error()).status)
        assertEquals(listOf<String?>(null), sentTokens())
        assertEquals(0, refreshCalls().size)
    }

    @Test
    fun callIsNotRepeatedWithTheTokenOfAnotherSession() = runTest {
        for (status in listOf(401, 503)) {
            store.tokens = TokenSnapshot("old", "refresh-old", Long.MAX_VALUE, 1)
            api = {
                store.tokens = TokenSnapshot("other user", "refresh-other", Long.MAX_VALUE, 2)
                respond("", HttpStatusCode.fromValue(status))
            }

            val result = client { retryPolicy = RetryPolicy(maxRetries = 2) }.get<Unit>("/x")

            assertEquals(ApiError.SessionExpired, result.error())
        }
        assertEquals(listOf<String?>("Bearer old", "Bearer old"), sentTokens())
        assertEquals(0, refreshCalls().size)
        assertEquals(0, expiredEvents)
    }

    @Test
    fun redirectToAnotherHostGetsNoToken() = runTest {
        api = {
            if (it.url.host == "api.test") {
                respond("", HttpStatusCode.Found, headersOf("Location", "https://other.test/y"))
            } else {
                respond("")
            }
        }

        assertEquals(ApiResult.Success(Unit, 200), client().get<Unit>("/x"))
        assertEquals(listOf("api.test", "other.test"), engine.requestHistory.map { it.url.host })
        assertEquals(listOf<String?>("Bearer old", null), sentTokens())
    }

    @Test
    fun theSecondSendHasItsOwnTimeLimit() = runTest {
        // Real clock: each send stays under the limit, both together don't.
        withContext(Dispatchers.Default) {
            api = {
                delay(300)
                if (it.headers["Authorization"] == "Bearer new") respond("") else respond("", HttpStatusCode.Unauthorized)
            }

            assertEquals(ApiResult.Success(Unit, 200), client { requestTimeoutMs = 500 }.get<Unit>("/x"))
        }
    }

    @Test
    fun withoutATokenStoreNoTokenIsSent() = runTest {
        val client = client {
            tokenStore = null
            tokenRefresher = null
        }

        assertEquals(401, assertIs<ApiError.Http>(client.get<Unit>("/x").error()).status)
        assertEquals(listOf<String?>(null), sentTokens())
    }

    @Test
    fun refreshTokenReplacesATokenThatIsStillValid() = runTest {
        assertEquals(ApiResult.Success(Unit, 200), client().group("g").refreshToken())

        assertEquals("new", store.tokens?.accessToken)
        assertEquals(1, refreshCalls().size)
    }

    @Test
    fun refreshTokenReportsWhyItFailed() = runTest {
        refresh = { respond("", HttpStatusCode.ServiceUnavailable) }
        assertEquals(503, assertIs<ApiError.Http>(client().refreshToken().error()).status)

        refresh = { respond("", HttpStatusCode.Unauthorized) }
        assertEquals(ApiError.SessionExpired, client().refreshToken().error())
        assertEquals(1, expiredEvents)
    }

    @Test
    fun refreshTokenNeedsASession() = runTest {
        store.tokens = null
        val withoutStore = client {
            tokenStore = null
            tokenRefresher = null
        }

        assertEquals(ApiError.SessionExpired, client().refreshToken().error())
        assertEquals(ApiError.SessionExpired, withoutStore.refreshToken().error())
        assertEquals(0, refreshCalls().size)
    }

    @Test
    fun onlyTheClientOfTheBlockCanCallDuringALogout() = runTest {
        val client = client().group("g")

        client.afterPendingCalls { logoutClient ->
            assertEquals(ApiError.SessionChanging, client.get<Unit>("/x").error())
            assertEquals(ApiResult.Success(Unit, 200), logoutClient.get<Unit>("/logout"))
        }

        assertEquals(ApiResult.Success(Unit, 200), client.get<Unit>("/x"))
        assertEquals(0, expiredEvents)
    }

    @Test
    fun importantCallFinishesItsRefreshBeforeTheLogout() = runTest {
        // The refresh runs on a real thread, so the time limit must use the real clock too.
        withContext(Dispatchers.Default) {
            val client = client()
            val order = async(start = CoroutineStart.UNDISPATCHED) {
                client.post<Unit, Map<String, String>>("/orders", emptyMap(), CallOptions(finishBeforeLogout = true))
            }

            client.afterPendingCalls {
                assertEquals(listOf<String?>("Bearer old", "Bearer new"), sentTokens())
                store.tokens = null
            }

            assertEquals(ApiResult.Success(Unit, 200), order.await())
        }
    }

    @Test
    fun aCallThatWaitsForItsRetryCannotEndTheSessionDuringALink() = runTest {
        val client = client { retryPolicy = RetryPolicy(maxRetries = 1) }
        api = { respond("", HttpStatusCode.ServiceUnavailable) }
        val call = async(start = CoroutineStart.UNDISPATCHED) { client.get<Unit>("/x") }
        while (engine.responseHistory.isEmpty()) yield()

        client.afterPendingCalls {
            // The server has revoked the old tokens; the new ones are not saved yet.
            api = { respond("", HttpStatusCode.Unauthorized) }
            refresh = { respond("", HttpStatusCode.Unauthorized) }
            assertEquals(ApiError.SessionChanging, call.await().error())
        }

        assertEquals("old", store.tokens?.accessToken)
        assertEquals(0, refreshCalls().size)
        assertEquals(0, expiredEvents)
    }

    @Test
    fun aCallRejectedDuringALinkDoesNotRefresh() = runTest {
        val linkStarted = CompletableDeferred<Unit>()
        val client = client {
            headerProviders = listOf(ScopedHeaderProvider(provider = {
                linkStarted.await()
                emptyMap()
            }))
        }
        val call = async(start = CoroutineStart.UNDISPATCHED) { client.get<Unit>("/x") }

        client.afterPendingCalls {
            linkStarted.complete(Unit)
            assertEquals(ApiError.SessionChanging, call.await().error())
        }

        assertEquals(listOf<String?>("Bearer old"), sentTokens())
        assertEquals(0, refreshCalls().size)
    }

    @Test
    fun aLinkStartsOnlyAfterARunningRefreshIsDone() = runTest {
        val refreshStarted = CompletableDeferred<Unit>()
        val serverAnswers = CompletableDeferred<Unit>()
        refresh = {
            refreshStarted.complete(Unit)
            serverAnswers.await()
            respond("""{"accessToken":"new","refreshToken":"refresh-new"}""")
        }
        val client = client()
        val call = async { client.get<Unit>("/x") }
        refreshStarted.await()

        val tokenInBlock = async(start = CoroutineStart.UNDISPATCHED) {
            client.afterPendingCalls { store.tokens?.accessToken }
        }
        serverAnswers.complete(Unit)

        assertEquals("new", tokenInBlock.await())
        call.await()
    }

    @Test
    fun onlyTheClientOfTheBlockCanRefreshDuringALogout() = runTest {
        val client = client()

        client.afterPendingCalls { logoutClient ->
            assertEquals(ApiError.SessionChanging, client.refreshToken().error())
            assertEquals(0, refreshCalls().size)
            assertEquals(ApiResult.Success(Unit, 200), logoutClient.refreshToken())
        }

        assertEquals(ApiResult.Success(Unit, 200), client.refreshToken())
    }

    @Test
    fun withoutATokenStoreThereIsNothingToWaitFor() = runTest {
        val client = client {
            tokenStore = null
            tokenRefresher = null
        }

        assertEquals("done", client.afterPendingCalls { "done" })
    }

    @Test
    fun storeFailureIsReturned() = runTest {
        val broken = object : TokenStore {
            override suspend fun snapshot(): TokenSnapshot = error("can't read")
            override suspend fun replace(expectedGeneration: Long, tokens: TokenSnapshot?) = false
        }

        assertIs<ApiError.Network>(client { tokenStore = broken }.get<Unit>("/x").error())
        assertIs<ApiError.Network>(client { tokenStore = broken }.refreshToken().error())
    }

    @Test
    fun storeAndRefresherMustBeSetTogether() {
        assertFailsWith<IllegalArgumentException> { client { tokenRefresher = null } }
        assertFailsWith<IllegalArgumentException> { client { tokenStore = null } }
    }
}
