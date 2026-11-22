package com.galaxyrio.gracelauncher.assistant

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ConversationReleaseTest {
    private val log = mutableListOf<String>()

    private suspend fun release(inFlight: Boolean, done: suspend () -> Unit = { log += "await" }, cancel: () -> Unit = { log += "cancel" },
        close: () -> Unit = { log += "close" }, timeoutMs: Long = 3_000) =
        releaseConversation(inFlight, cancel, done, close, timeoutMs)

    @Test fun inFlightOrdersCancelAwaitClose() = runBlocking {
        assertTrue(release(true))
        assertEquals(listOf("cancel", "await", "close"), log)
    }

    @Test fun timeoutAbandonsWithoutClose() = runBlocking {
        assertFalse(release(true, done = { log += "await"; awaitCancellation() }, timeoutMs = 50))
        assertEquals(listOf("cancel", "await"), log)
    }

    @Test fun normalCompletionClosesOnceWithoutCancel() = runBlocking {
        assertTrue(release(false))
        assertEquals(listOf("close"), log)
    }

    @Test fun doubleCancelIsHarmless() = runBlocking {
        var cancels = 0
        release(true, cancel = { cancels++; throw IllegalStateException("already cancelled") })
        release(true, cancel = { cancels++ })
        assertEquals(2, cancels)
        assertEquals(listOf("await", "close", "await", "close"), log)
    }

    @Test fun closeFailureDoesNotThrow() = runBlocking {
        release(true, close = { throw IllegalStateException("closed already") })
        assertEquals(listOf("cancel", "await"), log)
    }

    @Test fun cancelledCallerStillDrainsAndKeepsCancellation() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation(); Unit } catch (e: CancellationException) {
                release(true, done = { log += "await"; gate.await() })
                throw e
            }
        }
        job.cancel()
        while (log.isEmpty()) kotlinx.coroutines.yield()
        assertEquals(listOf("cancel", "await"), log) // close must wait for the native-done signal
        gate.complete(Unit)
        try { job.await(); fail() } catch (_: CancellationException) {}
        assertEquals(listOf("cancel", "await", "close"), log)
    }
}
