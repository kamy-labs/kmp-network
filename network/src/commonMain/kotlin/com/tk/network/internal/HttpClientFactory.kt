package com.tk.network.internal

import com.tk.network.NetworkConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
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

internal fun createHttpClient(
    config: NetworkConfig,
    engine: HttpClientEngine = platformEngine(),
): HttpClient = HttpClient(engine) {
    install(HttpTimeout) // the limits are set on each request, in ApiClient
    if (config.enableLogging) {
        install(Logging) {
            logger = Logger.SIMPLE
            level = LogLevel.HEADERS
            // Any other header could hold a key or token, so its value is hidden.
            sanitizeHeader { name -> name.lowercase() !in loggedHeaders }
        }
    }
}