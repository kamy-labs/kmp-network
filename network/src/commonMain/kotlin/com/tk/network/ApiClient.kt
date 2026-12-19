package com.tk.network

import com.tk.network.internal.ApiCall
import com.tk.network.internal.ApiCallKey
import com.tk.network.internal.ApiErrorException
import com.tk.network.internal.Route
import com.tk.network.internal.TokenResult
import com.tk.network.internal.createHttpClient
import com.tk.network.internal.httpError
import com.tk.network.internal.networkJson
import com.tk.network.internal.pendingCalls
import com.tk.network.internal.retryPolicyFor
import com.tk.network.internal.tokens
import com.tk.network.internal.use
import io.ktor.client.HttpClient
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlin.coroutines.cancellation.CancellationException
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlinx.serialization.serializer

/** Makes API calls. Create one per backend and keep it for the life of the app. */
public class ApiClient internal constructor(
    private val config: NetworkConfig,
    private val httpClient: HttpClient,
    private val group: ApiGroup = ApiGroup.Default,
    private val route: Route = Route.Normal,
) {
    public constructor(config: NetworkConfig) : this(config, createHttpClient(config))

    /**
     * A view of this client for one set of APIs, with its own path, headers and retries.
     * It shares the connections and global settings. Groups don't nest.
     */
    public fun group(name: String, block: ApiGroupConfig.() -> Unit = {}): ApiClient =
        ApiClient(config, httpClient, ApiGroupConfig().apply(block).build(name), route)

    /**
     * Gets new tokens now, even if the current one is still valid. Joins a refresh that is already running.
     * Fails with [ApiError.SessionExpired] when signed out, or when the config has no token store,
     * and with [ApiError.SessionChanging] during [afterPendingCalls], except on the client passed to its block.
     */
    public suspend fun refreshToken(): ApiResult<Unit> {
        val result = httpClient.tokens?.takeIf { route != Route.Bare }?.refreshNow {
            route == Route.Normal && httpClient.pendingCalls?.refusesNewCalls == true
        }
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
        val pendingCalls = httpClient.pendingCalls?.takeIf { route == Route.Normal } ?: return block(this)
        val letThrough = ApiClient(config, httpClient, group, Route.InsideLogout)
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

        val call = ApiCall(group, options, route)
        return try {
            val response = httpClient.request(urlOf(path)) {
                this.method = HttpMethod(method)
                attributes.put(ApiCallKey, call)
                retry { use(config.retryPolicyFor(call)) }
                setTimeout(options.requestTimeoutMs ?: config.requestTimeoutMs)
                query.forEach { [name, value] -> parameter(name, value) }
                if (jsonBody != null) setBody(TextContent(jsonBody, ContentType.Application.Json))
            }
            val error = response.httpError()
            if (error != null) {
                ApiResult.Failure(error.copy(attempts = call.sent))
            } else {
                decode(response.bodyAsText(), response.status.value, responseType, call.sent)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiErrorException) { // stopped by one of our plugins
            ApiResult.Failure(e.error)
        } catch (e: Exception) {
            ApiResult.Failure(ApiError.Network(e, attempts = call.sent.coerceAtLeast(1)))
        }
    }

    private fun urlOf(path: String): String =
        listOf(config.baseUrl, group.basePath, path.trimStart('/')).filter { it.isNotEmpty() }.joinToString("/")

    /**
     * One limit for the whole try. The other two are set as well, because
     * OkHttp would otherwise stop after its own 10-second defaults.
     */
    private fun HttpRequestBuilder.setTimeout(timeoutMs: Long) = timeout {
        requestTimeoutMillis = timeoutMs
        connectTimeoutMillis = timeoutMs
        socketTimeoutMillis = timeoutMs
    }

    @Suppress("UNCHECKED_CAST") // type is always typeOf<T>()
    private fun <T> decode(text: String, status: Int, type: KType, attempts: Int): ApiResult<T> {
        if (type == typeOf<Unit>()) return ApiResult.Success(Unit as T, status)
        return try {
            val data = networkJson.decodeFromString(networkJson.serializersModule.serializer(type), text)
            ApiResult.Success(data as T, status)
        } catch (e: IllegalArgumentException) { // includes SerializationException
            ApiResult.Failure(ApiError.Serialization(e, attempts))
        }
    }
}
