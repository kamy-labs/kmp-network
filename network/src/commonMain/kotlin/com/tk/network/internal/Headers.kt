package com.tk.network.internal

import com.tk.network.ApiGroup
import com.tk.network.CallOptions
import com.tk.network.NetworkConfig
import com.tk.network.includes
import io.ktor.client.plugins.api.ClientPlugin
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders

/** Sets the headers of each try, so a retry gets the current values. */
internal fun headersPlugin(config: NetworkConfig): ClientPlugin<Unit> = createClientPlugin("ApiHeaders") {
    on(Send) { request ->
        val call = request.apiCall
        // Replaces the defaults that Ktor has already set, such as Accept.
        buildHeaders(config, call.group, call.options).forEach { [name, value] -> request.headers[name] = value }
        call.sent++
        proceed(request)
    }
}

/** All headers for one try. Later sources replace earlier ones; names ignore upper and lower case. */
internal suspend fun buildHeaders(
    config: NetworkConfig,
    group: ApiGroup,
    options: CallOptions,
): Map<String, String> {
    val headers = LinkedHashMap<String, Pair<String, String>>()
    fun add(source: Map<String, String>) {
        source.forEach { [name, value] -> headers[name.lowercase()] = name to value }
    }

    add(config.defaultHeaders)
    config.headerProviders.filter { it.scope.includes(group.name) }.forEach { add(it.provider.headers()) }
    add(group.headers)
    group.headerProviders.forEach { add(it.headers()) }
    add(options.headers)

    options.skipHeaders.forEach { headers.remove(it.lowercase()) }
    headers.remove(HttpHeaders.Authorization.lowercase()) // only the library may set the token
    return headers.values.toMap()
}
