package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class QwenWikiTopicRuleTest {
    @Test fun bothQwensGetFirstPassWikipediaTopicRule() {
        assertEquals("SYS\n$QWEN_WIKI_TOPIC_RULE", modelRetrievalInstructions(AssistantModel.Qwen3_1_7B, "SYS", ChatSource.WIKIPEDIA, true))
        assertEquals("SYS", modelRetrievalInstructions(AssistantModel.Qwen3_1_7B, "SYS", ChatSource.WIKIPEDIA, false))
        val out = modelRetrievalInstructions(AssistantModel.Qwen2_5_1_5B, "SYS", ChatSource.WIKIPEDIA, true)
        assertTrue(out.startsWith("Preserve every explicit year"))
        assertTrue(out.contains("must call query_wikipedia before answering"))
        assertTrue(out.contains("query_wikipedia requires exactly three string arguments"))
        assertTrue(out.contains("<|tool_call>call:query_wikipedia>"))
        assertTrue(out.endsWith("SYS\n$QWEN_WIKI_TOPIC_RULE"))
        val later = modelRetrievalInstructions(AssistantModel.Qwen2_5_1_5B, "SYS", ChatSource.WIKIPEDIA, false)
        assertTrue(later.startsWith("Preserve every explicit year"))
        assertTrue(later.endsWith("\nSYS"))
    }
}
