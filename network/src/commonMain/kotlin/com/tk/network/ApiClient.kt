package com.tk.network

import com.tk.network.internal.buildHeaders
import com.tk.network.internal.createHttpClient
import com.tk.network.internal.networkJson
import com.tk.network.internal.nextDelayMs
import com.tk.network.internal.parseHttpError
import com.tk.network.internal.withAttempts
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
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlinx.coroutines.delay
import kotlinx.serialization.serializer

/** Makes API calls. Create one per backend and keep it for the life of the app. */
public class ApiClient internal constructor(
    private val config: NetworkConfig,
    private val httpClient: HttpClient,
    private val group: ApiGroup = ApiGroup.Default,
) {
    public constructor(config: NetworkConfig) : this(config, createHttpClient(config))

    /**
     * A view of this client for one set of APIs, with its own path, headers and retries.
     * It shares the connections and global settings. Groups don't nest.
     */
    public fun group(name: String, block: ApiGroupConfig.() -> Unit = {}): ApiClient =
        ApiClient(config, httpClient, ApiGroupConfig().apply(block).build(name))

    /** Null values in [query] are left out. Use `T = Unit` to ignore the response body. */
    public suspend inline fun <reified T> get(
        path: String,
        query: Map<String, Any?> = emptyMap(),
        options: CallOptions = CallOptions(),
    ): ApiResult<T> = execute("GET", path, typeOf<T>(), options, query = query)

    public suspend inline fun <reified T, reified B> post(
        path: String,
        body: B,
        options: CallOptions = CallOptions(),
    ): ApiResult<T> = execute("POST", path, typeOf<T>(), options, body = body, bodyType = typeOf<B>())

    public suspend inline fun <reified T, reified B> put(
        path: String,
        body: B,
        options: CallOptions = CallOptions(),
    ): ApiResult<T> = execute("PUT", path, typeOf<T>(), options, body = body, bodyType = typeOf<B>())

    public suspend inline fun <reified T> delete(
        path: String,
        options: CallOptions = CallOptions(),
    ): ApiResult<T> = execute("DELETE", path, typeOf<T>(), options)

    @PublishedApi
    internal suspend fun <T> execute(
        method: String,
        path: String,
        responseType: KType,
        options: CallOptions,
        query: Map<String, Any?> = emptyMap(),
        body: Any? = null,
        bodyType: KType? = null,
    ): ApiResult<T> {
        val jsonBody = try {
            bodyType?.let { networkJson.encodeToString(networkJson.serializersModule.serializer(it), body) }
        } catch (e: IllegalArgumentException) { // includes SerializationException
            return ApiResult.Failure(ApiError.Serialization(e))
        }

        val retryPolicy = options.retry
            ?: group.retry
            ?: config.retryRules.firstOrNull { it.scope.includes(group.name) }?.policy
            ?: config.retryPolicy
        var attempt = 1
        while (true) {
            val response = send(method, path, query, jsonBody, options)
            val error = response.error ?: return decode(response, responseType, attempt)
            val delayMs = retryPolicy.nextDelayMs(error, attempt, response.retryAfterMs)
                ?: return ApiResult.Failure(error.withAttempts(attempt))
            delay(delayMs)
            attempt++
        }
    }

    /** One try, without retries. */
    private suspend fun send(
        method: String,
        path: String,
        query: Map<String, Any?>,
        jsonBody: String?,
        options: CallOptions,
    ): RawResponse = try {
        val url = listOf(config.baseUrl, group.basePath, path.trimStart('/'))
            .filter { it.isNotEmpty() }
            .joinToString("/")
        val headers = buildHeaders(config, group, options)
        val timeoutMs = options.requestTimeoutMs ?: config.requestTimeoutMs
        val response = httpClient.request(url) {
            this.method = HttpMethod(method)
            // One limit for the whole try. The other two are set as well, because
            // OkHttp would otherwise stop after its own 10-second defaults.
            timeout {
                requestTimeoutMillis = timeoutMs
                connectTimeoutMillis = timeoutMs
                socketTimeoutMillis = timeoutMs
            }
            query.forEach { (name, value) -> parameter(name, value) }
            headers.forEach { (name, value) -> header(name, value) }
            if (jsonBody != null) setBody(TextContent(jsonBody, ContentType.Application.Json))
        }
        val status = response.status.value
        val text = response.bodyAsText()
        RawResponse(
            status = status,
            text = text,
            error = if (response.status.isSuccess()) null else parseHttpError(status, text),
            retryAfterMs = response.headers[HttpHeaders.RetryAfter]?.toIntOrNull()
                ?.coerceAtLeast(0)?.times(1_000L),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        RawResponse(error = ApiError.Network(e))
    }

    @Suppress("UNCHECKED_CAST") // type is always typeOf<T>()
    private fun <T> decode(response: RawResponse, type: KType, attempt: Int): ApiResult<T> {
        if (type == typeOf<Unit>()) return ApiResult.Success(Unit as T, response.status)
        return try {
            val data = networkJson.decodeFromString(networkJson.serializersModule.serializer(type), response.text)
            ApiResult.Success(data as T, response.status)
        } catch (e: IllegalArgumentException) { // includes SerializationException
            ApiResult.Failure(ApiError.Serialization(e, attempt))
        }
    }

    private class RawResponse(
        val status: Int = 0,
        val text: String = "",
        val error: ApiError? = null,
        val retryAfterMs: Long? = null,
    )
}