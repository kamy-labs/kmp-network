package com.tk.network.internal

import com.tk.network.ApiClient
import com.tk.network.ApiError
import com.tk.network.NetworkConfig
import com.tk.network.TokenRefresher
import com.tk.network.TokenStore
import com.tk.network.matches
import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.ClientPlugin
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.takeFrom
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.util.AttributeKey
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

private val TokensKey = AttributeKey<TokenRefreshCoordinator>("Tokens")

/** Null when the config has no token store. */
internal val HttpClient.tokens: TokenRefreshCoordinator? get() = attributes.getOrNull(TokensKey)

/**
 * Puts a valid access token on the request. If the server rejects it, gets a new one and sends once more.
 *
 * Ktor's own `bearer` provider is not used because it doesn't know which session a call belongs to,
 * and can't report why a refresh failed.
 */
internal fun authPlugin(config: NetworkConfig, store: TokenStore, refresher: TokenRefresher): ClientPlugin<Unit> =
    createClientPlugin("SessionAuth") {
        val bareClient = ApiClient(config, client, route = Route.Bare)
        val tokens = TokenRefreshCoordinator(
            store = store,
            rules = config.authErrorRules,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            now = { Clock.System.now().toEpochMilliseconds() },
            onSessionExpired = config.onSessionExpired,
            refresh = { refresher.refresh(it, bareClient) },
        )
        client.attributes.put(TokensKey, tokens)

        on(Send) { request ->
            val call = request.apiCall
            if (!call.needsToken) return@on proceed(request)

            // Signed out: send without a token, the server decides if a login is needed.
            val token = tokens.tokenFor(call) ?: return@on proceed(request)
            val first = proceed(request.copyWithToken(token))
            val error = first.response.httpError()
            if (error == null || !config.authErrorRules.tokenExpired.matches(error)) return@on first

            val newToken = tokens.tokenFor(call, rejected = token) ?: return@on first
            proceed(request.copyWithToken(newToken))
        }
    }

/** Null when signed out. Throws [ApiErrorException] when no valid token could be had. */
private suspend fun TokenRefreshCoordinator.tokenFor(call: ApiCall, rejected: String? = null): String? {
    val result = try {
        validToken(call.generation, rejected, call.isSessionChanging)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) { // the token store can't be read
        TokenResult.Failed(ApiError.Network(e))
    }
    return when (result) {
        is TokenResult.Valid -> result.accessToken.also { call.generation = result.generation }
        is TokenResult.Failed -> throw ApiErrorException(result.error)
        TokenResult.SignedOut -> null
    }
}

/** Null for a 2xx status. */
internal suspend fun HttpResponse.httpError(): ApiError.Http? =
    if (status.isSuccess()) null else parseHttpError(status.value, bodyAsText())

/** A copy has a job of its own, so each send gets its full time limit. It ends together with the original. */
private fun HttpRequestBuilder.copyWithToken(token: String): HttpRequestBuilder {
    val copy = HttpRequestBuilder().takeFrom(this)
    val job = copy.executionContext as CompletableJob
    executionContext.invokeOnCompletion { cause ->
        if (cause == null) job.complete() else job.completeExceptionally(cause)
    }
    copy.bearerAuth(token)
    return copy
}
