package com.tk.network.internal

import com.tk.network.ApiError
import com.tk.network.NetworkConfig
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlin.coroutines.cancellation.CancellationException

/** Sends a request once, with all its headers. The last link in the chain. */
internal class HttpSender(
    private val config: NetworkConfig,
    private val httpClient: HttpClient,
) : Sender {
    override suspend fun send(request: ApiRequest): ApiResponse = try {
        val url = listOf(config.baseUrl, request.group.basePath, request.path.trimStart('/'))
            .filter { it.isNotEmpty() }
            .joinToString("/")
        val headers = buildHeaders(config, request.group, request.options)
        val timeoutMs = request.options.requestTimeoutMs ?: config.requestTimeoutMs
        val response = httpClient.request(url) {
            method = HttpMethod(request.method)
            // One limit for the whole try. The other two are set as well, because
            // OkHttp would otherwise stop after its own 10-second defaults.
            timeout {
                requestTimeoutMillis = timeoutMs
                connectTimeoutMillis = timeoutMs
                socketTimeoutMillis = timeoutMs
            }
            request.query.forEach { [name, value] -> parameter(name, value) }
            headers.forEach { [name, value] -> header(name, value) }
            request.accessToken?.let { header(HttpHeaders.Authorization, "Bearer $it") }
            if (request.jsonBody != null) setBody(TextContent(request.jsonBody, ContentType.Application.Json))
        }
        val status = response.status.value
        val text = response.bodyAsText()
        ApiResponse(
            status = status,
            text = text,
            error = if (response.status.isSuccess()) null else parseHttpError(status, text),
            retryAfterMs = response.headers[HttpHeaders.RetryAfter]?.toIntOrNull()
                ?.coerceAtLeast(0)?.times(1_000L),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ApiResponse(error = ApiError.Network(e))
    }
}