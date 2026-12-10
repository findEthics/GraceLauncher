package com.galaxyrio.gracelauncher.assistant

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.activity.ComponentActivity
import androidx.core.app.ActivityOptionsCompat
import com.galaxyrio.gracelauncher.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AssistantAttachmentUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun hiddenSendStillExposesPickerAndSelectionNeverSubmitsByItself() {
        val registry = PendingPickerRegistry()
        val registryOwner = TestActivityResultRegistryOwner(registry)
        val chat = AssistantChatState()
        val selectedUri = Uri.parse("content://attachment-test/note.txt")
        var requested: AttachmentPickerRequestId? = null
        var returned: Pair<AttachmentPickerRequestId, Uri?>? = null
        var submits = 0

        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                MaterialTheme {
                    AssistantChatWindow(
                        chat = chat,
                        busy = false,
                        canCancel = true,
                        status = "",
                        showSend = false,
                        onSend = { submits++ },
                        onStop = {},
                        onClose = {},
                        attachmentUiState = AttachmentComposerUiState(),
                        onAttachmentPickerRequested = { requested = it },
                        onAttachmentPickerResult = { id, uri -> returned = id to uri },
                    )
                }
            }
        }

        compose.onNodeWithTag("assistant_attachment")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertContentDescriptionEquals(compose.activity.getString(R.string.assistant_add_attachment))
            .performClick()
        compose.onNodeWithTag("assistant_send").assertDoesNotExist()
        compose.onNodeWithTag("assistant_attachment").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(1, registry.launches)
            assertNotNull(requested)
            assertEquals(attachmentPickerMimeTypes(Build.VERSION.SDK_INT).toList(), registry.mimeTypes)
            assertEquals(0, submits)
            registry.deliver(selectedUri)
        }
        compose.runOnIdle {
            assertEquals(requested to selectedUri, returned)
            assertEquals(0, submits)
        }

        compose.onNodeWithTag("assistant_chat_input").performTextInput("What is in this note?")
        compose.onNodeWithTag("assistant_chat_input").performImeAction()
        compose.runOnIdle { assertEquals(1, submits) }
    }

    @Test fun stagedNameNoticeRemovalAndInclusivePageRangeUseCallbackState() {
        val chat = AssistantChatState()
        val initial = AttachmentComposerUiState(
            staged = AttachmentComposerPreview("report.pdf", AttachmentKind.PDF),
            pdfReadyForSummary = true,
            notice = AttachmentComposerNotice.UNSUPPORTED,
            pageRange = AttachmentPageRangeUiState(totalPages = 12, firstPage = "2", lastPage = "4", maxSelectedPages = 5),
        )
        val rangeChanges = mutableListOf<Pair<String, String>>()
        var removes = 0

        compose.setContent {
            var attachmentState by remember { mutableStateOf(initial) }
            MaterialTheme {
                AssistantChatWindow(
                    chat = chat,
                    busy = false,
                    canCancel = true,
                    status = "",
                    showSend = false,
                    onSend = {},
                    onStop = {},
                    onClose = {},
                    attachmentUiState = attachmentState,
                    onAttachmentRemove = {
                        removes++
                        attachmentState = attachmentState.copy(staged = null)
                    },
                    onAttachmentPageRangeChanged = { first, last ->
                        rangeChanges += first to last
                        attachmentState = attachmentState.copy(
                            pageRange = attachmentState.pageRange!!.copy(firstPage = first, lastPage = last),
                        )
                    },
                )
            }
        }

        compose.onNodeWithTag("assistant_attachment_preview").assertIsDisplayed()
        compose.onNodeWithTag("assistant_attachment_type_pdf").assertIsDisplayed()
        compose.onNodeWithText("report.pdf").assertIsDisplayed()
        compose.onNodeWithTag("assistant_attachment_notice")
            .assertTextEquals(compose.activity.getString(R.string.assistant_attachment_unsupported))
        compose.onNodeWithTag("assistant_attachment_summarize").assertDoesNotExist()
        compose.onNodeWithTag("assistant_attachment_page_range_hint")
            .assertTextEquals(compose.activity.getString(R.string.assistant_attachment_page_range_hint, 12, 5))
        compose.onNodeWithTag("assistant_attachment_page_from").performTextReplacement("3")
        compose.runOnIdle { assertEquals("3" to "4", rangeChanges.last()) }
        compose.onNodeWithTag("assistant_attachment_progress").assertDoesNotExist()
        compose.runOnIdle { removes = 0 }
        compose.onNodeWithTag("assistant_attachment_remove")
            .assertContentDescriptionEquals(compose.activity.getString(R.string.assistant_remove_attachment))
            .performClick()
        compose.runOnIdle { assertEquals(1, removes) }
        compose.onNodeWithTag("assistant_attachment_preview").assertDoesNotExist()
    }

    @Test fun acceptedPdfHidesOnlyRangeControlsAndRecoveryShowsThemAgain() {
        val chat = AssistantChatState().apply {
            stageAttachment(AttachmentAnswerInput("report.pdf", requiresVision = false,
                prepare = { error("The visibility check must not prepare the PDF") }, pdfRange = PdfPageRange(2, 4), isPdf = true))
        }
        var attachmentState by mutableStateOf(AttachmentComposerUiState(
            staged = AttachmentComposerPreview("report.pdf", AttachmentKind.PDF),
            pdfReadyForSummary = true,
            pageRange = AttachmentPageRangeUiState(totalPages = 12, firstPage = "2", lastPage = "4", maxSelectedPages = 5),
            pdfControlsCollapsed = true,
        ))

        compose.setContent {
            MaterialTheme {
                AssistantChatWindow(
                    chat = chat,
                    busy = false,
                    canCancel = true,
                    status = "",
                    showSend = false,
                    onSend = {},
                    onStop = {},
                    onClose = {},
                    attachmentUiState = attachmentState,
                )
            }
        }

        compose.onNodeWithTag("assistant_attachment_preview").assertIsDisplayed()
        compose.onNodeWithTag("assistant_attachment_page_range_hint").assertDoesNotExist()
        compose.onNodeWithTag("assistant_attachment_page_from").assertDoesNotExist()
        compose.runOnIdle { attachmentState = attachmentState.copy(pdfControlsCollapsed = false) }
        compose.waitForIdle()
        compose.onNodeWithTag("assistant_attachment_page_range_hint").assertIsDisplayed()
        compose.onNodeWithTag("assistant_attachment_page_from").assertIsDisplayed()
    }

    @Test fun blankAndWhitespacePdfEnterAndSendUseTheCommonPath() {
        val chat = AssistantChatState().apply {
            stageAttachment(AttachmentAnswerInput("report.pdf", requiresVision = false,
                prepare = { error("Staging must not prepare the PDF") }, pdfRange = PdfPageRange(1, 2), isPdf = true))
        }
        var sends = 0

        compose.setContent {
            MaterialTheme {
                AssistantChatWindow(
                    chat = chat,
                    busy = false,
                    canCancel = true,
                    status = "",
                    onSend = { sends++ },
                    onStop = {},
                    onClose = {},
                    attachmentUiState = AttachmentComposerUiState(
                        staged = AttachmentComposerPreview("report.pdf", AttachmentKind.PDF),
                        pdfReadyForSummary = true,
                        pageRange = AttachmentPageRangeUiState(totalPages = 2, firstPage = "1", lastPage = "2", maxSelectedPages = 2),
                    ),
                )
            }
        }

        compose.onNodeWithTag("assistant_attachment_summarize").assertDoesNotExist()
        compose.onNodeWithTag("assistant_send")
            .assertIsEnabled()
            .assertContentDescriptionEquals(compose.activity.getString(R.string.assistant_send))
            .performClick()
        compose.runOnIdle {
            assertEquals(1, sends)
            chat.draft = " \t "
        }
        compose.onNodeWithTag("assistant_chat_input").performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag("assistant_chat_input").performImeAction()
        compose.runOnIdle {
            assertEquals(3, sends)
            assertTrue(chat.turns.isEmpty())
        }
    }

    @Test fun pendingPdfRangeBlocksBlankSend() {
        val chat = AssistantChatState().apply {
            stageAttachment(AttachmentAnswerInput("report.pdf", requiresVision = false,
                prepare = { error("An incomplete range must not prepare the PDF") }, isPdf = true))
            setAttachmentSubmissionBlocked(true)
        }
        var sends = 0

        compose.setContent {
            MaterialTheme {
                AssistantChatWindow(
                    chat = chat,
                    busy = false,
                    canCancel = true,
                    status = "",
                    onSend = { sends++ },
                    onStop = {},
                    onClose = {},
                    attachmentUiState = AttachmentComposerUiState(
                        staged = AttachmentComposerPreview("report.pdf", AttachmentKind.PDF),
                        pdfReadyForSummary = true,
                        pageRange = AttachmentPageRangeUiState(totalPages = 8, maxSelectedPages = 5),
                    ),
                )
            }
        }

        compose.onNodeWithTag("assistant_send").assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(0, sends) }
    }

    @Test fun blankSendRemainsInertForOtherAttachments() {
        val chat = AssistantChatState().apply {
            stageAttachment(AttachmentAnswerInput("note.txt", requiresVision = false, prepare = { error("Not submitted") }))
        }
        var sends = 0

        compose.setContent {
            MaterialTheme {
                AssistantChatWindow(
                    chat = chat,
                    busy = false,
                    canCancel = true,
                    status = "",
                    onSend = { sends++ },
                    onStop = {},
                    onClose = {},
                    attachmentUiState = AttachmentComposerUiState(
                        staged = AttachmentComposerPreview("note.txt", AttachmentKind.TXT),
                    ),
                )
            }
        }

        compose.onNodeWithTag("assistant_send").assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(0, sends) }
    }

    @Test fun pickerCancellationReturnsTheRequestIdAndKeepsTheCurrentPreview() {
        val registry = PendingPickerRegistry()
        val registryOwner = TestActivityResultRegistryOwner(registry)
        val chat = AssistantChatState()
        val existing = AttachmentComposerPreview("keep.txt", AttachmentKind.TXT)
        var requested: AttachmentPickerRequestId? = null
        var returned: Pair<AttachmentPickerRequestId, Uri?>? = null

        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                MaterialTheme {
                    AssistantChatWindow(
                        chat = chat,
                        busy = false,
                        canCancel = true,
                        status = "",
                        showSend = false,
                        onSend = {},
                        onStop = {},
                        onClose = {},
                        attachmentUiState = AttachmentComposerUiState(staged = existing),
                        onAttachmentPickerRequested = { requested = it },
                        onAttachmentPickerResult = { id, uri -> returned = id to uri },
                    )
                }
            }
        }

        compose.onNodeWithTag("assistant_attachment").performClick()
        compose.runOnIdle {
            val id = checkNotNull(requested)
            registry.cancel()
            assertEquals(id to null, returned)
        }
        compose.onNodeWithText("keep.txt").assertIsDisplayed()
    }

    @Test fun processingShowsProgressAndBlocksAnotherPickerRequest() {
        val chat = AssistantChatState()
        compose.setContent {
            MaterialTheme {
                AssistantChatWindow(
                    chat = chat,
                    busy = false,
                    canCancel = true,
                    status = "",
                    showSend = false,
                    onSend = {},
                    onStop = {},
                    onClose = {},
                    attachmentUiState = AttachmentComposerUiState(isProcessing = true),
                    onAttachmentPickerRequested = {},
                    onAttachmentPickerResult = { _, _ -> },
                )
            }
        }
        compose.onNodeWithTag("assistant_attachment_progress").assertIsDisplayed()
        compose.onNodeWithTag("assistant_attachment").assertIsNotEnabled()
    }

    @Test fun pendingAttachmentBlocksVisibleImeHardwareAndSharedQuickSubmitsButKeepsTypingAndClear() {
        val chat = AssistantChatState().apply {
            draft = "question"
            show(SharedBlock("shared text", linkOnly = false))
            setAttachmentSubmissionBlocked(true)
        }
        var submissions = 0
        var sharedActions = 0

        compose.setContent {
            MaterialTheme {
                AssistantChatWindow(
                    chat = chat,
                    busy = false,
                    canCancel = true,
                    status = "",
                    showSend = true,
                    onSend = {
                        handleAttachmentSubmit(chat, false, chat::clearAndOpen) { submissions++ }
                    },
                    onStop = {},
                    onClose = {},
                    attachmentUiState = AttachmentComposerUiState(isProcessing = true),
                    onShared = { sharedActions++ },
                )
            }
        }

        compose.onNodeWithTag("assistant_chat_input").performTextInput(" typed")
        compose.onNodeWithTag("assistant_chat_input").assertTextContains("question typed")
        compose.onNodeWithTag("assistant_send").assertIsNotEnabled()
        compose.onNodeWithTag("assistant_chat_input").performImeAction()
        compose.onNodeWithTag("assistant_chat_input").performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag("assistant_shared_summarize").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(0, submissions)
            assertEquals(0, sharedActions)
        }

        compose.onNodeWithTag("assistant_chat_input").performTextReplacement("/clear")
        compose.runOnIdle {
            assertEquals(0, submissions)
            assertTrue(chat.attachmentSubmissionBlocked)
            assertEquals("/clear", chat.draft)
        }
        compose.onNodeWithTag("assistant_send").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(0, submissions)
            assertFalse(chat.attachmentSubmissionBlocked)
            assertEquals("", chat.draft)
        }
    }

    @Test fun localAttachmentEnterKeepsSourceAndMemorySlashTextAsTheQuestion() {
        var released = false
        val chat = AssistantChatState().apply {
            stageAttachment(AttachmentAnswerInput("private.txt", false, { PreparedAttachmentAnswer("private evidence") }, { released = true }))
            draft = "/web"
        }
        var localAnswers = 0
        var clears = 0
        compose.setContent {
            MaterialTheme {
                AssistantChatWindow(
                    chat = chat,
                    busy = false,
                    canCancel = true,
                    status = "",
                    showSend = true,
                    onSend = { handleAttachmentSubmit(chat, false, { clears++; chat.clearAndOpen() }, { localAnswers++ }) },
                    onStop = {},
                    onClose = {},
                    attachmentUiState = AttachmentComposerUiState(),
                )
            }
        }

        compose.onNodeWithTag("assistant_slash_row_web").assertDoesNotExist()
        compose.onNodeWithTag("assistant_chat_input").performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            assertEquals(1, localAnswers)
            assertEquals("/web", chat.draft)
        }

        compose.runOnIdle { chat.draft = "/remember" }
        compose.onNodeWithTag("assistant_slash_row_remember").assertDoesNotExist()
        compose.onNodeWithTag("assistant_chat_input").performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            assertEquals(2, localAnswers)
            assertEquals("/remember", chat.draft)
        }

        compose.onNodeWithTag("assistant_chat_input").performTextReplacement("/cl")
        compose.onNodeWithTag("assistant_slash_row_clear").assertIsDisplayed()
        compose.onNodeWithTag("assistant_chat_input").performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            assertEquals(0, clears)
            assertEquals("/clear ", chat.draft)
            assertTrue(chat.attachmentLocalOnly)
        }
        compose.onNodeWithTag("assistant_chat_input").performTextReplacement("/clear")
        compose.runOnIdle { assertEquals(0, clears) }
        compose.onNodeWithTag("assistant_send").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, clears)
            assertEquals("", chat.draft)
            assertFalse(chat.attachmentLocalOnly)
            assertTrue(released)
        }
    }

    @Test fun busyKeepsStopAndPaperclipVisibleWithoutChangingComposerInput() {
        val chat = AssistantChatState().apply { draft = "keep typing" }
        compose.setContent {
            MaterialTheme {
                AssistantChatWindow(
                    chat = chat,
                    busy = true,
                    canCancel = true,
                    status = "",
                    showSend = true,
                    onSend = {},
                    onStop = {},
                    onClose = {},
                    attachmentUiState = AttachmentComposerUiState(),
                    onAttachmentPickerRequested = {},
                    onAttachmentPickerResult = { _, _ -> },
                )
            }
        }
        compose.onNodeWithTag("assistant_attachment").assertIsDisplayed()
        compose.onNodeWithTag("assistant_stop").assertIsDisplayed()
        val paperclip = compose.onNodeWithTag("assistant_attachment").fetchSemanticsNode().boundsInRoot
        val stop = compose.onNodeWithTag("assistant_stop").fetchSemanticsNode().boundsInRoot
        assertTrue(paperclip.right <= stop.left)
        compose.onNodeWithTag("assistant_chat_input").assertTextContains("keep typing")
    }

    @Test fun paperclipSitsInsideComposerImmediatelyLeftOfSend() {
        val chat = AssistantChatState()
        compose.setContent {
            MaterialTheme {
                AssistantChatWindow(
                    chat = chat,
                    busy = false,
                    canCancel = true,
                    status = "",
                    showSend = true,
                    onSend = {},
                    onStop = {},
                    onClose = {},
                    attachmentUiState = AttachmentComposerUiState(),
                    onAttachmentPickerRequested = {},
                    onAttachmentPickerResult = { _, _ -> },
                )
            }
        }
        val paperclip = compose.onNodeWithTag("assistant_attachment").fetchSemanticsNode().boundsInRoot
        val send = compose.onNodeWithTag("assistant_send").fetchSemanticsNode().boundsInRoot
        assertTrue(paperclip.right <= send.left)
    }
}

private class TestActivityResultRegistryOwner(
    override val activityResultRegistry: ActivityResultRegistry,
) : ActivityResultRegistryOwner

private class PendingPickerRegistry : ActivityResultRegistry() {
    var launches = 0
        private set
    var mimeTypes: List<String>? = null
        private set
    private var requestCode: Int? = null

    override fun <I, O> onLaunch(
        requestCode: Int,
        contract: ActivityResultContract<I, O>,
        input: I,
        options: ActivityOptionsCompat?,
    ) {
        launches++
        this.requestCode = requestCode
        mimeTypes = (input as? Array<*>)?.filterIsInstance<String>()
    }

    fun deliver(uri: Uri) {
        dispatchResult(checkNotNull(requestCode), Activity.RESULT_OK, Intent().setData(uri))
    }

    fun cancel() {
        dispatchResult(checkNotNull(requestCode), Activity.RESULT_CANCELED, null)
    }
}
