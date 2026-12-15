package com.tk.network

import com.tk.network.internal.createHttpClient
import com.tk.network.internal.networkJson
import com.tk.network.internal.parseHttpError
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlin.coroutines.cancellation.CancellationException
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlinx.serialization.serializer

/** Makes API calls. Create one per backend and keep it for the life of the app. */
public class ApiClient internal constructor(
    private val config: NetworkConfig,
    private val httpClient: HttpClient,
) {
    public constructor(config: NetworkConfig) : this(config, createHttpClient(config))

    /** Null values in [query] are left out. Use `T = Unit` to ignore the response body. */
    public suspend inline fun <reified T> get(
        path: String,
        query: Map<String, Any?> = emptyMap(),
    ): ApiResult<T> = execute("GET", path, typeOf<T>(), query = query)

    public suspend inline fun <reified T, reified B> post(path: String, body: B): ApiResult<T> =
        execute("POST", path, typeOf<T>(), body = body, bodyType = typeOf<B>())

    public suspend inline fun <reified T, reified B> put(path: String, body: B): ApiResult<T> =
        execute("PUT", path, typeOf<T>(), body = body, bodyType = typeOf<B>())

    public suspend inline fun <reified T> delete(path: String): ApiResult<T> =
        execute("DELETE", path, typeOf<T>())

    @PublishedApi
    internal suspend fun <T> execute(
        method: String,
        path: String,
        responseType: KType,
        query: Map<String, Any?> = emptyMap(),
        body: Any? = null,
        bodyType: KType? = null,
    ): ApiResult<T> {
        val jsonBody = try {
            bodyType?.let { networkJson.encodeToString(networkJson.serializersModule.serializer(it), body) }
        } catch (e: IllegalArgumentException) { // includes SerializationException
            return ApiResult.Failure(ApiError.Serialization(e))
        }

        val status: Int
        val isSuccess: Boolean
        val text: String
        try {
            val response = httpClient.request("${config.baseUrl}/${path.trimStart('/')}") {
                this.method = HttpMethod(method)
                query.forEach { (name, value) -> parameter(name, value) }
                config.defaultHeaders.forEach { (name, value) -> header(name, value) }
                if (jsonBody != null) setBody(TextContent(jsonBody, ContentType.Application.Json))
            }
            status = response.status.value
            isSuccess = response.status.isSuccess()
            text = response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ApiResult.Failure(ApiError.Network(e))
        }

        if (!isSuccess) return ApiResult.Failure(parseHttpError(status, text))
        return decode(text, status, responseType)
    }

    @Suppress("UNCHECKED_CAST") // responseType is always typeOf<T>()
    private fun <T> decode(text: String, status: Int, type: KType): ApiResult<T> {
        if (type == typeOf<Unit>()) return ApiResult.Success(Unit as T, status)
        return try {
            val data = networkJson.decodeFromString(networkJson.serializersModule.serializer(type), text)
            ApiResult.Success(data as T, status)
        } catch (e: IllegalArgumentException) { // includes SerializationException
            ApiResult.Failure(ApiError.Serialization(e))
        }
    }
}