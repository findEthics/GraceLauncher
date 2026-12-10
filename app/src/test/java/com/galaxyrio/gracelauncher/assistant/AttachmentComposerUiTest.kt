package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentComposerUiTest {
    @Test fun previewIconFollowsTheSupportedAttachmentType() {
        assertEquals(AttachmentComposerIconType.IMAGE, attachmentComposerIconType(AttachmentKind.JPEG))
        assertEquals(AttachmentComposerIconType.IMAGE, attachmentComposerIconType(AttachmentKind.PNG))
        assertEquals(AttachmentComposerIconType.IMAGE, attachmentComposerIconType(AttachmentKind.WEBP))
        assertEquals(AttachmentComposerIconType.DOCUMENT, attachmentComposerIconType(AttachmentKind.TXT))
        assertEquals(AttachmentComposerIconType.DOCUMENT, attachmentComposerIconType(AttachmentKind.MARKDOWN))
        assertEquals(AttachmentComposerIconType.DOCUMENT, attachmentComposerIconType(AttachmentKind.DOCX))
        assertEquals(AttachmentComposerIconType.PDF, attachmentComposerIconType(AttachmentKind.PDF))
    }

    @Test fun pickerAllowsOnlySupportedTypesAndAddsPdfStartingAtAndroid15() {
        val beforeAndroid15 = listOf(
            "image/jpeg",
            "image/png",
            "image/webp",
            "text/plain",
            "text/markdown",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        )

        assertEquals(beforeAndroid15, attachmentPickerMimeTypes(34).toList())
        assertFalse(attachmentPickerMimeTypes(34).contains("application/pdf"))
        assertEquals(beforeAndroid15 + "application/pdf", attachmentPickerMimeTypes(35).toList())
    }

    @Test fun pageNumberInputKeepsOneBasedDocumentBounds() {
        assertTrue(isAttachmentPageEntry("", 12))
        assertTrue(isAttachmentPageEntry("1", 12))
        assertTrue(isAttachmentPageEntry("12", 12))
        assertFalse(isAttachmentPageEntry("0", 12))
        assertFalse(isAttachmentPageEntry("13", 12))
        assertFalse(isAttachmentPageEntry("-1", 12))
        assertFalse(isAttachmentPageEntry("1a", 12))
        assertFalse(isAttachmentPageEntry("", 0))
    }

    @Test fun pageRangeLimitIsProvidedByTheCaller() {
        val range = AttachmentPageRangeUiState(totalPages = 12, maxSelectedPages = 6)
        assertEquals(6, range.maxSelectedPages)
    }

    @Test fun blankPdfSendRequiresAReadyIdleUnblockedPdf() {
        val ready = AttachmentComposerUiState(
            staged = AttachmentComposerPreview("report.pdf", AttachmentKind.PDF),
            pdfReadyForSummary = true,
        )

        assertTrue(canSubmitPdfSummary(ready, submissionBlocked = false, busy = false))
        assertFalse(canSubmitPdfSummary(ready.copy(canPick = false), submissionBlocked = false, busy = false))
        assertFalse(canSubmitPdfSummary(ready.copy(isProcessing = true), submissionBlocked = false, busy = false))
        assertFalse(canSubmitPdfSummary(ready, submissionBlocked = true, busy = false))
        assertFalse(canSubmitPdfSummary(ready, submissionBlocked = false, busy = true))
        assertFalse(canSubmitPdfSummary(
            ready.copy(pdfReadyForSummary = false, notice = AttachmentComposerNotice.FAILED),
            submissionBlocked = false,
            busy = false,
        ))
        assertFalse(canSubmitPdfSummary(
            ready.copy(staged = AttachmentComposerPreview("note.txt", AttachmentKind.TXT)),
            submissionBlocked = false,
            busy = false,
        ))
    }
}
