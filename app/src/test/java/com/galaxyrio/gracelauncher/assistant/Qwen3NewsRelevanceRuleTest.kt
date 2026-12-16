package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class Qwen3NewsRelevanceRuleTest {
    @Test fun onlyQwen3GetsRelevanceRule() {
        assertEquals("S\n$QWEN3_NEWS_RELEVANCE_RULE", modelNewsInstructions(AssistantModel.Qwen3_1_7B, "S"))
        assertEquals("S\nIf no numbered item answers the question, say that; never answer from memory.",
            modelNewsInstructions(AssistantModel.Qwen2_5_1_5B, "S"))
        for (model in listOf(AssistantModel.Gemma4, AssistantModel.Gemma4E4B))
            assertEquals("S", modelNewsInstructions(model, "S"))
    }
}
