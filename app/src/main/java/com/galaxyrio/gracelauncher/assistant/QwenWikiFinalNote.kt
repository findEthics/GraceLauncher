package com.galaxyrio.gracelauncher.assistant

/** Put the tool-free reminder next to the final evidence, rather than far back in the system prompt. */
internal object QwenWikiFinalNote {
    const val KEY = "app_note"
    const val NOTE = "Retrieval is finished and no tools remain. Do not write any tool call or JSON. " +
        "Answer the user's question now in plain sentences using only the numbered text above, ending each factual sentence with its source number like [1]. " +
        "If that text does not answer it, say so."

    fun apply(model: AssistantModel, wiki: Boolean, nextPassHasTools: Boolean, result: Map<String, String>): Map<String, String> =
        if (isQwen(model) && wiki && !nextPassHasTools && "error" !in result && KEY !in result)
            result + (KEY to NOTE)
        else result
}
