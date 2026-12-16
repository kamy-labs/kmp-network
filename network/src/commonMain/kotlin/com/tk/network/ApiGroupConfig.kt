package com.tk.network

/** Settings shared by a group of APIs. See [ApiClient.group]. */
public class ApiGroupConfig internal constructor() {
    /** Added between the base URL and the path, for example `/payments/v1`. */
    public var basePath: String = ""
    /** Fixed headers for this group. */
    public var headers: Map<String, String> = emptyMap()
    /** Changing headers for this group. */
    public var headerProviders: List<HeaderProvider> = emptyList()
    /** Null uses the matching retry rule, then the policy from [NetworkConfig]. */
    public var retry: RetryPolicy? = null
    /** Whether calls send the access token. Turn off for public APIs such as login. */
    public var auth: Boolean = true

    internal fun build(name: String): ApiGroup {
        require(name.isNotBlank() && name != ApiGroup.DEFAULT_NAME) {
            "group: the name can't be blank or \"${ApiGroup.DEFAULT_NAME}\""
        }
        require("://" !in basePath) { "group: basePath must be a path, not a full URL" }
        return ApiGroup(name, basePath.trim('/'), headers.toMap(), headerProviders.toList(), retry, auth)
    }
}

internal class ApiGroup(
    val name: String,
    val basePath: String = "",
    val headers: Map<String, String> = emptyMap(),
    val headerProviders: List<HeaderProvider> = emptyList(),
    val retry: RetryPolicy? = null,
    val auth: Boolean = true,
) {
    companion object {
        const val DEFAULT_NAME = "default"
        val Default = ApiGroup(DEFAULT_NAME)
    }
}