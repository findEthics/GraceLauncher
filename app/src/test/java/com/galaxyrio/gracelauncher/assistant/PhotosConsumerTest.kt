package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class PhotosConsumerTest {
    @Test fun typedClearWhileRequestBlockedReachesClearRouteAndRejectsLateCompletion() {
        val chat = AssistantChatState()
        val blocked = java.util.concurrent.CompletableFuture<PhotoReply>()
        var accepted: Boolean? = null
        var request = 0L
        val cancelled = mutableListOf<Long>()
        chat.photos.onInvalidate = cancelled::add
        chat.draft = "/photos synthetic fixture"
        assertTrue(handlePhotoSubmit(chat, false) {
            request = chat.photos.begin()
            blocked.thenAccept { reply -> accepted = chat.photos.complete(request, reply) }
        })
        assertTrue(chat.photos.busy)
        chat.draft = "/clear"
        assertTrue(canSubmitAssistantInput(chat.draft, busy = chat.photos.busy, recall = false))
        assertEquals(AttachmentSubmitRoute.CLEAR, attachmentSubmitRoute(chat, chat.draft))
        assertTrue(handleAttachmentSubmit(chat, busy = chat.photos.busy, clear = { chat.clearAndOpen() }, local = { fail("not an attachment") }))
        assertTrue(chat.visible)
        assertEquals(ChatSource.NONE, chat.source)
        assertFalse(chat.photos.busy)
        assertEquals(listOf(request), cancelled)
        blocked.complete(PhotoReply("ok", listOf(PhotoRow("a".repeat(32), byteArrayOf(1)))))
        assertEquals(false, accepted)
        assertTrue(chat.photos.rows.isEmpty())
        assertTrue(chat.turns.isEmpty())
        assertTrue(chat.context(900).isEmpty())
    }

    @Test fun removingSourceDuringBlockedRequestRejectsLateCompletion() {
        val chat = AssistantChatState()
        chat.source = ChatSource.PHOTOS
        val request = chat.photos.begin()
        val blocked = java.util.concurrent.CompletableFuture<PhotoReply>()
        var accepted: Boolean? = null
        var cancelled: Long? = null
        chat.photos.onInvalidate = { cancelled = it }
        blocked.thenAccept { reply -> accepted = chat.photos.complete(request, reply) }
        chat.source = ChatSource.NONE
        blocked.complete(PhotoReply("ok", listOf(PhotoRow("a".repeat(32), byteArrayOf(1)))))
        assertEquals(request, cancelled)
        assertEquals(false, accepted)
        assertFalse(chat.photos.busy)
        assertTrue(chat.photos.rows.isEmpty())
    }

    @Test fun slashIsDiscoverableWithoutOtherProviders() {
        assertTrue(slashSuggestions("/photos", false).any { it.token == "photos" })
        assertEquals("PHOTOS", parseSourcePrefix("/photos cats", false)?.first?.name)
    }
    @Test fun selectedPhotosConsumesLiteralQueriesWithoutChatHistory() {
        val chat = AssistantChatState()
        chat.draft = "/photos"
        val queries = mutableListOf<String>()
        assertTrue(handlePhotoSubmit(chat, false, queries::add))
        for (query in listOf("my cat", "source 1", "/remember my dog", "/web private")) {
            chat.draft = query
            assertTrue(handlePhotoSubmit(chat, false, queries::add))
        }
        assertEquals(listOf("my cat", "source 1", "/remember my dog", "/web private"), queries)
        assertTrue(chat.turns.isEmpty())
        assertTrue(chat.context(900).isEmpty())
        chat.draft = "/clear"
        assertFalse(handlePhotoSubmit(chat, false, queries::add))
    }
    @Test fun generationRejectsLateResultsAndClearDropsPrivateState() {
        val chat = AssistantChatState()
        chat.source = ChatSource.PHOTOS
        val id = chat.photos.begin()
        chat.source = ChatSource.NONE
        assertFalse(chat.photos.complete(id, PhotoReply("ok", listOf(PhotoRow("a".repeat(32), byteArrayOf(1))))))
        assertTrue(chat.photos.rows.isEmpty())
        chat.source = ChatSource.PHOTOS
        val next = chat.photos.begin()
        assertTrue(chat.photos.complete(next, PhotoReply("ok", emptyList())))
        chat.clearAndOpen()
        assertEquals(ChatSource.NONE, chat.source)
        assertTrue(chat.photos.rows.isEmpty())
        assertFalse(chat.photos.busy)
    }
    @Test fun busyDoesNotQueueOrRewrite() {
        val chat = AssistantChatState(); chat.source = ChatSource.PHOTOS; chat.draft = "cats"
        assertTrue(handlePhotoSubmit(chat, true) { fail("must not submit") })
        assertEquals("cats", chat.draft)
    }
    @Test fun variantPinsRequireOwnerAndOneCurrentSigner() {
        assertTrue(PhotoWire.trusted("app.lumen", listOf(PhotoWire.RELEASE), false))
        assertFalse(PhotoWire.trusted("app.lumen", listOf(PhotoWire.DEBUG), false))
        assertTrue(PhotoWire.trusted("app.lumen", listOf(PhotoWire.DEBUG), true))
        assertFalse(PhotoWire.trusted("other", listOf(PhotoWire.RELEASE), true))
        assertFalse(PhotoWire.trusted("app.lumen", listOf(PhotoWire.RELEASE, PhotoWire.DEBUG), true))
        assertFalse(PhotoWire.trusted("app.lumen", emptyList(), true))
    }
    private fun row() = mapOf("handle" to "a".repeat(32), "jpeg" to byteArrayOf(1))
    private fun reply(rows: Any? = listOf(row())) = mapOf("v" to 1, "status" to "ok", "request_id" to 7L, "results" to rows)
    @Test fun wireAcceptsExactVersionTypesAndBoundsOnly() {
        assertEquals(1, PhotoWire.parse(reply(), 7L, 100).rows.size)
        val invalid = listOf(reply() + ("v" to 1L), reply() + ("request_id" to 7), reply() + ("request_id" to 8L),
            reply() + ("extra" to "private"), reply(List(13) { row() }), reply(listOf(row() + ("uri" to "content://media/1"))),
            reply(listOf(row() + ("jpeg" to ByteArray(24 * 1024 + 1)))), reply(listOf(row() + ("handle" to "content://media/1"))),
            reply(listOf(row() + ("jpeg" to byteArrayOf()))))
        invalid.forEach { assertEquals("failure", PhotoWire.parse(it, 7L, 100).status) }
        assertEquals("failure", PhotoWire.parse(reply(), 7L, 300 * 1024 + 1).status)
        assertEquals("denied", PhotoWire.parse(mapOf("v" to 1, "status" to "denied"), 7L, 100).status)
    }
}
