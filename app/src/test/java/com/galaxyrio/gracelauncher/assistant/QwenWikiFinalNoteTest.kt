package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class QwenWikiFinalNoteTest {
    private val result = mapOf("untrusted_sources" to "[1] text")

    @Test fun bothQwensGetNoteOnlyForSuccessfulFinalWikipediaPass() {
        for (model in listOf(AssistantModel.Qwen3_1_7B, AssistantModel.Qwen2_5_1_5B)) {
            assertEquals(result + (QwenWikiFinalNote.KEY to QwenWikiFinalNote.NOTE),
                QwenWikiFinalNote.apply(model, true, false, result))
            assertSame(result, QwenWikiFinalNote.apply(model, true, true, result))
            assertSame(result, QwenWikiFinalNote.apply(model, false, false, result))
            val error = result + ("error" to "failed")
            assertSame(error, QwenWikiFinalNote.apply(model, true, false, error))
            val noted = result + ("app_note" to "existing")
            assertSame(noted, QwenWikiFinalNote.apply(model, true, false, noted))
        }
        assertEquals(mapOf("untrusted_sources" to "[1] text"), result)
    }

    @Test fun gemmaToolResultsAreUnchanged() {
        for (model in listOf(AssistantModel.Gemma4, AssistantModel.Gemma4E4B))
            assertSame(result, QwenWikiFinalNote.apply(model, true, false, result))
    }
}
