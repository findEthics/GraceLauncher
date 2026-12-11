package com.galaxyrio.gracelauncher.assistant

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CompletableFuture

/** Real composer/Enter/chip; synthetic blocked provider completion, no gallery, model or settings access. */
class PhotosCancellationUiTest {
    @get:Rule val compose = createComposeRule()
    private val chat = AssistantChatState()
    private val blocked = CompletableFuture<PhotoReply>()
    private var request = 0L
    private var cancelled: Long? = null
    private var accepted: Boolean? = null
    private var submits = 0

    private fun mountAndStartBlockedSearch() {
        chat.open()
        chat.photos.onInvalidate = { cancelled = it }
        compose.setContent {
            MaterialTheme {
                AssistantChatWindow(chat, busy = false, canCancel = false, status = "", onSend = {
                    submits++
                    if (!handleAttachmentSubmit(chat, false, { chat.clearAndOpen() }, { error("unexpected attachment") })) {
                        check(handlePhotoSubmit(chat, false) {
                            request = chat.photos.begin()
                            blocked.thenAccept { reply -> accepted = chat.photos.complete(request, reply) }
                        })
                    }
                }, onStop = { chat.photos.invalidate() }, onClose = { chat.clear() })
            }
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("/photos synthetic fixture")
        compose.runOnIdle { requireNotNull(chat.onEnter).invoke() }
        compose.runOnIdle {
            assertTrue(chat.photos.busy)
            assertEquals(ChatSource.PHOTOS, chat.source)
            assertEquals(1, submits)
        }
    }

    private fun releaseAndAssertInvalidated() {
        compose.runOnIdle {
            assertEquals(request, cancelled)
            assertEquals(ChatSource.NONE, chat.source)
            assertFalse(chat.photos.busy)
            blocked.complete(PhotoReply("ok", listOf(PhotoRow("a".repeat(32), byteArrayOf(1)))))
            assertEquals(false, accepted)
            assertTrue(chat.photos.rows.isEmpty())
            assertTrue(chat.turns.isEmpty())
            assertTrue(chat.context(900).isEmpty())
        }
        compose.onNodeWithTag("assistant_photos_chip").assertDoesNotExist()
        compose.onNodeWithTag("assistant_photo_results").assertDoesNotExist()
    }

    @Test fun clearFirstCompletesSlashThenSubmitsWhilePhotoRequestIsBlocked() {
        mountAndStartBlockedSearch()
        compose.onNode(hasSetTextAction()).performTextReplacement("/clear")
        compose.runOnIdle { requireNotNull(chat.onEnter).invoke() }
        compose.runOnIdle {
            assertEquals("/clear ", chat.draft)
            assertEquals(1, submits)
            assertTrue(chat.photos.busy)
        }
        compose.runOnIdle { requireNotNull(chat.onEnter).invoke() }
        compose.runOnIdle { assertEquals(2, submits); assertTrue(chat.visible) }
        releaseAndAssertInvalidated()
    }

    @Test fun removingPhotoChipCancelsBlockedRequestAndRejectsLateResult() {
        mountAndStartBlockedSearch()
        compose.onNodeWithTag("assistant_photos_chip").performClick()
        releaseAndAssertInvalidated()
    }
}
