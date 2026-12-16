package com.tk.network

import com.tk.network.internal.createHttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class) // currentTime: delays are simulated, so tests run instantly
class RetryTest {
    private fun client(engine: MockEngine, policy: RetryPolicy = RetryPolicy(maxRetries = 2)) =
        networkConfig {
            baseUrl = "https://api.test"
            retryPolicy = policy
        }.let { ApiClient(it, createHttpClient(it, engine)) }

    private fun failing(status: Int) = MockEngine { respond("", HttpStatusCode.fromValue(status)) }

    private fun ApiResult<*>.attempts() = assertIs<ApiResult.Failure>(this).error.attempts

    @Test
    fun maxRetriesIsCountedAfterTheFirstTry() = runTest {
        for (retries in listOf(0, 1, 4)) {
            val engine = failing(503)

            val result = client(engine, RetryPolicy(retries)).get<Unit>("/x")

            assertEquals(retries + 1, engine.requestHistory.size)
            assertEquals(retries + 1, result.attempts())
        }
    }

    @Test
    fun networkErrorIsRetriedUntilItWorks() = runTest {
        var calls = 0
        val engine = MockEngine { if (++calls < 3) throw IOException("offline") else respond("") }

        assertEquals(ApiResult.Success(Unit, 200), client(engine).get<Unit>("/x"))
        assertEquals(3, calls)
    }

    @Test
    fun otherClientErrorsAreNotRetried() = runTest {
        for (status in listOf(400, 401, 403, 404, 409, 422)) {
            assertEquals(1, client(failing(status)).get<Unit>("/x").attempts())
        }
    }

    @Test
    fun callPolicyOverridesTheGlobalOne() = runTest {
        val client = client(failing(500))

        assertEquals(
            1,
            client.get<Unit>("/x", options = CallOptions(retry = RetryPolicy.NONE)).attempts()
        )
        assertEquals(3, client.get<Unit>("/x").attempts())
    }

    @Test
    fun onlyListedReasonsAreRetried() = runTest {
        val policy = RetryPolicy(maxRetries = 2, retryOn = setOf(RetryReason.NETWORK))

        assertEquals(1, client(failing(500), policy).get<Unit>("/x").attempts())
    }

    @Test
    fun delaysGrowAndAreCapped() = runTest {
        val policy = RetryPolicy(maxRetries = 4, initialDelayMs = 1_000, maxDelayMs = 3_000)

        client(failing(500), policy).get<Unit>("/x")

        // 1 s + 2 s + 3 s + 3 s = 9 s, each +/- 20 %
        assertTrue(currentTime in 7_190..10_800, "waited $currentTime ms")
    }

    @Test
    fun retryAfterIsUsedFor429() = runTest {
        var calls = 0
        val engine = MockEngine {
            if (++calls == 1) {
                respond("", HttpStatusCode.TooManyRequests, headersOf("Retry-After", "7"))
            } else {
                respond("")
            }
        }

        assertEquals(ApiResult.Success(Unit, 200), client(engine).get<Unit>("/x"))
        assertEquals(7_000, currentTime)
    }

    @Test
    fun veryLongRetryAfterReturnsTheError() = runTest {
        val engine = MockEngine {
            respond("", HttpStatusCode.TooManyRequests, headersOf("Retry-After", "3600"))
        }

        assertEquals(1, client(engine).get<Unit>("/x").attempts())
    }

    @Test
    fun cancellingStopsFurtherTries() = runTest {
        var calls = 0
        lateinit var job: Job
        val engine = MockEngine {
            calls++
            job.cancel()
            respond("", HttpStatusCode.InternalServerError)
        }

        job = launch { client(engine).get<Unit>("/x") }
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(1, calls)
    }
}