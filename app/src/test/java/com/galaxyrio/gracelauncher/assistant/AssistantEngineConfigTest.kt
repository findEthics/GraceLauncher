package com.galaxyrio.gracelauncher.assistant

import com.google.ai.edge.litertlm.Backend
import org.junit.Assert.*
import org.junit.Test

class AssistantEngineConfigTest {
    @Test fun textEnginesUseValidSdkDefaultsWithoutEnablingVision() {
        for (gpu in listOf(false, true)) {
            val config = AssistantController.engineConfig("model.litertlm", gpu, false, ":nocache")
            assertNull(config.maxNumImages)
            assertNull(config.visionBackend)
            assertEquals(4096, config.maxNumTokens)
            assertEquals(gpu, config.backend is Backend.GPU)
        }
    }

    @Test fun rasterTranscriptionKeepsSingleImageCpuVision() {
        val config = AssistantController.engineConfig("model.litertlm", false, true, ":nocache")
        assertEquals(1, config.maxNumImages)
        assertTrue(config.backend is Backend.CPU)
        assertTrue(config.visionBackend is Backend.CPU)
    }
}
