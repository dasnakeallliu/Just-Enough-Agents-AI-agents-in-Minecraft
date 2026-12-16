package com.justenoughagents.api;

/**
 * Parameter schema for a custom {@link JeaAddonTool}.
 *
 * @param name        JSON property name (e.g. "query", "radius", "item_id")
 * @param type        JSON Schema type: "string", "integer", "number", or "boolean"
 * @param description Human/LLM-readable explanation of this parameter
 * @param required    Whether the LLM must provide this parameter
 */
public record JeaToolParameter(
        String name,
        String type,
        String description,
        boolean required
) {
}
