package com.galaxyrio.gracelauncher.assistant

import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * LiteRT's own `sendMessageAsync` Flow hides native completion once its collector is cancelled, and deleting a conversation
 * while the native worker still generates is a SIGSEGV. [stream] is the same callbackFlow but records the native
 * `onDone`/`onError` (cancelProcess reports a CancellationException) in [done].
 */
internal class Generation {
    val done = CompletableDeferred<Unit>()
    @Volatile var started = false
    val inFlight get() = started && !done.isCompleted
}

internal fun Conversation.stream(message: Message, gen: Generation): Flow<Message> = callbackFlow {
    gen.started = true
    try {
        sendMessageAsync(message, object : MessageCallback {
            override fun onMessage(message: Message) { trySend(message) }
            override fun onDone() { gen.done.complete(Unit); close() }
            override fun onError(throwable: Throwable) { gen.done.complete(Unit); close(throwable) }
        })
    } catch (t: Throwable) { gen.started = false; throw t }
    awaitClose { }
}

/**
 * Closes a conversation safely. When native generation may still run, signal stop first, wait up to [timeoutMs] for the
 * native-done signal, and close only if it arrived. Returns false when the conversation was abandoned.
 * shortcut: an abandoned conversation leaks until engine unload; upgrade if LiteRT adds a safe force-close.
 */
internal suspend fun releaseConversation(
    inFlight: Boolean, cancel: () -> Unit, awaitDone: suspend () -> Unit, close: () -> Unit, timeoutMs: Long = 3_000,
): Boolean = withContext(NonCancellable) {
    if (inFlight) {
        runCatching(cancel)
        if (withTimeoutOrNull(timeoutMs) { awaitDone(); true } != true) return@withContext false
    }
    runCatching(close)
    true
}
