package com.tk.network.internal

import com.tk.network.ApiError
import com.tk.network.AuthErrorRules
import com.tk.network.matches
import kotlin.coroutines.cancellation.CancellationException

/** Puts a valid access token on the request. If the server rejects it, gets a new one and sends once more. */
internal class AuthSender(
    private val next: Sender,
    private val tokens: TokenRefreshCoordinator,
    private val rules: AuthErrorRules,
) : Sender {
    override suspend fun send(request: ApiRequest): ApiResponse {
        val needsToken = request.options.auth ?: request.group.auth
        if (!needsToken) return next.send(request)

        val token = when (val result = validToken(request)) {
            is TokenResult.Valid -> result.accessToken
            is TokenResult.Failed -> return noToken(result.error)
            TokenResult.SignedOut -> return next.send(request) // the server decides if a login is needed
        }
        val response = next.send(request.withAccessToken(token))
        val isRejected = response.error != null && rules.tokenExpired.matches(response.error)
        if (!isRejected) return response

        return when (val result = validToken(request, rejected = token)) {
            is TokenResult.Valid -> next.send(request.withAccessToken(result.accessToken)).withAttempts(2)
            is TokenResult.Failed -> noToken(result.error)
            TokenResult.SignedOut -> response
        }
    }

    private suspend fun validToken(request: ApiRequest, rejected: String? = null): TokenResult = try {
        tokens.validToken(request.generation, rejected).also {
            if (it is TokenResult.Valid) request.generation = it.generation
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) { // the token store can't be read
        TokenResult.Failed(ApiError.Network(e))
    }

    private fun noToken(error: ApiError) = ApiResponse(error = error, canRetry = false)
}