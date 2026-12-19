package com.tk.network

import com.tk.network.internal.createHttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

class HeadersAndGroupsTest {
    private val ok = MockEngine { respond("") }
    private val down = MockEngine { respond("", HttpStatusCode.ServiceUnavailable) }

    private fun client(engine: MockEngine, block: NetworkConfigBuilder.() -> Unit = {}): ApiClient {
        val config = networkConfig {
            baseUrl = "https://api.test"
            block()
        }
        return ApiClient(config, createHttpClient(config, engine))
    }

    private fun header(name: String) = ok.requestHistory.last().headers[name]

    private fun ApiResult<*>.attempts() = assertIs<ApiResult.Failure>(this).error.attempts

    @Test
    fun changedHeaderValueIsUsedByTheNextCall() = runTest {
        var language = "en"
        val client = client(ok) {
            headerProviders += ScopedHeaderProvider { mapOf("Accept-Language" to language) }
        }

        client.get<Unit>("/x")
        assertEquals("en", header("Accept-Language"))

        language = "hi"
        client.get<Unit>("/x")
        assertEquals("hi", header("Accept-Language"))
    }

    @Test
    fun laterSourcesReplaceEarlierOnes() = runTest {
        val client = client(ok) {
            defaultHeaders = mapOf("A" to "default", "B" to "default", "C" to "default", "D" to "default", "E" to "default")
            headerProviders += ScopedHeaderProvider { listOf("B", "C", "D", "E").associateWith { "provider" } }
        }
        val group = client.group("g") {
            headers = listOf("c", "d", "e").associateWith { "group" }
            headerProviders += HeaderProvider { mapOf("D" to "group provider", "E" to "group provider") }
        }

        group.get<Unit>("/x", options = CallOptions(headers = mapOf("E" to "call")))

        assertEquals(
            listOf("default", "provider", "group", "group provider", "call"),
            listOf("A", "B", "C", "D", "E").map { header(it) },
        )
    }

    @Test
    fun ownAcceptHeaderReplacesTheOneFromKtor() = runTest {
        client(ok) { defaultHeaders = mapOf("Accept" to "application/json") }.get<Unit>("/x")

        assertEquals(listOf("application/json"), ok.requestHistory.last().headers.getAll("Accept"))
    }

    @Test
    fun skipHeadersRemovesAHeaderForOneCall() = runTest {
        val client = client(ok) { defaultHeaders = mapOf("X-Platform" to "test") }

        client.get<Unit>("/x", options = CallOptions(skipHeaders = setOf("x-platform")))
        assertNull(header("X-Platform"))

        client.get<Unit>("/x")
        assertEquals("test", header("X-Platform"))
    }

    @Test
    fun authorizationCannotBeSetFromOutside() = runTest {
        val auth = mapOf("authorization" to "mine")
        val client = client(ok) { headerProviders += ScopedHeaderProvider { auth } }
        val group = client.group("g") {
            headers = auth
            headerProviders += HeaderProvider { auth }
        }

        group.get<Unit>("/x", options = CallOptions(headers = auth))

        assertNull(header("Authorization"))
    }

    @Test
    fun scopesChooseGroups() = runTest {
        val client = client(ok) {
            headerProviders += ScopedHeaderProvider(Scope.AllExcept(setOf("auth"))) { mapOf("X-Session" to "1") }
            headerProviders += ScopedHeaderProvider(Scope.Only(setOf("payments"))) { mapOf("X-Wallet" to "1") }
        }

        suspend fun sent(api: ApiClient): List<Boolean> {
            api.get<Unit>("/x")
            return listOf(header("X-Session") != null, header("X-Wallet") != null)
        }

        assertEquals(listOf(true, false), sent(client))
        assertEquals(listOf(false, false), sent(client.group("auth")))
        assertEquals(listOf(true, true), sent(client.group("payments")))
    }

    @Test
    fun basePathIsAddedToTheUrl() = runTest {
        val payments = client(ok).group("payments") { basePath = "/payments/v1/" }

        payments.get<Unit>("/orders")
        assertEquals("https://api.test/payments/v1/orders", ok.requestHistory.last().url.toString())

        payments.get<Unit>("")
        assertEquals("https://api.test/payments/v1", ok.requestHistory.last().url.toString())
    }

    @Test
    fun retryPolicyOrderIsCallThenGroupThenRuleThenGlobal() = runTest {
        val client = client(down) {
            retryPolicy = RetryPolicy(maxRetries = 4)
            retryRules += ScopedRetryPolicy(Scope.Only(setOf("a", "b")), RetryPolicy(maxRetries = 3))
        }
        val withGroupRetry = client.group("a") { retry = RetryPolicy(maxRetries = 2) }

        assertEquals(2, withGroupRetry.get<Unit>("/x", options = CallOptions(retry = RetryPolicy(1))).attempts())
        assertEquals(3, withGroupRetry.get<Unit>("/x").attempts())
        assertEquals(4, client.group("b").get<Unit>("/x").attempts())
        assertEquals(5, client.get<Unit>("/x").attempts())
    }

    @Test
    fun groupSettingsAreValidated() {
        val client = client(ok)

        assertFailsWith<IllegalArgumentException> { client.group("default") }
        assertFailsWith<IllegalArgumentException> { client.group(" ") }
        assertFailsWith<IllegalArgumentException> { client.group("g") { basePath = "https://other.test" } }
    }
}