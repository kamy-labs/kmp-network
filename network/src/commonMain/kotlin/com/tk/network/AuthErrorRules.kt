package com.tk.network

/** Which error responses are about the session. The defaults treat every 401 that way. */
public class AuthErrorRules(
    /** On a normal call: refresh the token and try once more. */
    public val tokenExpired: Set<ErrorMatch> = setOf(ErrorMatch(status = 401)),
    /** On the refresh call: the session is over. */
    public val sessionInvalid: Set<ErrorMatch> = setOf(ErrorMatch(status = 401)),
)

internal fun Set<ErrorMatch>.matches(error: ApiError): Boolean =
    error is ApiError.Http && any { it.status == error.status && (it.code == null || it.code == error.code) }