package com.tk.network

import com.tk.network.internal.ApiRequest
import com.tk.network.internal.ApiResponse
import com.tk.network.internal.Sender
import com.tk.network.internal.SenderChain
import com.tk.network.internal.TokenRefreshCoordinator
import com.tk.network.internal.TokenResult
import com.tk.network.internal.createHttpClient
import com.tk.network.internal.createSenderChain
import com.tk.network.internal.networkJson
import io.ktor.client.HttpClient
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlinx.serialization.serializer

/** Makes API calls. Create one per backend and keep it for the life of the app. */
public class ApiClient internal constructor(
    private val sender: Sender,
    private val group: ApiGroup = ApiGroup.Default,
    private val tokens: TokenRefreshCoordinator? = null,
) {
    public constructor(config: NetworkConfig) : this(config, createHttpClient(config))

    internal constructor(config: NetworkConfig, httpClient: HttpClient) :
            this(createSenderChain(config, httpClient))

    private constructor(chain: SenderChain) : this(chain.sender, tokens = chain.tokens)

    /**
     * A view of this client for one set of APIs, with its own path, headers and retries.
     * It shares the connections and global settings. Groups don't nest.
     */
    public fun group(name: String, block: ApiGroupConfig.() -> Unit = {}): ApiClient =
        ApiClient(sender, ApiGroupConfig().apply(block).build(name), tokens)

    /**
     * Gets new tokens now, even if the current one is still valid. Joins a refresh that is already running.
     * Fails with [ApiError.SessionExpired] when signed out, or when the config has no token store.
     */
    public suspend fun refreshToken(): ApiResult<Unit> = when (val result = tokens?.refreshNow()) {
        is TokenResult.Valid -> ApiResult.Success(Unit, 200)
        is TokenResult.Failed -> ApiResult.Failure(result.error)
        TokenResult.SignedOut, null -> ApiResult.Failure(ApiError.SessionExpired)
    }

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

        val response = sender.send(ApiRequest(method, path, query, jsonBody, group, options))
        return response.error?.let { ApiResult.Failure(it) } ?: decode(response, responseType)
    }

    @Suppress("UNCHECKED_CAST") // type is always typeOf<T>()
    private fun <T> decode(response: ApiResponse, type: KType): ApiResult<T> {
        if (type == typeOf<Unit>()) return ApiResult.Success(Unit as T, response.status)
        return try {
            val data = networkJson.decodeFromString(networkJson.serializersModule.serializer(type), response.text)
            ApiResult.Success(data as T, response.status)
        } catch (e: IllegalArgumentException) { // includes SerializationException
            ApiResult.Failure(ApiError.Serialization(e, response.attempts))
        }
    }
}