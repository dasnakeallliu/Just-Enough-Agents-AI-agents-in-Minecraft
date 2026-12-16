package com.justenoughagents.api;

import java.nio.file.Path;

/**
 * Dynamic system-prompt context provider for JEA addons.
 * Return a concise string (e.g. mod-specific mechanics, custom progression rules, or tips)
 * to append to the AI Agent's system prompt, or blank/null to omit.
 */
@FunctionalInterface
public interface JeaContextProvider {
    String provideContext(Path gameDir);
}
