package com.tk.network

import com.tk.network.internal.createHttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.serialization.Serializable

class ApiClientTest {
    @Serializable
    data class User(val id: Int, val name: String)

    @Serializable
    data class NewUser(val name: String)

    private val config = networkConfig {
        baseUrl = "https://api.test/"
        defaultHeaders = mapOf("X-Platform" to "test")
    }

    private fun client(engine: MockEngine) = ApiClient(config, createHttpClient(config, engine))

    @Test
    fun getSendsQueryAndHeadersAndParsesList() = runTest {
        val engine = MockEngine { respond("""[{"id":1,"name":"Ann","extra":true}]""") }

        val result = client(engine).get<List<User>>("/users", mapOf("page" to 2, "filter" to null))

        assertEquals(ApiResult.Success(listOf(User(1, "Ann")), 200), result)
        val request = engine.requestHistory.single()
        assertEquals("https://api.test/users?page=2", request.url.toString())
        assertEquals("test", request.headers["X-Platform"])
        assertEquals("*/*", request.headers["Accept"])
    }

    @Test
    fun postSendsJsonBody() = runTest {
        val engine = MockEngine { respond("""{"id":7,"name":"Bo"}""", HttpStatusCode.Created) }

        val result = client(engine).post<User, NewUser>("users", NewUser("Bo"))

        assertEquals(ApiResult.Success(User(7, "Bo"), 201), result)
        val request = engine.requestHistory.single()
        assertEquals("POST", request.method.value)
        assertEquals("application/json", request.body.contentType.toString())
        assertEquals("""{"name":"Bo"}""", request.body.toByteArray().decodeToString())
    }

    @Test
    fun unitIgnoresTheBody() = runTest {
        val engine = MockEngine { respond("", HttpStatusCode.NoContent) }

        assertEquals(ApiResult.Success(Unit, 204), client(engine).delete<Unit>("/account"))
    }

    @Test
    fun errorStatusBecomesHttpError() = runTest {
        val body = """{"error":{"code":"NOT_FOUND","message":"No such user"}}"""
        val engine = MockEngine { respond(body, HttpStatusCode.NotFound) }

        assertEquals(
            ApiResult.Failure(ApiError.Http(404, "NOT_FOUND", "No such user")),
            client(engine).get<User>("/users/1"),
        )
    }

    @Test
    fun connectionFailureBecomesNetworkError() = runTest {
        val result = client(MockEngine { throw IOException("offline") }).get<User>("/users/1")

        assertIs<ApiError.Network>(assertIs<ApiResult.Failure>(result).error)
    }

    @Test
    fun badJsonBecomesSerializationError() = runTest {
        val result = client(MockEngine { respond("not json") }).get<User>("/users/1")

        assertIs<ApiError.Serialization>(assertIs<ApiResult.Failure>(result).error)
    }

    @Test
    fun cancellationIsNotSwallowed() = runTest {
        val client = client(MockEngine { throw CancellationException("cancelled") })

        assertFailsWith<CancellationException> { client.get<User>("/users/1") }
    }

    @Test
    fun configIsValidated() {
        assertFailsWith<IllegalArgumentException> { networkConfig { } }
        assertFailsWith<IllegalArgumentException> {
            networkConfig {
                baseUrl = "https://api.test"
                defaultHeaders = mapOf("authorization" to "x")
            }
        }
    }
}
