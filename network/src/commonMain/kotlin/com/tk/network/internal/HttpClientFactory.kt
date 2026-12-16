package com.tk.network.internal

import com.tk.network.NetworkConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.plugins.logging.SIMPLE
import io.ktor.http.HttpHeaders

/** OkHttp on Android, Darwin on iOS. */
internal expect fun platformEngine(): HttpClientEngine

internal fun createHttpClient(
    config: NetworkConfig,
    engine: HttpClientEngine = platformEngine(),
): HttpClient = HttpClient(engine) {
    install(HttpTimeout) // the limits are set on each request, in ApiClient     ← add
    if (config.enableLogging) {
        install(Logging) {
            logger = Logger.SIMPLE
            level = LogLevel.HEADERS
            // Host headers can hold keys, so their values are hidden too.
            sanitizeHeader { name ->
                name.equals(HttpHeaders.Authorization, ignoreCase = true) ||
                        config.defaultHeaders.keys.any { it.equals(name, ignoreCase = true) }
            }
        }
    }
}