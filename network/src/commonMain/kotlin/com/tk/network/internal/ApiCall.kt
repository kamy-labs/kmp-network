package com.tk.network.internal

import com.tk.network.ApiError
import com.tk.network.ApiGroup
import com.tk.network.CallOptions
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.util.AttributeKey

/** Which plugins handle a call. */
internal enum class Route {
    /** All of them. */
    Normal,

    /** Made by a logout or link itself, so it doesn't wait for one. */
    InsideLogout,

    /** The refresh call: no token and no retries. */
    Bare,
}

/** What our plugins know about a call. All tries of a call share one object. */
internal class ApiCall(
    val group: ApiGroup,
    val options: CallOptions,
    val route: Route = Route.Normal,
) {
    /** The session this call belongs to. Set on the first try and kept for the next ones. */
    var generation: Long? = null

    /**
     * True while a logout or link that this call is not part of is running. The call then gets no token,
     * because a refresh could end the session.
     */
    var isSessionChanging: () -> Boolean = { false }

    /** Number of times the request was sent. */
    var sent: Int = 0

    val needsToken: Boolean get() = route != Route.Bare && (options.auth ?: group.auth)
    val finishBeforeLogout: Boolean get() = options.finishBeforeLogout ?: group.finishBeforeLogout
}

internal val ApiCallKey = AttributeKey<ApiCall>("ApiCall")

internal val HttpRequestBuilder.apiCall: ApiCall get() = attributes[ApiCallKey]

/** Stops a call from inside a plugin. Never retried, and turned into a result by `ApiClient`. */
internal class ApiErrorException(val error: ApiError) : Exception("Call stopped: $error")
