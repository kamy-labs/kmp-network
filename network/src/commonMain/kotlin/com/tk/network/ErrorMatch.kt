package com.tk.network

/** Matches an error response. A null [code] matches any error code. */
public data class ErrorMatch(
    val status: Int,
    val code: String? = null,
)