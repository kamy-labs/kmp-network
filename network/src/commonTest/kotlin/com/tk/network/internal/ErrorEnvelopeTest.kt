package com.tk.network.internal

import com.tk.network.ApiError
import kotlin.test.Test
import kotlin.test.assertEquals

class ErrorEnvelopeTest {
    @Test
    fun readsCodeAndMessage() {
        val body = """{"error":{"code":"AUTH_VALIDATION_FAILED","message":"Request is invalid"}}"""

        assertEquals(
            ApiError.Http(400, "AUTH_VALIDATION_FAILED", "Request is invalid"),
            parseHttpError(400, body),
        )
    }

    @Test
    fun ignoresUnknownFields() {
        val body = """{"error":{"code":"X","traceId":"1"},"extra":true}"""

        assertEquals(ApiError.Http(409, "X", null), parseHttpError(409, body))
    }

    @Test
    fun keepsStatusWhenBodyIsNotAnEnvelope() {
        val expected = ApiError.Http(502, null, null)

        assertEquals(expected, parseHttpError(502, "<html>Bad gateway</html>"))
        assertEquals(expected, parseHttpError(502, ""))
    }
}