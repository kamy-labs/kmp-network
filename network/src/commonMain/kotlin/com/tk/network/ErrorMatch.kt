package com.tk.network

/** The outcome of an API call. Failures are returned, not thrown. */
public sealed interface ApiResult<out T> {
    public data class Success<T>(val data: T, val status: Int) : ApiResult<T>
    public data class Failure(val error: ApiError) : ApiResult<Nothing>
}