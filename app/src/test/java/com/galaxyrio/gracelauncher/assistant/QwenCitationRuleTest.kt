package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class QwenCitationRuleTest {
    @Test fun familyDetectionIsExplicit() {
        assertTrue(isQwen(AssistantModel.Qwen3_1_7B))
        assertTrue(isQwen(AssistantModel.Qwen2_5_1_5B))
        assertFalse(isQwen(AssistantModel.Gemma4))
        assertFalse(isQwen(AssistantModel.Gemma4E4B))
    }

    @Test fun qwenWebSynthesisAddsCitationRuleAfterExistingInstructions() {
        assertEquals("S\n$QWEN_CITATION_RULE", modelRetrievalInstructions(AssistantModel.Qwen3_1_7B, "S", ChatSource.WEB, false))
        assertEquals("S", modelRetrievalInstructions(AssistantModel.Qwen3_1_7B, "S", ChatSource.WEB, true))
        val out = modelRetrievalInstructions(AssistantModel.Qwen2_5_1_5B, "S", ChatSource.WEB, false)
        assertTrue(out.startsWith("Preserve every explicit year and named entity"))
        assertTrue(out.endsWith("S\n$QWEN_CITATION_RULE"))
        assertFalse(modelRetrievalInstructions(AssistantModel.Qwen2_5_1_5B, "S", ChatSource.WEB, true).contains(QWEN_CITATION_RULE))
    }

    @Test fun gemmaRetrievalIsByteUnchangedForEverySourceAndPass() {
        for (model in listOf(AssistantModel.Gemma4, AssistantModel.Gemma4E4B))
            for (source in ChatSource.values()) for (first in listOf(true, false))
                assertEquals("S", modelRetrievalInstructions(model, "S", source, first))
    }
}
