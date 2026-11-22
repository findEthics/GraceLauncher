package com.galaxyrio.gracelauncher.assistant

import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.galaxyrio.gracelauncher.platform.NotesCaptureContract
import com.galaxyrio.gracelauncher.platform.NotesStatus
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Read-only, opt-in, one iteration per process so a native crash cannot skip the rest of an arm. */
class NativeCrashDiagnosisTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var assistant: AssistantController

    @Test fun backCloseThenImmediateReply() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("crashDiagnosis") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences("offline_assistant", 0)
        val original = prefs.getBoolean("suggest_on_close", false)
        val enabled = requireNotNull(args.getString("suggestions")).toBooleanStrict()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        fun event(name: String) = Log.d("GraceDiag", "$name t=${SystemClock.elapsedRealtimeNanos()} thread=${Thread.currentThread().id}")
        try {
            assertTrue(prefs.edit().putBoolean("suggest_on_close", enabled).commit())
            compose.runOnIdle {
                assistant = AssistantController(context, scope)
                assertEquals(AssistantModel.Gemma4E4B, assistant.selected)
                assertTrue(assistant.ready())
                assertTrue(assistant.enabled)
                assertEquals(enabled, assistant.suggestOnClose)
                assertEquals(NotesStatus.OK, NotesCaptureContract.verify(context))
                assistant.openChat()
                assertEquals(ChatSource.NONE, assistant.chat.source)
            }
            compose.setContent { MaterialTheme { AssistantChat(assistant) } }
            fun send(text: String) {
                compose.onNodeWithTag("assistant_chat_input").performTextReplacement(text)
                compose.onNodeWithTag("assistant_chat_input").performImeAction()
                compose.waitUntil(360_000) { !assistant.busy }
                compose.runOnIdle { assertTrue(assistant.chat.turns.last().complete) }
            }
            event("iteration.start")
            send("what is on my to do list?")
            compose.runOnIdle {
                assertEquals(ChatSource.NOTES, assistant.chat.turns.last().source)
                assertTrue(assistant.chat.turns.last().notesData?.successful == true)
            }
            event("back.key")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitUntil(5_000) { !assistant.chat.visible }
            compose.runOnIdle {
                assertTrue(assistant.chat.turns.isEmpty())
                assistant.openChat()
                assertEquals(ChatSource.NONE, assistant.chat.source)
            }
            event("reopen.done")
            send("tell me a joke")
            compose.runOnIdle {
                assertEquals(ChatSource.NONE, assistant.chat.turns.last().source)
                assertTrue(assistant.chat.turns.last().response.isNotBlank())
            }
            event("iteration.complete")
        } finally {
            assertTrue(prefs.edit().putBoolean("suggest_on_close", original).commit())
            compose.runOnIdle { if (::assistant.isInitialized) assistant.close() }
            scope.cancel()
        }
    }

    /** Stop-button path (`onStop = assistant::cancel`): stop a streaming reply, then the next message must complete. */
    @Test fun stopThenNextReply() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("stopRegression") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("offline_assistant", 0)
        val original = prefs.getBoolean("suggest_on_close", false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            assertTrue(prefs.edit().putBoolean("suggest_on_close", false).commit())
            compose.runOnIdle {
                assistant = AssistantController(context, scope)
                assertEquals(AssistantModel.Gemma4E4B, assistant.selected)
                assertTrue(assistant.ready())
                assistant.openChat()
            }
            compose.setContent { MaterialTheme { AssistantChat(assistant) } }
            compose.onNodeWithTag("assistant_chat_input").performTextReplacement("write a very long story about a dragon")
            compose.onNodeWithTag("assistant_chat_input").performImeAction()
            compose.waitUntil(120_000) { assistant.chat.turns.lastOrNull()?.response?.isNotBlank() == true }
            val start = SystemClock.elapsedRealtime()
            compose.runOnIdle { assistant.cancel() }
            compose.waitUntil(10_000) { !assistant.busy }
            compose.onNodeWithTag("assistant_chat_input").performTextReplacement("say hello")
            compose.onNodeWithTag("assistant_chat_input").performImeAction()
            compose.waitUntil(360_000) { !assistant.busy && assistant.chat.turns.last().complete }
            Log.d("GraceDiag", "stop.next.complete ms=${SystemClock.elapsedRealtime() - start}")
            compose.runOnIdle {
                assertEquals(2, assistant.chat.turns.size)
                assertTrue(assistant.chat.turns.last().response.isNotBlank())
                assertFalse(assistant.chat.turns.last().response.startsWith("Cancelled"))
            }
        } finally {
            assertTrue(prefs.edit().putBoolean("suggest_on_close", original).commit())
            compose.runOnIdle { if (::assistant.isInitialized) assistant.close() }
            scope.cancel()
        }
    }

    @Test fun restoreOriginalPreference() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("crashDiagnosisRestore") == "true")
        val original = requireNotNull(args.getString("originalSuggestions")).toBooleanStrict()
        assertTrue(InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("offline_assistant", 0).edit().putBoolean("suggest_on_close", original).commit())
    }
}
