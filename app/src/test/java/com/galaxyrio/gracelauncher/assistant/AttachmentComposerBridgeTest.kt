package com.galaxyrio.gracelauncher.assistant

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentComposerBridgeTest {
    @Test fun stalePickerResultDoesNotReadOrAttachAUri() {
        val directory = Files.createTempDirectory("attachment-bridge-stale").toFile()
        val source = Source()
        val intake = AttachmentIntake(source, directory, "com.galaxyrio.gracelauncher")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var attached: AttachmentAnswerInput? = null
        val bridge = bridge(intake, scope, attach = { attached = it; true }, remove = { attached?.release?.invoke(); attached = null })
        try {
            val oldRequest = AttachmentPickerRequestId("old")
            bridge.onPickerRequested(oldRequest)
            bridge.onPickerRequested(AttachmentPickerRequestId("current"))
            bridge.onPickerResult(oldRequest, "content://provider/note")

            assertEquals(0, source.openCalls.get())
            assertNull(attached)
        } finally {
            bridge.close()
            scope.cancel()
            directory.deleteRecursively()
        }
    }

    @Test fun closingBridgeReleasesStagedFileAndMakesLatePickerResultNoOp() = runBlocking {
        val directory = Files.createTempDirectory("attachment-bridge-close").toFile()
        val source = Source()
        val intake = AttachmentIntake(source, directory, "com.galaxyrio.gracelauncher")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val attached = CompletableDeferred<AttachmentAnswerInput>()
        val stagedFile = CompletableDeferred<File>()
        var current: AttachmentAnswerInput? = null
        val bridge = AttachmentComposerBridge(
            intake = intake,
            scope = scope,
            fallbackDisplayName = "Attachment",
            makeInput = { staged, name, _, release ->
                stagedFile.complete(staged.file)
                AttachmentAnswerInput(name, requiresVision = false,
                    prepare = { PreparedAttachmentAnswer(text = "ready") }, release = release)
            },
            attach = { current?.release?.invoke(); current = it; attached.complete(it); true },
            removeAttached = { current?.release?.invoke(); current = null },
            inspectPdfPageCount = { null },
        )
        try {
            val request = AttachmentPickerRequestId("selected")
            bridge.onPickerRequested(request)
            bridge.onPickerResult(request, "content://provider/note")
            attached.await()
            val file = stagedFile.await()
            assertTrue(file.exists())

            bridge.close()
            bridge.onPickerResult(request, "content://provider/note")

            assertFalse(file.exists())
            assertNull(current)
            assertEquals(1, source.openCalls.get())
        } finally {
            bridge.close()
            scope.cancel()
            directory.deleteRecursively()
        }
    }

    @Test fun longPdfUsesInclusiveRangeAndRejectsMoreThanFivePages() = runBlocking {
        val directory = Files.createTempDirectory("attachment-bridge-pdf").toFile()
        val source = Source("application/pdf", "%PDF-1.7\nbody".toByteArray(), "../../private/report.pdf")
        val intake = AttachmentIntake(source, directory, "com.galaxyrio.gracelauncher")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val attached = CompletableDeferred<Unit>()
        var current: AttachmentAnswerInput? = null
        var attachedName: String? = null
        val selections = mutableListOf<PdfPageRange?>()
        val submissionBlocks = mutableListOf<Boolean>()
        val bridge = AttachmentComposerBridge(
            intake = intake,
            scope = scope,
            fallbackDisplayName = "Attachment",
            makeInput = { _, name, selected, release ->
                attachedName = name
                selections += selected
                AttachmentAnswerInput(name, requiresVision = false,
                    prepare = { PreparedAttachmentAnswer(text = "ready") }, release = release)
            },
            attach = { current?.release?.invoke(); current = it; attached.complete(Unit); true },
            removeAttached = { current?.release?.invoke(); current = null },
            inspectPdfPageCount = { 10 },
            onSubmissionBlockedChanged = { submissionBlocks += it },
        )
        try {
            val request = AttachmentPickerRequestId("pdf")
            bridge.onPickerRequested(request)
            bridge.onPickerResult(request, "content://provider/report")
            withTimeout(5_000) { attached.await() }
            withTimeout(5_000) { while (bridge.uiState.pageRange?.totalPages != 10) yield() }

            assertEquals("report.pdf", attachedName)
            assertEquals("report.pdf", bridge.uiState.staged?.displayName)
            assertEquals(10, bridge.uiState.pageRange?.totalPages)
            assertEquals(listOf(true), submissionBlocks)
            bridge.onPageRangeChanged("3", "7")
            assertEquals(PdfPageRange(3, 7), selections.last())
            assertFalse(submissionBlocks.last())
            bridge.onPageRangeChanged("3", "8")
            assertEquals(PdfPageRange(3, 7), selections.last())
            assertTrue(submissionBlocks.last())
            bridge.removeAttachment()
            assertFalse(submissionBlocks.last())
            assertEquals(listOf(true, false, true, false), submissionBlocks)
        } finally {
            bridge.close()
            scope.cancel()
            directory.deleteRecursively()
        }
    }

    @Test fun shortPdfDefaultsToWholeDocumentAndOffersOptionalNarrowing() = runBlocking {
        val directory = Files.createTempDirectory("attachment-bridge-short-pdf").toFile()
        val source = Source("application/pdf", "%PDF-1.7\nbody".toByteArray(), "short.pdf")
        val intake = AttachmentIntake(source, directory, "com.galaxyrio.gracelauncher")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val selectedRanges = java.util.concurrent.CopyOnWriteArrayList<PdfPageRange?>()
        val blocked = java.util.concurrent.atomic.AtomicBoolean(false)
        var current: AttachmentAnswerInput? = null
        val bridge = AttachmentComposerBridge(
            intake = intake,
            scope = scope,
            fallbackDisplayName = "Attachment",
            makeInput = { _, name, selected, release ->
                selectedRanges += selected
                AttachmentAnswerInput(name, false, { PreparedAttachmentAnswer(text = "ready") }, release)
            },
            attach = { current?.release?.invoke(); current = it; true },
            removeAttached = { current?.release?.invoke(); current = null },
            inspectPdfPageCount = { 3 },
            onSubmissionBlockedChanged = blocked::set,
        )
        try {
            val request = AttachmentPickerRequestId("short-pdf")
            bridge.onPickerRequested(request)
            bridge.onPickerResult(request, "content://provider/short")
            withTimeout(5_000) { while (bridge.uiState.pageRange?.totalPages != 3) yield() }

            assertEquals("1", bridge.uiState.pageRange?.firstPage)
            assertEquals("3", bridge.uiState.pageRange?.lastPage)
            assertEquals(3, bridge.uiState.pageRange?.maxSelectedPages)
            assertNull(selectedRanges.last())
            assertFalse(blocked.get()) // the whole short document is selected without typing a range

            bridge.onPageRangeChanged("2", "2")
            assertEquals(PdfPageRange(2, 2), selectedRanges.last())
            assertFalse(blocked.get())
        } finally {
            bridge.close()
            scope.cancel()
            directory.deleteRecursively()
        }
    }

    @Test fun acceptedPdfQuestionCollapsesControlsButFollowUpsKeepTheSameRangeBinding() = runBlocking {
        val directory = Files.createTempDirectory("attachment-bridge-collapse").toFile()
        val source = Source("application/pdf", "%PDF-1.7\nbody".toByteArray(), "report.pdf")
        val intake = AttachmentIntake(source, directory, "com.galaxyrio.gracelauncher")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val attached = CompletableDeferred<Unit>()
        var current: AttachmentAnswerInput? = null
        val bridge = AttachmentComposerBridge(
            intake = intake,
            scope = scope,
            fallbackDisplayName = "Attachment",
            makeInput = { _, name, selected, release ->
                AttachmentAnswerInput(name, requiresVision = false,
                    prepare = { PreparedAttachmentAnswer(text = "ready") }, release = release,
                    pdfRange = selected, isPdf = true)
            },
            attach = { current?.release?.invoke(); current = it; attached.complete(Unit); true },
            removeAttached = { current?.release?.invoke(); current = null },
            inspectPdfPageCount = { 10 },
        )
        try {
            bridge.onPickerRequested(AttachmentPickerRequestId("pdf"))
            bridge.onPickerResult(AttachmentPickerRequestId("pdf"), "content://provider/report")
            withTimeout(5_000) { attached.await() }
            withTimeout(5_000) { while (bridge.uiState.pageRange?.totalPages != 10) yield() }

            assertFalse(bridge.uiState.pdfControlsCollapsed) // a rejected/unaccepted first request leaves the controls available
            bridge.onPageRangeChanged("3", "7")
            val selectedInput = requireNotNull(current)
            assertEquals(PdfPageRange(3, 7), selectedInput.pdfRange)

            selectedInput.onRequestAccepted()
            assertTrue(bridge.uiState.pdfControlsCollapsed)
            assertEquals("3", bridge.uiState.pageRange?.firstPage)
            assertEquals("7", bridge.uiState.pageRange?.lastPage)

            selectedInput.onRequestAccepted() // follow-up uses the same staged input and selected range
            assertSame(selectedInput, current)
            assertEquals(PdfPageRange(3, 7), current?.pdfRange)
            assertTrue(bridge.uiState.pdfControlsCollapsed)

            selectedInput.onPageRangeRequired()
            assertFalse(bridge.uiState.pdfControlsCollapsed)
            selectedInput.onRequestAccepted()
            bridge.removeAttachment()
            assertFalse(bridge.uiState.pdfControlsCollapsed)
            selectedInput.onRequestAccepted() // completion from a removed PDF is stale
            assertFalse(bridge.uiState.pdfControlsCollapsed)
        } finally {
            bridge.close()
            scope.cancel()
            directory.deleteRecursively()
        }
    }

    @Test fun opaqueProviderNameUsesNeutralFallback() = runBlocking {
        val directory = Files.createTempDirectory("attachment-bridge-name").toFile()
        val source = Source(displayName = "content://provider/cache/1234567890123456")
        val intake = AttachmentIntake(source, directory, "com.galaxyrio.gracelauncher")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var attachedName: String? = null
        val bridge = bridge(intake, scope, attach = { attachedName = it.displayName; true }, remove = {})
        try {
            bridge.onPickerRequested(AttachmentPickerRequestId("opaque-name"))
            bridge.onPickerResult(AttachmentPickerRequestId("opaque-name"), "content://provider/note")
            withTimeout(5_000) { while (attachedName == null) yield() }
            withTimeout(5_000) { while (bridge.uiState.staged == null) yield() }

            assertEquals("Attachment", attachedName)
            assertEquals("Attachment", bridge.uiState.staged?.displayName)
        } finally {
            bridge.close()
            scope.cancel()
            directory.deleteRecursively()
        }
    }

    @Test fun stagingThatFinishesAfterChatClearDoesNotAttach() = runBlocking {
        val directory = Files.createTempDirectory("attachment-bridge-clear").toFile()
        val enteredProvider = CountDownLatch(1)
        val finishProvider = CountDownLatch(1)
        val source = object : AttachmentContentSource {
            override fun getType(uri: String) = "text/plain"
            override fun getDisplayName(uri: String) = "note.txt"
            override fun open(uri: String) = ByteArrayInputStream("note".toByteArray()).also {
                enteredProvider.countDown()
                check(finishProvider.await(5, TimeUnit.SECONDS))
            }
        }
        val intake = AttachmentIntake(source, directory, "com.galaxyrio.gracelauncher")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var revision = 1L
        var attached: AttachmentAnswerInput? = null
        val submissionBlocks = mutableListOf<Boolean>()
        val bridge = AttachmentComposerBridge(
            intake = intake,
            scope = scope,
            fallbackDisplayName = "Attachment",
            makeInput = { _, name, _, release -> AttachmentAnswerInput(name, false, { PreparedAttachmentAnswer("ready") }, release) },
            attach = { attached = it; true },
            removeAttached = { attached?.release?.invoke(); attached = null },
            inspectPdfPageCount = { null },
            currentChatRevision = { revision },
            onSubmissionBlockedChanged = { submissionBlocks += it },
        )
        try {
            bridge.onChatStateChanged(false, revision)
            bridge.onPickerRequested(AttachmentPickerRequestId("clear-during-stage"))
            bridge.onPickerResult(AttachmentPickerRequestId("clear-during-stage"), "content://provider/note")
            assertTrue(enteredProvider.await(5, TimeUnit.SECONDS))
            assertEquals(listOf(true), submissionBlocks)
            revision++ // the chat was cleared while the provider copy was still in flight
            finishProvider.countDown()
            withTimeout(5_000) { while (bridge.uiState.isProcessing) yield() }

            assertNull(attached)
            assertEquals(listOf(true, false), submissionBlocks)
            assertNull(intake.active)
            assertEquals(0, directory.resolve("ask-grace-attachments").walkTopDown()
                .count { it.isFile && it.name.startsWith("stage-") })
        } finally {
            finishProvider.countDown()
            bridge.close()
            scope.cancel()
            directory.deleteRecursively()
        }
    }

    @Test fun rejectedReplacementKeepsPreviouslyAttachedPdfReadyForBlankSend() = runBlocking {
        val directory = Files.createTempDirectory("attachment-bridge-reject").toFile()
        val source = Source("application/pdf", "%PDF-1.7\nbody".toByteArray(), "report.pdf")
        val intake = AttachmentIntake(source, directory, "com.galaxyrio.gracelauncher")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val attached = CompletableDeferred<Unit>()
        val previousFile = CompletableDeferred<File>()
        val submissionBlocked = AtomicBoolean(false)
        var current: AttachmentAnswerInput? = null
        val bridge = AttachmentComposerBridge(
            intake = intake,
            scope = scope,
            fallbackDisplayName = "Attachment",
            makeInput = { staged, name, _, release ->
                previousFile.complete(staged.file)
                AttachmentAnswerInput(name, requiresVision = false,
                    prepare = { PreparedAttachmentAnswer(text = "ready") }, release = release, isPdf = true)
            },
            attach = { current?.release?.invoke(); current = it; attached.complete(Unit); true },
            removeAttached = { current?.release?.invoke(); current = null },
            inspectPdfPageCount = { 3 },
            onSubmissionBlockedChanged = submissionBlocked::set,
        )
        try {
            bridge.onPickerRequested(AttachmentPickerRequestId("first"))
            bridge.onPickerResult(AttachmentPickerRequestId("first"), "content://provider/first")
            withTimeout(5_000) { attached.await() }
            withTimeout(5_000) {
                while (bridge.uiState.isProcessing || bridge.uiState.staged == null) yield()
            }
            val input = current
            val file = previousFile.await()
            assertTrue(canSubmitPdfSummary(bridge.uiState, submissionBlocked.get(), busy = false))
            requireNotNull(input).onRequestAccepted()
            assertTrue(bridge.uiState.pdfControlsCollapsed)
            source.mimeType = "application/octet-stream"
            source.displayName = "unsupported.bin"
            source.bytes = "not a supported file".toByteArray()

            bridge.onPickerRequested(AttachmentPickerRequestId("replacement"))
            bridge.onPickerResult(AttachmentPickerRequestId("replacement"), "content://provider/replacement")
            withTimeout(5_000) { while (bridge.uiState.isProcessing) yield() }

            assertSame(input, current)
            assertTrue(file.exists())
            assertEquals(AttachmentComposerNotice.UNSUPPORTED, bridge.uiState.notice)
            assertTrue(bridge.uiState.pdfControlsCollapsed)
            assertTrue(canSubmitPdfSummary(bridge.uiState, submissionBlocked.get(), busy = false))
        } finally {
            bridge.close()
            scope.cancel()
            directory.deleteRecursively()
        }
    }

    private fun bridge(
        intake: AttachmentIntake,
        scope: CoroutineScope,
        attach: (AttachmentAnswerInput) -> Boolean,
        remove: () -> Unit,
    ) = AttachmentComposerBridge(
        intake = intake,
        scope = scope,
        fallbackDisplayName = "Attachment",
        makeInput = { _, name, _, release ->
            AttachmentAnswerInput(name, requiresVision = false,
                prepare = { PreparedAttachmentAnswer(text = "ready") }, release = release)
        },
        attach = attach,
        removeAttached = remove,
        inspectPdfPageCount = { null },
    )

    private class Source(
        var mimeType: String = "text/plain",
        var bytes: ByteArray = "note".toByteArray(),
        var displayName: String = "note.txt",
    ) : AttachmentContentSource {
        val openCalls = AtomicInteger()
        override fun getType(uri: String) = mimeType
        override fun getDisplayName(uri: String) = displayName
        override fun open(uri: String) = ByteArrayInputStream(bytes).also { openCalls.incrementAndGet() }
    }
}
