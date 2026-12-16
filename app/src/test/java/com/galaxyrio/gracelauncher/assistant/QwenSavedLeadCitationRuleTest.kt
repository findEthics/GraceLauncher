package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class QwenSavedLeadCitationRuleTest {
    @Test fun bothQwensGetBracketedLeadRule() {
        for (model in listOf(AssistantModel.Qwen3_1_7B, AssistantModel.Qwen2_5_1_5B))
            assertEquals(SourceFollowUp.INSTRUCTIONS + "\n" + QWEN_SAVED_LEAD_CITATION_RULE,
                modelSavedInstructions(model, SourceFollowUp.INSTRUCTIONS))
        assertTrue(QWEN_SAVED_LEAD_CITATION_RULE.contains("[3]"))
    }

    @Test fun gemmaExactHeadlineRuleIsByteUnchanged() {
        for (model in listOf(AssistantModel.Gemma4, AssistantModel.Gemma4E4B))
            assertEquals("S\nRepeat each source's exact Headline in your answer, followed by its summary and numbered citation.",
                modelSavedInstructions(model, "S"))
    }
}
