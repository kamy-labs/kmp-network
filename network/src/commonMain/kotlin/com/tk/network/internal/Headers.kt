package com.tk.network.internal

import com.tk.network.ApiGroup
import com.tk.network.CallOptions
import com.tk.network.NetworkConfig
import com.tk.network.includes
import io.ktor.http.HttpHeaders

/** All headers for one try. Later sources replace earlier ones; names ignore upper and lower case. */
internal suspend fun buildHeaders(
    config: NetworkConfig,
    group: ApiGroup,
    options: CallOptions,
): Map<String, String> {
    val headers = LinkedHashMap<String, Pair<String, String>>()
    fun add(source: Map<String, String>) {
        source.forEach { (name, value) -> headers[name.lowercase()] = name to value }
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