package com.galaxyrio.gracelauncher.assistant

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/**
 * Device acceptance still required: declare the dedicated non-exported same-UID service, then
 * use an external test provider whose getType/query/open/read/close each ignore interruption and
 * CancellationSignal in turn. Verify timeout <=31s, replacement/cancel/remove/close <=1s + scheduling,
 * main PID unchanged, worker PID dies, prior item survives failure, next real granted selection works,
 * revoked/no-grant URIs fail, and no persisted grants or candidate bytes survive. Repeat selections
 * to check that process/binding/thread counts do not grow. JVM fakes do not prove Binder/platform kill.
 */
class AttachmentProviderWorkerTest {
    @Test fun intakeTimeoutKeepsPreviousAttachmentAndPermitsNextSelection() = runBlocking {
        val blocked = BlockedProcess()
        val processes = ArrayDeque<AttachmentProviderProcess>().apply {
            add(SuccessfulProcess()); add(blocked); add(SuccessfulProcess())
        }
        val worker = AttachmentProviderWorker({ processes.removeFirst() }, 50, 200)
        val cache = Files.createTempDirectory("provider-intake-timeout").toFile()
        try {
            AttachmentIntake(worker, cache, "com.galaxyrio.gracelauncher").use { intake ->
                val previous = (intake.stage("content://provider/first") as AttachmentIntakeResult.Staged).attachment
                assertEquals(AttachmentIntakeResult.Rejected(AttachmentIntakeFailure.UNREADABLE),
                    withTimeout(2_000) { intake.stage("content://provider/blocked") })
                assertSame(previous, intake.active)
                assertTrue(previous.file.exists())
                assertTrue(intake.stage("content://provider/next") is AttachmentIntakeResult.Staged)
                assertFalse(previous.file.exists())
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun intakeReplacementReleasesMutexWithoutWaitingForProviderDeadline() = runBlocking {
        val blocked = BlockedProcess()
        val processes = ArrayDeque<AttachmentProviderProcess>().apply { add(blocked); add(SuccessfulProcess()) }
        val worker = AttachmentProviderWorker({ processes.removeFirst() }, 5_000, 200)
        val cache = Files.createTempDirectory("provider-intake").toFile()
        try {
            AttachmentIntake(worker, cache, "com.galaxyrio.gracelauncher").use { intake ->
                val old = async { intake.stage("content://provider/blocked") }
                blocked.entered.await()
                val next = withTimeout(2_000) { intake.stage("content://provider/next") }
                assertTrue(next is AttachmentIntakeResult.Staged)
                assertEquals(AttachmentIntakeResult.Rejected(AttachmentIntakeFailure.SUPERSEDED), old.await())
                assertEquals(1, cache.walkTopDown().count { it.name.startsWith("stage-") })
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun deadlineKillsUninterruptibleProviderAndNextSelectionSucceeds() = runBlocking {
        val blocked = BlockedProcess()
        val next = SuccessfulProcess()
        val processes = ArrayDeque<AttachmentProviderProcess>().apply { add(blocked); add(next) }
        val worker = AttachmentProviderWorker({ processes.removeFirst() }, deadlineMillis = 50, stopMillis = 200)
        val result = withTimeout(2_000) { worker.newCall().copy("content://provider/blocked", File("unused")) }
        assertEquals(ProviderCopyResult.Failed(AttachmentIntakeFailure.UNREADABLE), result)
        assertTrue(blocked.dead.isCompleted)
        assertEquals(ProviderCopyResult.Copied(AttachmentKind.TXT, 4),
            withTimeout(2_000) { worker.newCall().copy("content://provider/next", File("unused")) })
    }

    @Test fun replacementAndCancellationDoNotWaitForBlockedBinder() = runBlocking {
        val blocked = BlockedProcess()
        val processes = ArrayDeque<AttachmentProviderProcess>().apply { add(blocked); add(SuccessfulProcess()) }
        val worker = AttachmentProviderWorker({ processes.removeFirst() }, deadlineMillis = 5_000, stopMillis = 200)
        val oldCall = worker.newCall()
        val old = async { oldCall.copy("content://provider/blocked", File("unused")) }
        blocked.entered.await()
        oldCall.close()
        assertEquals(ProviderCopyResult.Failed(AttachmentIntakeFailure.SUPERSEDED), withTimeout(2_000) { old.await() })
        assertTrue(worker.newCall().copy("content://provider/next", File("unused")) is ProviderCopyResult.Copied)

        val cancelledProcess = BlockedProcess()
        val cancellable = AttachmentProviderWorker({ cancelledProcess }, 5_000, 200)
        val cancelled = async { cancellable.newCall().copy("content://provider/blocked", File("unused")) }
        cancelledProcess.entered.await()
        withTimeout(2_000) { cancelled.cancelAndJoin() }
        assertTrue(cancelledProcess.dead.isCompleted)
    }

    @Test fun noNewProcessIsStartedUntilPreviousDeathIsConfirmed() = runBlocking {
        val stuckDeath = object : AttachmentProviderProcess {
            override val stopped = CompletableDeferred<Unit>()
            override suspend fun copy(uri: String, destination: File): ProviderCopyResult = CompletableDeferred<ProviderCopyResult>().await()
            override fun close() = Unit
        }
        var starts = 0
        val worker = AttachmentProviderWorker({ starts++; if (starts == 1) stuckDeath else SuccessfulProcess() }, 30, 30)
        repeat(3) {
            assertTrue(withTimeout(1_000) { worker.newCall().copy("content://provider/blocked", File("unused")) } is ProviderCopyResult.Failed)
        }
        assertEquals(1, starts)
        stuckDeath.stopped.complete(Unit)
        assertTrue(withTimeout(1_000) { worker.newCall().copy("content://provider/next", File("unused")) } is ProviderCopyResult.Copied)
        assertEquals(2, starts)
    }

    /** Models Binder ignoring interrupts; only terminating the remote process releases its thread. */
    private class BlockedProcess : AttachmentProviderProcess {
        val entered = CompletableDeferred<Unit>()
        val dead = CompletableDeferred<Unit>()
        override val stopped get() = dead
        private val killed = CountDownLatch(1)
        override suspend fun copy(uri: String, destination: File): ProviderCopyResult {
            Thread {
                entered.complete(Unit)
                while (true) {
                    try { if (killed.await(2, TimeUnit.SECONDS)) break } catch (_: InterruptedException) { }
                }
                dead.complete(Unit)
            }.apply { isDaemon = true; start() }
            return CompletableDeferred<ProviderCopyResult>().await()
        }
        override fun close() { killed.countDown() }
    }

    private class SuccessfulProcess : AttachmentProviderProcess {
        override val stopped = CompletableDeferred<Unit>()
        override suspend fun copy(uri: String, destination: File) = ProviderCopyResult.Copied(AttachmentKind.TXT, 4)
        override fun close() { stopped.complete(Unit) }
    }
}
