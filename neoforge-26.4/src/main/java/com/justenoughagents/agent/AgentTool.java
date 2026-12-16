package com.justenoughagents.agent;

import com.google.gson.JsonObject;
import com.justenoughagents.llm.LlmModels;

/**
 * Executable tool exposed to the AI Agent inside the ReAct tool-calling loop.
 */
public interface AgentTool {
    LlmModels.ToolDefinition definition();

    String execute(JsonObject arguments);
}
