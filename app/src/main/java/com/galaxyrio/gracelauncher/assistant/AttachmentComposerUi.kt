package com.galaxyrio.gracelauncher.assistant

import java.util.UUID

internal data class AttachmentPickerRequestId(val value: String)

internal data class AttachmentComposerUiState(
    val canPick: Boolean = true,
    val isProcessing: Boolean = false,
    val staged: AttachmentComposerPreview? = null,
    val pdfReadyForSummary: Boolean = false,
    val notice: AttachmentComposerNotice? = null,
    /** Present for long PDFs requiring a range and short PDFs where optional narrowing is useful. */
    val pageRange: AttachmentPageRangeUiState? = null,
    val pdfControlsCollapsed: Boolean = false,
)

internal fun canSubmitPdfSummary(
    state: AttachmentComposerUiState,
    submissionBlocked: Boolean,
    busy: Boolean,
) = state.canPick && state.staged?.kind == AttachmentKind.PDF && state.pdfReadyForSummary &&
    !state.isProcessing && !submissionBlocked && !busy

internal data class AttachmentComposerPreview(val displayName: String, val kind: AttachmentKind)

internal enum class AttachmentComposerIconType { IMAGE, DOCUMENT, PDF }

internal fun attachmentComposerIconType(kind: AttachmentKind) = when (kind) {
    AttachmentKind.JPEG, AttachmentKind.PNG, AttachmentKind.WEBP -> AttachmentComposerIconType.IMAGE
    AttachmentKind.TXT, AttachmentKind.MARKDOWN, AttachmentKind.DOCX -> AttachmentComposerIconType.DOCUMENT
    AttachmentKind.PDF -> AttachmentComposerIconType.PDF
}

internal enum class AttachmentComposerNotice {
    UNSUPPORTED,
    PDF_REQUIRES_ANDROID_15,
    FAILED,
}

internal data class AttachmentPageRangeUiState(
    val totalPages: Int,
    val firstPage: String = "",
    val lastPage: String = "",
    val maxSelectedPages: Int,
) {
    init {
        require(totalPages > 0)
        require(maxSelectedPages > 0)
    }
}

internal fun newAttachmentPickerRequestId() = AttachmentPickerRequestId(UUID.randomUUID().toString())

/** shortcut: generic-only providers may hide supported files; add a chooser fallback if users report it. */
internal fun attachmentPickerMimeTypes(sdk: Int): Array<String> = buildList {
    add("image/jpeg")
    add("image/png")
    add("image/webp")
    add("text/plain")
    add("text/markdown")
    add("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
    if (sdk >= 35) add("application/pdf")
}.toTypedArray()

internal fun isAttachmentPageEntry(value: String, totalPages: Int): Boolean {
    if (totalPages <= 0) return false
    return value.isEmpty() || (value.length <= totalPages.toString().length && value.all { it in '0'..'9' } &&
        value.toIntOrNull()?.let { it in 1..totalPages } == true)
}
