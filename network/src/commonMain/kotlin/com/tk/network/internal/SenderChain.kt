package com.tk.network.internal

import com.tk.network.NetworkConfig
import io.ktor.client.HttpClient

/** Puts the chain together: retry, then send. */
internal fun createSender(config: NetworkConfig, httpClient: HttpClient): Sender =
    RetrySender(HttpSender(config, httpClient), config)