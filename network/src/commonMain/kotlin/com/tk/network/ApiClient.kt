package com.tk.network

import com.tk.network.internal.ApiRequest
import com.tk.network.internal.ApiResponse
import com.tk.network.internal.SenderChain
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
    private val chain: SenderChain,
    private val group: ApiGroup = ApiGroup.Default,
) {
    public constructor(config: NetworkConfig) : this(config, createHttpClient(config))

    internal constructor(config: NetworkConfig, httpClient: HttpClient) :
            this(createSenderChain(config, httpClient))

    /**
     * A view of this client for one set of APIs, with its own path, headers and retries.
     * It shares the connections and global settings. Groups don't nest.
     */
    public fun group(name: String, block: ApiGroupConfig.() -> Unit = {}): ApiClient =
        ApiClient(chain, ApiGroupConfig().apply(block).build(name))

    /**
     * Gets new tokens now, even if the current one is still valid. Joins a refresh that is already running.
     * Fails with [ApiError.SessionExpired] when signed out, or when the config has no token store,
     * and with [ApiError.SessionChanging] during [afterPendingCalls], except on the client passed to its block.
     */
    public suspend fun refreshToken(): ApiResult<Unit> {
        val result = chain.tokens?.refreshNow { chain.pendingCalls?.refusesNewCalls == true }
        return when (result) {
            is TokenResult.Valid -> ApiResult.Success(Unit, 200)
            is TokenResult.Failed -> ApiResult.Failure(result.error)
            TokenResult.SignedOut, null -> ApiResult.Failure(ApiError.SessionExpired)
        }
    }

    /**
     * For logout, account deletion and link: refuses new calls that need a token, waits up to [timeoutMs]
     * for the running ones marked `finishBeforeLogout`, then runs [block].
     * Until [block] is done, only calls made with the client passed to it are let through. Other calls fail
     * with [ApiError.SessionChanging], also running ones that need another try or a new token.
     *
     * A token refresh that is already running is finished first, even if that takes longer than [timeoutMs].
     * Blocks run one after another, so read the tokens inside [block]: an earlier one may have changed them.
     * Inside [block], don't call this again on another client: it would wait for itself and never return.
     */
    public suspend fun <T> afterPendingCalls(timeoutMs: Long = 10_000, block: suspend (ApiClient) -> T): T {
        val pendingCalls = chain.pendingCalls ?: return block(this)
        val letThrough = ApiClient(SenderChain(pendingCalls.next, chain.tokens), group)
        return pendingCalls.afterPendingCalls(timeoutMs) { block(letThrough) }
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

        val response = chain.sender.send(ApiRequest(method, path, query, jsonBody, group, options))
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
