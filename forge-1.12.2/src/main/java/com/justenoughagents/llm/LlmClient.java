package com.justenoughagents.llm;

import java.io.IOException;
import java.util.function.Consumer;

public interface LlmClient {
    LlmModels.LlmResponse chat(LlmModels.LlmRequest request, Consumer<String> onTokenDelta) throws IOException;
}
