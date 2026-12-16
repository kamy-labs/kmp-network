package com.tk.network

public class NetworkConfig internal constructor(
    public val baseUrl: String,
    public val defaultHeaders: Map<String, String>,
    public val enableLogging: Boolean,
    public val retryPolicy: RetryPolicy,
    public val requestTimeoutMs: Long,
    public val headerProviders: List<ScopedHeaderProvider>,
    public val retryRules: List<ScopedRetryPolicy>,
    public val tokenStore: TokenStore?,
    public val tokenRefresher: TokenRefresher?,
    public val authErrorRules: AuthErrorRules,
    public val onSessionExpired: () -> Unit,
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
    /** Time limit for each try, from connecting to reading the whole response. */
    public var requestTimeoutMs: Long = 15_000
    /** Headers whose values can change, such as the language. */
    public var headerProviders: List<ScopedHeaderProvider> = emptyList()
    /** Retry policies for some API groups. The first match wins over [retryPolicy]. */
    public var retryRules: List<ScopedRetryPolicy> = emptyList()
    /** Where the tokens are kept. Null means no call sends a token. Set together with [tokenRefresher]. */
    public var tokenStore: TokenStore? = null
    /** How to get new tokens. Set together with [tokenStore]. */
    public var tokenRefresher: TokenRefresher? = null
    /** Which error responses mean that the token or the session has expired. */
    public var authErrorRules: AuthErrorRules = AuthErrorRules()
    /** Called once when the backend rejects the refresh. The tokens are already cleared. Must return quickly. */
    public var onSessionExpired: () -> Unit = {}

    internal fun build(): NetworkConfig {
        require(baseUrl.startsWith("https://") || baseUrl.startsWith("http://")) {
            "networkConfig: baseUrl must start with https:// or http://"
        }
        require(defaultHeaders.keys.none {
            it.equals("Authorization", ignoreCase = true)
        }) {
            "networkConfig: Authorization can't be set in defaultHeaders"
        }
        require(requestTimeoutMs > 0) { "networkConfig: requestTimeoutMs must be more than 0" }
        require((tokenStore == null) == (tokenRefresher == null)) {
            "networkConfig: set both tokenStore and tokenRefresher, or neither"
        }
        return NetworkConfig(
            baseUrl.trimEnd('/'),
            defaultHeaders.toMap(),
            enableLogging,
            retryPolicy,
            requestTimeoutMs,
            headerProviders.toList(),
            retryRules.toList(),
            tokenStore,
            tokenRefresher,
            authErrorRules,
            onSessionExpired,
        )
    }
}

public fun networkConfig(block: NetworkConfigBuilder.() -> Unit): NetworkConfig =
    NetworkConfigBuilder().apply(block).build()