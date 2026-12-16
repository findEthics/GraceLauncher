package com.galaxyrio.gracelauncher.assistant

internal fun isQwen(model: AssistantModel): Boolean =
    model == AssistantModel.Qwen3_1_7B || model == AssistantModel.Qwen2_5_1_5B

internal fun modelRetrievalInstructions(model: AssistantModel, system: String, source: ChatSource, firstReply: Boolean = true): String = when (model) {
    AssistantModel.Qwen3_1_7B -> qwenRetrievalInstructions(system, source, firstReply)
    AssistantModel.Qwen2_5_1_5B -> qwenRetrievalInstructions(qwen25RetrievalInstructions(system, source, firstReply), source, firstReply)
    else -> system
}

private fun qwen25RetrievalInstructions(system: String, source: ChatSource, firstReply: Boolean): String {
    val dates = "Preserve every explicit year and named entity from the question in the search query and answer. " +
        "For a winner in a requested year, report that year's winner, not the latest winner. " +
        "Evidence from a different year does not answer the question.\n"
    if (!firstReply) return dates + system
    val tool = when (source) {
        ChatSource.WEB -> "search_web"
        ChatSource.WIKIPEDIA -> "query_wikipedia"
        else -> return system
    }
    val example = if (source == ChatSource.WEB) "<|tool_call>call:search_web>population of Paris" else
        """<|tool_call>call:query_wikipedia>{"topic":"Paris","lang":"en","focus":"population"}"""
    val arguments = if (source == ChatSource.WIKIPEDIA)
        "query_wikipedia requires exactly three string arguments: topic (article topic), lang (two-letter question language), focus (requested facts). " else ""
    return dates + "For factual questions, you must call $tool before answering. " +
        "Your first response must contain only the tool request, never an answer from memory. " +
        arguments +
        "If native function calling is unavailable, output exactly this text format, substituting the user's topic, language and facts: " +
        example + "\nThis is only a format example, not the user's topic. Do not add quotes, code fences or commentary. " +
        "After the tool returns, answer only from its evidence.\n" + system
}

/** News is one tool-free pass; the smallest Qwen is also told not to answer from memory when the items miss the question. */
internal fun modelNewsInstructions(model: AssistantModel, system: String): String = when (model) {
    AssistantModel.Qwen2_5_1_5B -> system + "\nIf no numbered item answers the question, say that; never answer from memory."
    AssistantModel.Qwen3_1_7B -> system + "\n" + QWEN3_NEWS_RELEVANCE_RULE
    else -> system
}

/** Qwen3 lists off-topic headlines; ask it to filter to the requested topic or say none match. */
internal const val QWEN3_NEWS_RELEVANCE_RULE =
    "Before answering, check each numbered item: keep only items that are about the exact topic or category the user asked for, and skip all others. " +
        "A shared word or place name alone does not make an item relevant. " +
        "If no item is about the requested topic, reply only that the retrieved news has nothing on it, and list no items."

internal fun modelSavedInstructions(model: AssistantModel, system: String): String =
    if (model == AssistantModel.Gemma4 || model == AssistantModel.Gemma4E4B)
        system + "\nRepeat each source's exact Headline in your answer, followed by its summary and numbered citation."
    else if (isQwen(model)) system + "\n" + QWEN_SAVED_LEAD_CITATION_RULE
    else system

internal const val QWEN_SAVED_LEAD_CITATION_RULE =
    "Begin your reply with the bracketed number of the source you describe, for example \"[3] states that ...\", never \"Source 3\"."

internal const val QWEN_CITATION_RULE =
    "When answering from numbered sources, end every factual sentence with the bracketed number of the source that states it, like [1] or [2]. " +
        "Do not write phrases like 'the first source' or 'the excerpts'; use the bracketed number instead."

internal const val QWEN_WIKI_TOPIC_RULE =
    "For query_wikipedia, topic must be the specific named work, place, event or thing that appears in the question, " +
        "never a person or answer you guess from memory."

private fun qwenRetrievalInstructions(system: String, source: ChatSource, firstReply: Boolean): String = when {
    firstReply && source == ChatSource.WIKIPEDIA -> system + "\n" + QWEN_WIKI_TOPIC_RULE
    firstReply || source != ChatSource.WEB -> system
    else -> system + "\n" + QWEN_CITATION_RULE
}
