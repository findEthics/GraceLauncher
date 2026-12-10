package com.galaxyrio.gracelauncher.assistant

import java.io.Closeable
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val ATTACHMENT_PROVIDER_DEADLINE_MS = 30_000L
internal const val ATTACHMENT_PROVIDER_STOP_MS = 1_000L

internal sealed interface ProviderCopyResult {
    data class Copied(val kind: AttachmentKind, val size: Long, val displayName: String? = null) : ProviderCopyResult
    data class Failed(val reason: AttachmentIntakeFailure) : ProviderCopyResult
}

/** copy must only await asynchronous IPC; no provider code may run in the caller process. */
internal interface AttachmentProviderProcess : Closeable {
    val stopped: Deferred<Unit>
    suspend fun copy(uri: String, destination: File): ProviderCopyResult
}

/** One process at a time, including teardown. Never accumulate abandoned Binder threads. */
internal class AttachmentProviderWorker(
    private val launch: () -> AttachmentProviderProcess,
    private val deadlineMillis: Long = ATTACHMENT_PROVIDER_DEADLINE_MS,
    private val stopMillis: Long = ATTACHMENT_PROVIDER_STOP_MS,
) {
    private val mutex = Mutex()
    private var previousDeath: Deferred<Unit>? = null

    fun newCall() = Call()

    inner class Call : Closeable {
        private val cancelled = CompletableDeferred<Unit>()
        override fun close() { cancelled.complete(Unit) }

        suspend fun copy(uri: String, destination: File): ProviderCopyResult = supervisorScope {
            val work = async {
                withTimeoutOrNull(deadlineMillis) {
                    mutex.withLock {
                        // A missing death acknowledgement is not permission to start another worker.
                        previousDeath?.await()
                        val process = launch()
                        previousDeath = process.stopped
                        try {
                            process.copy(uri, destination)
                        } finally {
                            process.close()
                            withContext(NonCancellable) {
                                withTimeoutOrNull(stopMillis) { process.stopped.await() }
                            }
                        }
                    }
                } ?: ProviderCopyResult.Failed(AttachmentIntakeFailure.UNREADABLE)
            }
            try {
                select {
                    cancelled.onAwait { ProviderCopyResult.Failed(AttachmentIntakeFailure.SUPERSEDED) }
                    work.onAwait { it }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ProviderCopyResult.Failed(AttachmentIntakeFailure.UNREADABLE)
            } finally {
                work.cancel()
            }
        }
    }
}
