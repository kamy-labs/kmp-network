package com.tk.network.internal

import com.tk.network.ApiError
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@OptIn(ExperimentalSerializationApi::class)
internal val networkJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

@Serializable
internal data class ErrorEnvelope(val error: ErrorBody? = null)

@Serializable
internal data class ErrorBody(
    val code: String? = null,
    val message: String? = null,
)

/** Reads the error envelope. A body in any other format still gives an [ApiError.Http]. */
internal fun parseHttpError(status: Int, body: String): ApiError.Http {
    val error = try {
        networkJson.decodeFromString<ErrorEnvelope>(body).error
    } catch (_: SerializationException) {
        null
    }
    return ApiError.Http(status = status, code = error?.code, message = error?.message)
}