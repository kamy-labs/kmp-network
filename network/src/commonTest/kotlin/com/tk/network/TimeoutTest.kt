package com.tk.network

import com.tk.network.internal.createHttpClient
import com.tk.network.internal.retryReason
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest

class TimeoutTest {
    private val config = networkConfig {
        baseUrl = "https://api.test"
        requestTimeoutMs = 100
        retryPolicy = RetryPolicy(maxRetries = 1)
    }

    private fun client(engine: MockEngine) = ApiClient(config, createHttpClient(config, engine))

    private fun ApiResult<*>.error() = assertIs<ApiResult.Failure>(this).error

    @Test
    fun slowServerTimesOutAndIsRetried() = runTest {
        var calls = 0
        val engine = MockEngine {
            calls++
            delay(60_000)
            respond("")
        }

        val error = client(engine).get<Unit>("/x").error()

        assertEquals(RetryReason.TIMEOUT, assertIs<ApiError.Network>(error).cause.retryReason())
        assertEquals(2, error.attempts)
        assertEquals(2, calls)
    }

    @Test
    fun callTimeoutOverridesTheGlobalOne() = runTest {
        val engine = MockEngine {
            delay(300)
            respond("")
        }

        val result = client(engine).get<Unit>("/x", options = CallOptions(requestTimeoutMs = 10_000))

        assertEquals(ApiResult.Success(Unit, 200), result)
    }

    @Test
    fun timeoutMustBePositive() {
        assertFailsWith<IllegalArgumentException> {
            networkConfig {
                baseUrl = "https://api.test"
                requestTimeoutMs = 0
            }
        }
    }
}
