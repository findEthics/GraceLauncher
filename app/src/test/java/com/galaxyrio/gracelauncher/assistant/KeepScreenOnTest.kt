package com.galaxyrio.gracelauncher.assistant

import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import org.junit.Assert.*
import org.junit.Test

class KeepScreenOnTest {
    private fun Modifier.screenOn(active: Boolean, state: Lifecycle.State = Lifecycle.State.RESUMED) =
        keepScreenOnWhen(active, state)

    @Test fun idleAssistantIsAwakeUntilMinimizedOrClosed() {
        val chat = AssistantChatState()
        assertSame(Modifier, Modifier.screenOn(chat.visible))
        chat.open()
        assertNotSame(Modifier, Modifier.screenOn(chat.visible))
        chat.minimize() // HOME; an in-flight reply may continue independently.
        assertSame(Modifier, Modifier.screenOn(chat.visible))
        chat.open()
        assertNotSame(Modifier, Modifier.screenOn(chat.visible))
        chat.clear() // Back/disable/dispose.
        assertSame(Modifier, Modifier.screenOn(chat.visible))
    }

    @Test fun backgroundAndPauseReleaseBothScreensUntilResumed() {
        for (state in Lifecycle.State.entries) {
            if (state == Lifecycle.State.RESUMED) assertNotSame(Modifier, Modifier.screenOn(true, state))
            else assertSame(state.name, Modifier, Modifier.screenOn(true, state))
            assertSame(state.name, Modifier, Modifier.screenOn(false, state))
        }
        assertNotSame(Modifier, Modifier.screenOn(true))
        assertSame(Modifier, Modifier.screenOn(true, Lifecycle.State.STARTED))
        assertNotSame(Modifier, Modifier.screenOn(true))
    }

    @Test fun downloadNeedsBothVisibleUiAndAnActiveDownload() {
        for (visible in listOf(false, true)) for (downloading in listOf(false, true)) {
            val modifier = Modifier.screenOn(visible && downloading)
            if (visible && downloading) assertNotSame(Modifier, modifier)
            else assertSame(Modifier, modifier)
        }
    }

    @Test fun leavingADownloadScreenReleasesAndReturningReacquires() {
        assertNotSame(Modifier, Modifier.screenOn(true))
        assertSame(Modifier, Modifier.screenOn(false)) // Navigate away while the transfer continues.
        assertNotSame(Modifier, Modifier.screenOn(true)) // Return while still downloading.
        assertSame(Modifier, Modifier.screenOn(false)) // No active transfer after completion/cancel/failure.
    }

    @Test fun removingOneRequestDoesNotRemoveAnotherOwnersModifier() {
        val assistant = Modifier.screenOn(true)
        val download = Modifier.screenOn(true)
        assertEquals(2, assistant.then(download).foldIn(0) { count, _ -> count + 1 })
        assertEquals(1, assistant.then(Modifier.screenOn(false)).foldIn(0) { count, _ -> count + 1 })
        assertEquals(1, Modifier.screenOn(false).then(download).foldIn(0) { count, _ -> count + 1 })
        assertSame(Modifier, Modifier.screenOn(false).then(Modifier.screenOn(false)))
    }

    @Test fun inactiveRequestsPreserveUnrelatedModifiers() {
        val unrelated = object : Modifier.Element {}
        assertSame(unrelated, unrelated.keepScreenOnWhen(false, Lifecycle.State.RESUMED))
        assertSame(unrelated, unrelated.keepScreenOnWhen(true, Lifecycle.State.STARTED))
    }
}
