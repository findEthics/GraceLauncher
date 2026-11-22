package com.galaxyrio.gracelauncher.platform

import org.junit.Assert.assertEquals
import org.junit.Test

class NotesTrustTest {
    private val pins = listOf(
        "c413059b07f32e655a5210b978ad91f82451cb7c54666ff077d01f551e4499e9",
        "33c2ff93cd66e872b17ed7f970e67546e77fd98ff22733da90a4cb46a038414c",
        "f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2")

    @Test fun eachPinnedSingleSignerIsAccepted() {
        pins.forEach { assertEquals(NotesStatus.OK, notesProviderVerdict("com.example.notes", listOf(it))) }
    }

    @Test fun wrongPackageMissingOrMultipleSignersAndUnknownHashesFailClosed() {
        assertEquals(NotesStatus.NOT_INSTALLED, notesProviderVerdict(null, emptyList()))
        assertEquals(NotesStatus.NOT_VERIFIED, notesProviderVerdict("impostor", listOf(pins[0])))
        assertEquals(NotesStatus.NOT_VERIFIED, notesProviderVerdict("com.example.notes", emptyList()))
        assertEquals(NotesStatus.NOT_VERIFIED, notesProviderVerdict("com.example.notes", pins.take(2)))
        assertEquals(NotesStatus.NOT_VERIFIED, notesProviderVerdict("com.example.notes", listOf("0".repeat(64))))
    }

    @Test fun oldProvidersFalseAndNullReadResponsesAreUnsupportedButWritesAreFailures() {
        for (method in listOf("list_tasks", "search_notes")) {
            assertEquals(NotesStatus.UNSUPPORTED, notesResponseStatus(method, false))
            assertEquals(NotesStatus.UNSUPPORTED, notesResponseStatus(method, null))
            assertEquals(NotesStatus.OK, notesResponseStatus(method, true))
        }
        for (method in listOf("insert_task", "create_note", "append_note", "list_notes")) {
            assertEquals(NotesStatus.FAILED, notesResponseStatus(method, false))
            assertEquals(NotesStatus.FAILED, notesResponseStatus(method, null))
            assertEquals(NotesStatus.OK, notesResponseStatus(method, true))
        }
    }
}
