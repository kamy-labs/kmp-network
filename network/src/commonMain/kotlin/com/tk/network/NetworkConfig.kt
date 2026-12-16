package com.tk.network

public class NetworkConfig internal constructor(
    public val baseUrl: String,
    public val defaultHeaders: Map<String, String>,
    public val enableLogging: Boolean,
    public val retryPolicy: RetryPolicy,
)

public class NetworkConfigBuilder internal constructor() {
    /** Required, for example `https://api.example.com`. */
    public var baseUrl: String = ""
    /** Fixed headers sent with every request. */
    public var defaultHeaders: Map<String, String> = emptyMap()
    /** Logs URLs and headers, never bodies. Turn on in debug builds only. */
    public var enableLogging: Boolean = false
    /** Used by every call that has no retry policy of its own. */
    public var retryPolicy: RetryPolicy = RetryPolicy(maxRetries = 2)

    internal fun build(): NetworkConfig {
        require(baseUrl.startsWith("https://") || baseUrl.startsWith("http://")) {
            "networkConfig: baseUrl must start with https:// or http://"
        }
        require(defaultHeaders.keys.none {
            it.equals("Authorization", ignoreCase = true)
        }) {
            "networkConfig: Authorization can't be set in defaultHeaders"
        }
        return NetworkConfig(
            baseUrl.trimEnd('/'),
            defaultHeaders.toMap(),
            enableLogging, retryPolicy
        )
    }
}

public fun networkConfig(block: NetworkConfigBuilder.() -> Unit): NetworkConfig =
    NetworkConfigBuilder().apply(block).build()