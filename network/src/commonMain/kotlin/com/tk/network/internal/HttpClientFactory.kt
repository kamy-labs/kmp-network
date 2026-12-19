package com.tk.network.internal

import com.tk.network.NetworkConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.plugins.logging.SIMPLE

private val loggedHeaders = setOf(
    "accept",
    "accept-language",
    "cache-control",
    "content-length",
    "content-type",
    "date",
    "retry-after",
)

/** OkHttp on Android, Darwin on iOS. */
internal expect fun platformEngine(): HttpClientEngine

/** The order matters: the first plugin is the outermost one, like the first interceptor in OkHttp. */
internal fun createHttpClient(
    config: NetworkConfig,
    engine: HttpClientEngine = platformEngine(),
): HttpClient = HttpClient(engine) {
    val store = config.tokenStore
    val refresher = config.tokenRefresher
    val hasSession = store != null && refresher != null

    if (hasSession) install(PendingCallsPlugin)
    install(HttpRequestRetry) // the policy is set on each request, in ApiClient
    if (hasSession) install(authPlugin(config, store, refresher))
    install(headersPlugin(config))
    install(HttpTimeout) // the limits are set on each request, in ApiClient

    // Ktor would put redirects first. The auth plugin would then add the token again
    // after a redirect to another host, where Ktor has just removed it.
    followRedirects = false
    install(HttpRedirect)

    if (config.enableLogging) {
        install(Logging) {
            logger = Logger.SIMPLE
            level = LogLevel.HEADERS
            // Any other header could hold a key or token, so its value is hidden.
            sanitizeHeader { name -> name.lowercase() !in loggedHeaders }
        }
    }
}
