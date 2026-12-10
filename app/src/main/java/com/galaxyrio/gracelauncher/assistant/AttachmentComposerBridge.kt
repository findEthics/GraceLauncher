package com.galaxyrio.gracelauncher.assistant

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.galaxyrio.gracelauncher.SharedAttachmentUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Activity-composition owner for transient picker/share URIs and staged bytes. */
internal class AttachmentComposerBridge(
    private val intake: AttachmentIntake,
    private val scope: CoroutineScope,
    private val fallbackDisplayName: String,
    private val makeInput: (StagedAttachment, String, PdfPageRange?, () -> Unit) -> AttachmentAnswerInput,
    private val attach: (AttachmentAnswerInput) -> Boolean,
    private val removeAttached: () -> Unit,
    private val inspectPdfPageCount: suspend (StagedAttachment) -> Int?,
    private val canStage: () -> Boolean = { true },
    private val currentChatRevision: () -> Long = { 0L },
    private val onSubmissionBlockedChanged: (Boolean) -> Unit = {},
) {
    var uiState by mutableStateOf(AttachmentComposerUiState())
        private set

    private var pickerRequest: AttachmentPickerRequestId? = null
    private var stageJob: Job? = null
    private var operation = 0L
    private var attachmentLease = 0L
    private var current: StagedAttachment? = null
    private var lastChatRevision: Long? = null
    private var closed = false
    private var intakePending = false
    private var pdfRangePending = false
    private var submissionBlocked = false

    private fun updateSubmissionBlocked() {
        val blocked = intakePending || pdfRangePending
        if (blocked != submissionBlocked) {
            submissionBlocked = blocked
            onSubmissionBlockedChanged(blocked)
        }
    }

    fun onPickerRequested(request: AttachmentPickerRequestId) {
        if (!closed) pickerRequest = request
    }

    fun onPickerResult(request: AttachmentPickerRequestId, uri: String?) {
        if (closed || pickerRequest != request) return
        pickerRequest = null
        uri?.let(::stage)
    }

    fun onSharedAttachment(attachment: SharedAttachmentUri) {
        if (closed) return
        pickerRequest = null
        val mimeType = attachment.mimeType.substringBefore(';').trim().lowercase()
        if (Build.VERSION.SDK_INT < 35 && mimeType in PDF_MIME_TYPES) {
            invalidateOperation()
            intakePending = false
            updateSubmissionBlocked()
            uiState = uiState.copy(isProcessing = false, notice = AttachmentComposerNotice.PDF_REQUIRES_ANDROID_15)
            return
        }
        stage(attachment.uri)
    }

    fun onPageRangeChanged(first: String, last: String) {
        val pages = uiState.pageRange ?: return
        uiState = uiState.copy(pageRange = pages.copy(firstPage = first, lastPage = last))
        val staged = current?.takeIf { it.kind == AttachmentKind.PDF } ?: return
        val selected = pageRange(first, last, pages.totalPages)
        if (selected == null) {
            pdfRangePending = true
            updateSubmissionBlocked()
            return
        }
        if (!bind(staged, selected)) {
            uiState = AttachmentComposerUiState(notice = AttachmentComposerNotice.FAILED)
            pdfRangePending = true
        } else {
            pdfRangePending = false
        }
        updateSubmissionBlocked()
    }

    fun removeAttachment() {
        if (closed) return
        invalidateOperation()
        intakePending = false
        pdfRangePending = false
        updateSubmissionBlocked()
        val hadAttachment = current != null || intake.active != null
        intake.remove()
        if (hadAttachment) removeAttached()
        current = null
        attachmentLease++
        uiState = AttachmentComposerUiState()
    }

    /** Back/clear/model-switch already removed the controller input; release any still-running intake too. */
    fun onChatStateChanged(hasAttachment: Boolean, revision: Long) {
        val previous = lastChatRevision
        lastChatRevision = revision
        if (previous != null && previous != revision && !hasAttachment) {
            invalidateOperation()
            intakePending = false
            pdfRangePending = false
            updateSubmissionBlocked()
            intake.remove()
            current = null
            attachmentLease++
            uiState = AttachmentComposerUiState()
        }
    }

    /** Composition disposal never saves a URI/grant or leaves a staged file behind. */
    fun close() {
        if (closed) return
        closed = true
        invalidateOperation()
        intakePending = false
        pdfRangePending = false
        updateSubmissionBlocked()
        if (current != null) removeAttached()
        current = null
        attachmentLease++
        intake.close()
        uiState = AttachmentComposerUiState()
    }

    private fun stage(uri: String) {
        if (!canStage()) {
            invalidateOperation()
            intakePending = false
            updateSubmissionBlocked()
            uiState = uiState.copy(isProcessing = false, notice = AttachmentComposerNotice.FAILED)
            return
        }
        val request = ++operation
        val chatRevision = currentChatRevision()
        stageJob?.cancel()
        intakePending = true
        updateSubmissionBlocked()
        uiState = uiState.copy(isProcessing = true, notice = null)
        stageJob = scope.launch {
            val result = try {
                intake.stage(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                AttachmentIntakeResult.Rejected(AttachmentIntakeFailure.UNREADABLE)
            }
            if (closed || request != operation || chatRevision != currentChatRevision()) {
                (result as? AttachmentIntakeResult.Staged)?.attachment?.let(::releaseIfActive)
                if (!closed && request == operation) {
                    intakePending = false
                    pdfRangePending = false
                    updateSubmissionBlocked()
                    uiState = AttachmentComposerUiState()
                }
                return@launch
            }
            when (result) {
                is AttachmentIntakeResult.Rejected -> {
                    uiState = uiState.copy(
                        isProcessing = false,
                        notice = when (result.reason) {
                            AttachmentIntakeFailure.UNSUPPORTED, AttachmentIntakeFailure.TYPE_MISMATCH -> AttachmentComposerNotice.UNSUPPORTED
                            else -> AttachmentComposerNotice.FAILED
                        },
                    )
                    intakePending = false
                    updateSubmissionBlocked()
                }
                is AttachmentIntakeResult.Staged -> {
                    val staged = result.attachment
                    current = staged
                    val previousRangePending = pdfRangePending
                    val accepted = bind(staged, null)
                    if (!accepted) {
                        uiState = AttachmentComposerUiState(notice = AttachmentComposerNotice.FAILED)
                        intakePending = false
                        pdfRangePending = previousRangePending
                        updateSubmissionBlocked()
                        return@launch
                    }
                    pdfRangePending = false
                    val displayName = staged.displayName ?: fallbackDisplayName
                    uiState = AttachmentComposerUiState(
                        isProcessing = staged.kind == AttachmentKind.PDF,
                        staged = AttachmentComposerPreview(displayName, staged.kind),
                    )
                    if (staged.kind == AttachmentKind.PDF) {
                        val count = try {
                            inspectPdfPageCount(staged)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        if (closed || request != operation || current !== staged) return@launch
                        val pageRange = count?.takeIf { it in 2..PDF_MAX_PAGES }?.let { totalPages ->
                            val rangeRequired = totalPages > PDF_MAX_SELECTED_PAGES
                            AttachmentPageRangeUiState(
                                totalPages = totalPages,
                                firstPage = if (rangeRequired) "" else "1",
                                lastPage = if (rangeRequired) "" else totalPages.toString(),
                                maxSelectedPages = minOf(PDF_MAX_SELECTED_PAGES, totalPages),
                            )
                        }
                        intakePending = false
                        pdfRangePending = pageRange?.firstPage?.isBlank() == true
                        val pdfReadyForSummary = count in 1..PDF_MAX_PAGES
                        uiState = uiState.copy(
                            isProcessing = false,
                            pageRange = pageRange,
                            pdfReadyForSummary = pdfReadyForSummary,
                            notice = if (pdfReadyForSummary) null else AttachmentComposerNotice.FAILED,
                        )
                        updateSubmissionBlocked()
                    } else {
                        intakePending = false
                        updateSubmissionBlocked()
                    }
                }
            }
        }
    }

    private fun bind(staged: StagedAttachment, selected: PdfPageRange?): Boolean {
        val lease = ++attachmentLease
        current = staged
        val release = { release(staged, lease) }
        val input = try {
            makeInput(staged, staged.displayName ?: fallbackDisplayName, selected, release)
        } catch (_: Exception) {
            release()
            return false
        }
        input.onRequestAccepted = {
            if (!closed && current === staged && attachmentLease == lease && staged.kind == AttachmentKind.PDF)
                uiState = uiState.copy(pdfControlsCollapsed = true)
        }
        input.onPageRangeRequired = {
            if (!closed && current === staged && attachmentLease == lease && staged.kind == AttachmentKind.PDF)
                uiState = uiState.copy(pdfControlsCollapsed = false)
        }
        val accepted = try {
            attach(input)
        } catch (_: Exception) {
            false
        }
        if (!accepted) input.release()
        return accepted
    }

    private fun release(staged: StagedAttachment, lease: Long) {
        if (attachmentLease != lease || current !== staged) return
        current = null
        releaseIfActive(staged)
    }

    private fun releaseIfActive(staged: StagedAttachment) {
        if (intake.active === staged) intake.remove()
    }

    private fun pageRange(first: String, last: String, totalPages: Int): PdfPageRange? {
        val from = first.toIntOrNull() ?: return null
        val through = last.toIntOrNull() ?: return null
        if (from !in 1..totalPages || through !in from..totalPages || through.toLong() - from + 1 > PDF_MAX_SELECTED_PAGES) return null
        return PdfPageRange(from, through)
    }

    private fun invalidateOperation() {
        operation++
        stageJob?.cancel()
        stageJob = null
        pickerRequest = null
    }

    private companion object {
        val PDF_MIME_TYPES = setOf("application/pdf", "application/x-pdf")
    }
}
