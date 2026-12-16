package com.justenoughagents.api;

import com.google.gson.JsonObject;

import java.util.List;

/**
 * Public interface for third-party Forge addons to register custom AI Agent tools.
 * Tools registered via {@link JeaApi#registerTool(JeaAddonTool)} or {@link JeaRegisterEvent}
 * are automatically exposed to all in-game LLM providers AND the built-in Local MCP server.
 */
public interface JeaAddonTool {
    /**
     * Unique snake_case tool identifier (e.g. "myaddon_inspect_network").
     * Avoid colliding with built-in JEA tool names.
     */
    String name();

    /**
     * Clear description explaining to the AI when and why to call this tool.
     */
    String description();

    /**
     * Parameter schema list for tool calling.
     */
    List<JeaToolParameter> parameters();

    /**
     * Executes the tool and returns a concise, plain-text or JSON string for the LLM.
     * Respect {@link JeaToolContext#fairPlayRestricted()} when exposing hidden world/entity data.
     */
    String execute(JsonObject args, JeaToolContext context);
}
