package com.justenoughagents.llm;

import java.io.IOException;
import java.util.function.Consumer;

/**
 * Common interface for all LLM provider adapters.
 */
public interface LlmClient {
    /**
     * Executes a chat completion request.
     *
     * @param request     The unified request payload.
     * @param onTextDelta Optional callback receiving streamed or incremental text deltas.
     * @return The parsed response including text and/or tool calls.
     */
    LlmModels.LlmResponse chat(LlmModels.LlmRequest request, Consumer<String> onTextDelta) throws IOException, InterruptedException;
}
