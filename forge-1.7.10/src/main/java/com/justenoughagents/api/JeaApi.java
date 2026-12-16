package com.justenoughagents.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class JeaApi {
    private static final Map<String, JeaAddonTool> TOOLS = new LinkedHashMap<String, JeaAddonTool>();
    private static final List<JeaStorageAdapter> STORAGE_ADAPTERS = new ArrayList<JeaStorageAdapter>();

    private JeaApi() {
    }

    public static synchronized void registerTool(JeaAddonTool tool) {
        if (tool != null && tool.name() != null && !tool.name().trim().isEmpty()) {
            TOOLS.put(tool.name().trim(), tool);
        }
    }

    public static synchronized void registerStorageAdapter(JeaStorageAdapter adapter) {
        if (adapter != null) {
            STORAGE_ADAPTERS.add(adapter);
        }
    }

    public static synchronized List<JeaAddonTool> getRegisteredTools() {
        return Collections.unmodifiableList(new ArrayList<JeaAddonTool>(TOOLS.values()));
    }

    public static synchronized List<JeaStorageAdapter> getRegisteredStorageAdapters() {
        return Collections.unmodifiableList(new ArrayList<JeaStorageAdapter>(STORAGE_ADAPTERS));
    }

    public static String buildAddonContextPromptSection(java.nio.file.Path gameDir, int maxChars) {
        return "";
    }
}
