package com.tk.network.internal

import com.tk.network.ApiError
import com.tk.network.ApiGroup
import com.tk.network.CallOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class) // currentTime, runCurrent
class PendingCallsTest {
    private var callMs = 3_000L
    private val pendingCalls = PendingCalls()

    /** The error, or null when the call went through. */
    private suspend fun send(call: ApiCall): ApiError? = try {
        pendingCalls.track(call) { delay(callMs) }
        null
    } catch (e: ApiErrorException) {
        e.error
    }

    private fun request(options: CallOptions = CallOptions(), group: ApiGroup = ApiGroup.Default) =
        ApiCall(group, options)

    private val important = request(CallOptions(finishBeforeLogout = true))

    @Test
    fun logoutWaitsForAnImportantCall() = runTest {
        val call = async { send(important) }
        runCurrent()

        pendingCalls.afterPendingCalls(10_000) { assertEquals(3_000, currentTime) }

        assertNull(call.await())
    }

    @Test
    fun aGroupCanBeImportantAndACallCanOptOut() = runTest {
        val group = ApiGroup("payments", finishBeforeLogout = true)
        launch { send(request(group = group)) }
        runCurrent()
        pendingCalls.afterPendingCalls(10_000) { assertEquals(3_000, currentTime) }

        launch { send(request(CallOptions(finishBeforeLogout = false), group)) }
        runCurrent()
        pendingCalls.afterPendingCalls(10_000) { assertEquals(3_000, currentTime) }
    }

    @Test
    fun logoutDoesNotWaitForANormalCall() = runTest {
        val call = async { send(request()) }
        runCurrent()

        pendingCalls.afterPendingCalls(10_000) { assertEquals(0, currentTime) }

        assertNull(call.await())
    }

    @Test
    fun logoutStopsWaitingAtTheTimeLimitWithoutCancellingTheCall() = runTest {
        callMs = 60_000
        val call = async { send(important) }
        runCurrent()

        pendingCalls.afterPendingCalls(10_000) { assertEquals(10_000, currentTime) }

        assertNull(call.await())
    }

    @Test
    fun newCallsAreRefusedDuringALogoutUnlessTheyNeedNoToken() = runTest {
        launch { send(important) }
        runCurrent()
        val logout = launch { pendingCalls.afterPendingCalls(10_000) { delay(1_000) } }
        runCurrent()

        assertEquals(ApiError.SessionChanging, send(request()))
        assertEquals(ApiError.SessionChanging, send(important))
        assertNull(send(request(CallOptions(auth = false))))

        logout.join()
        assertNull(send(request()))
    }

    @Test
    fun callsAreAcceptedAgainAfterAFailedOrCancelledLogout() = runTest {
        assertFailsWith<IllegalStateException> { pendingCalls.afterPendingCalls(10_000) { error("failed") } }
        assertNull(send(request()))

        val logout = launch { pendingCalls.afterPendingCalls(10_000) { awaitCancellation() } }
        runCurrent()
        logout.cancelAndJoin()
        assertNull(send(request()))
    }

    @Test
    fun aCancelledCallIsNotWaitedFor() = runTest {
        val call = launch { send(important) }
        runCurrent()
        call.cancelAndJoin()

        pendingCalls.afterPendingCalls(10_000) { assertEquals(0, currentTime) }
    }

    @Test
    fun callsAreRefusedUntilTheLastOverlappingLogoutIsDone() = runTest {
        val long = launch { pendingCalls.afterPendingCalls(10_000) { delay(5_000) } }
        pendingCalls.afterPendingCalls(10_000) { delay(1_000) }

        assertEquals(ApiError.SessionChanging, send(request()))
        long.join()
        assertNull(send(request()))
    }

    @Test
    fun overlappingBlocksRunOneAfterAnother() = runTest {
        val steps = mutableListOf<String>()
        val link = launch {
            pendingCalls.afterPendingCalls(10_000) {
                steps += "link starts"
                delay(1_000)
                steps += "link ends"
            }
        }
        runCurrent()

        pendingCalls.afterPendingCalls(10_000) { steps += "logout" }

        link.join()
        assertEquals(listOf("link starts", "link ends", "logout"), steps)
    }
}
