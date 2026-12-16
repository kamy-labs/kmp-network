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
class PendingCallsSenderTest {
    private var callMs = 3_000L
    private val sender = PendingCallsSender {
        delay(callMs)
        ApiResponse(status = 200)
    }

    private fun request(options: CallOptions = CallOptions(), group: ApiGroup = ApiGroup.Default) =
        ApiRequest("GET", "/x", emptyMap(), null, group, options)

    private val important = request(CallOptions(finishBeforeLogout = true))

    @Test
    fun logoutWaitsForAnImportantCall() = runTest {
        val call = async { sender.send(important) }
        runCurrent()

        sender.afterPendingCalls(10_000) { assertEquals(3_000, currentTime) }

        assertEquals(200, call.await().status)
    }

    @Test
    fun aGroupCanBeImportantAndACallCanOptOut() = runTest {
        val group = ApiGroup("payments", finishBeforeLogout = true)
        launch { sender.send(request(group = group)) }
        runCurrent()
        sender.afterPendingCalls(10_000) { assertEquals(3_000, currentTime) }

        launch { sender.send(request(CallOptions(finishBeforeLogout = false), group)) }
        runCurrent()
        sender.afterPendingCalls(10_000) { assertEquals(3_000, currentTime) }
    }

    @Test
    fun logoutDoesNotWaitForANormalCall() = runTest {
        val call = async { sender.send(request()) }
        runCurrent()

        sender.afterPendingCalls(10_000) { assertEquals(0, currentTime) }

        assertEquals(200, call.await().status)
    }

    @Test
    fun logoutStopsWaitingAtTheTimeLimitWithoutCancellingTheCall() = runTest {
        callMs = 60_000
        val call = async { sender.send(important) }
        runCurrent()

        sender.afterPendingCalls(10_000) { assertEquals(10_000, currentTime) }

        assertEquals(200, call.await().status)
    }

    @Test
    fun newCallsAreRefusedDuringALogoutUnlessTheyNeedNoToken() = runTest {
        launch { sender.send(important) }
        runCurrent()
        val logout = launch { sender.afterPendingCalls(10_000) { delay(1_000) } }
        runCurrent()

        assertEquals(ApiError.SessionChanging, sender.send(request()).error)
        assertEquals(ApiError.SessionChanging, sender.send(important).error)
        assertNull(sender.send(request(CallOptions(auth = false))).error)

        logout.join()
        assertNull(sender.send(request()).error)
    }

    @Test
    fun callsAreAcceptedAgainAfterAFailedOrCancelledLogout() = runTest {
        assertFailsWith<IllegalStateException> { sender.afterPendingCalls(10_000) { error("failed") } }
        assertNull(sender.send(request()).error)

        val logout = launch { sender.afterPendingCalls(10_000) { awaitCancellation() } }
        runCurrent()
        logout.cancelAndJoin()
        assertNull(sender.send(request()).error)
    }

    @Test
    fun aCancelledCallIsNotWaitedFor() = runTest {
        val call = launch { sender.send(important) }
        runCurrent()
        call.cancelAndJoin()

        sender.afterPendingCalls(10_000) { assertEquals(0, currentTime) }
    }

    @Test
    fun callsAreRefusedUntilTheLastOverlappingLogoutIsDone() = runTest {
        val long = launch { sender.afterPendingCalls(10_000) { delay(5_000) } }
        sender.afterPendingCalls(10_000) { delay(1_000) }

        assertEquals(ApiError.SessionChanging, sender.send(request()).error)
        long.join()
        assertNull(sender.send(request()).error)
    }

    @Test
    fun overlappingBlocksRunOneAfterAnother() = runTest {
        val steps = mutableListOf<String>()
        val link = launch {
            sender.afterPendingCalls(10_000) {
                steps += "link starts"
                delay(1_000)
                steps += "link ends"
            }
        }
        runCurrent()

        sender.afterPendingCalls(10_000) { steps += "logout" }

        link.join()
        assertEquals(listOf("link starts", "link ends", "logout"), steps)
    }
}
