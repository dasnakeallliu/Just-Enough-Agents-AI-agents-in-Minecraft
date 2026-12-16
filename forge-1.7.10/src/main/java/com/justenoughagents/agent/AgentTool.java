package com.justenoughagents.agent;

import com.google.gson.JsonObject;
import com.justenoughagents.llm.LlmModels;

public interface AgentTool {
    LlmModels.ToolDefinition definition();
    String execute(JsonObject args);
}
