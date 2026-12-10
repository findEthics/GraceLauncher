package com.galaxyrio.gracelauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareIntentContractTest {
    private fun file(
        mime: String = "application/pdf",
        stream: List<String>? = listOf("content://provider/doc/1"),
        clip: List<String> = emptyList(),
        clipItems: Int = clip.size,
        grant: Boolean = true,
        api: Int = 35,
    ) = ShareIntentShape(
        action = SHARE_SEND_ACTION,
        mimeType = mime,
        streamUris = stream,
        clipUris = clip,
        clipItemCount = clipItems,
        hasReadGrant = grant,
        apiLevel = api,
        ownPackageName = "com.galaxyrio.gracelauncher",
    )

    @Test fun sameUriInExtraStreamAndClipDataIsOneAttachment() {
        assertEquals(
            SharedAttachmentDecision.Accepted("content://provider/doc/1", "application/pdf"),
            validateSharedAttachment(file(clip = listOf("content://provider/doc/1"), clipItems = 1)),
        )
    }

    @Test fun textPlainWithStreamIsAttachmentNotCaptionText() {
        assertTrue(validateSharedAttachment(file(mime = "text/plain")) is SharedAttachmentDecision.Accepted)
    }

    @Test fun textPlainWithoutStreamRemainsOrdinaryTextShare() {
        assertEquals(
            SharedAttachmentDecision.NotAttachment,
            validateSharedAttachment(file(mime = "text/plain", stream = null, grant = false)),
        )
    }

    @Test fun fileWithoutScopedReadGrantIsRejected() {
        assertTrue(validateSharedAttachment(file(grant = false)) is SharedAttachmentDecision.Rejected)
    }

    @Test fun unsupportedMimeAndNonSendActionsAreRejected() {
        assertTrue(validateSharedAttachment(file(mime = "image/gif")) is SharedAttachmentDecision.Rejected)
        assertTrue(validateSharedAttachment(file().copy(action = "android.intent.action.SEND_MULTIPLE")) is SharedAttachmentDecision.Rejected)
    }

    @Test fun fileWithoutUriOrWithMalformedStreamIsRejected() {
        assertTrue(validateSharedAttachment(file(stream = null)) is SharedAttachmentDecision.Rejected)
        assertTrue(validateSharedAttachment(file(stream = emptyList())) is SharedAttachmentDecision.Rejected)
        assertTrue(validateSharedAttachment(file().copy(malformedStream = true)) is SharedAttachmentDecision.Rejected)
        assertTrue(validateSharedAttachment(file().copy(malformedData = true)) is SharedAttachmentDecision.Rejected)
    }

    @Test fun nonContentAndPrivateAppUrisAreRejected() {
        assertTrue(validateSharedAttachment(file(stream = listOf("file:///tmp/report.pdf"))) is SharedAttachmentDecision.Rejected)
        assertTrue(validateSharedAttachment(file(stream = listOf("content://com.galaxyrio.gracelauncher.private/file"))) is SharedAttachmentDecision.Rejected)
    }

    @Test fun conflictingOrMultipleUrisAreRejected() {
        assertTrue(validateSharedAttachment(file(clip = listOf("content://provider/doc/2"), clipItems = 1)) is SharedAttachmentDecision.Rejected)
        assertTrue(validateSharedAttachment(file(stream = listOf("content://provider/doc/1", "content://provider/doc/2"))) is SharedAttachmentDecision.Rejected)
        assertTrue(validateSharedAttachment(file(clip = listOf("content://provider/doc/1", "content://provider/doc/2"), clipItems = 2)) is SharedAttachmentDecision.Rejected)
        assertTrue(validateSharedAttachment(file(clipItems = 2)) is SharedAttachmentDecision.Rejected)
        assertTrue(validateSharedAttachment(file().copy(malformedClip = true)) is SharedAttachmentDecision.Rejected)
    }

    @Test fun pdfIsRejectedBeforeAndroid15ButAcceptedOnApi35() {
        assertTrue(validateSharedAttachment(file(api = 34)) is SharedAttachmentDecision.Rejected)
        assertTrue(validateSharedAttachment(file(api = 35)) is SharedAttachmentDecision.Accepted)
    }

    @Test fun mimeAllowlistHasNoWildcardAndOnlyAdvertisesSupportedFormats() {
        assertTrue(SHARE_ATTACHMENT_MIME_TYPES.containsAll(setOf(
            "image/jpeg", "image/png", "image/webp", "text/plain", "text/markdown", "text/x-markdown",
            DOCX_MIME_TYPE, "application/pdf",
        )))
        assertFalse(SHARE_ATTACHMENT_MIME_TYPES.any { it.contains('*') })
    }

    @Test fun relayConsumesEachDeliveryOnceAndRejectsUnknownTokens() {
        val delivery = ShareDelivery.Attachment(SharedAttachmentUri("content://provider/doc/1", "application/pdf"))
        val token = ShareDeliveryRelay.enqueue(delivery)

        assertEquals(delivery, ShareDeliveryRelay.consume(token))
        assertNull(ShareDeliveryRelay.consume(token))
        assertNull(ShareDeliveryRelay.consume("untrusted-token"))
    }
}
