package com.justenoughagents.api;

import com.justenoughagents.graph.GraphModel;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Public developer addon API for Just Enough Agents (Minecraft 1.12.2 Forge, Java 8).
 */
public final class JeaApi {
    public static final String API_VERSION = "1.0.0";

    public interface ContextProvider {
        String provideContext(Path gameDir);
    }

    private static final Object LOCK = new Object();
    private static final Map<String, JeaAddonTool> TOOLS = new LinkedHashMap<String, JeaAddonTool>();
    private static final List<JeaStorageAdapter> STORAGE_ADAPTERS = new CopyOnWriteArrayList<JeaStorageAdapter>();
    private static final Map<String, ContextProvider> CONTEXT_PROVIDERS = new LinkedHashMap<String, ContextProvider>();

    private JeaApi() {
    }

    public static void registerTool(JeaAddonTool tool) {
        if (tool == null || tool.name() == null || tool.name().trim().isEmpty()) return;
        synchronized (LOCK) {
            TOOLS.put(tool.name().trim(), tool);
        }
    }

    public static List<JeaAddonTool> getRegisteredTools() {
        synchronized (LOCK) {
            return Collections.unmodifiableList(new ArrayList<JeaAddonTool>(TOOLS.values()));
        }
    }

    public static void registerStorageAdapter(JeaStorageAdapter adapter) {
        if (adapter != null) STORAGE_ADAPTERS.add(adapter);
    }

    public static List<JeaStorageAdapter> getRegisteredStorageAdapters() {
        return Collections.unmodifiableList(new ArrayList<JeaStorageAdapter>(STORAGE_ADAPTERS));
    }

    public static void registerContextProvider(String id, ContextProvider provider) {
        if (id == null || id.trim().isEmpty() || provider == null) return;
        synchronized (LOCK) {
            CONTEXT_PROVIDERS.put(id.trim(), provider);
        }
    }

    public static String buildAddonContextPromptSection(Path gameDir, int maxChars) {
        List<Map.Entry<String, ContextProvider>> entries;
        synchronized (LOCK) {
            if (CONTEXT_PROVIDERS.isEmpty()) return "";
            entries = new ArrayList<Map.Entry<String, ContextProvider>>(CONTEXT_PROVIDERS.entrySet());
        }
        StringBuilder sb = new StringBuilder();
        int budget = Math.max(256, maxChars);
        for (Map.Entry<String, ContextProvider> e : entries) {
            try {
                String text = e.getValue().provideContext(gameDir);
                if (text == null || text.trim().isEmpty()) continue;
                String block = "[" + e.getKey() + "]\n" + text.trim() + "\n";
                if (sb.length() + block.length() > budget) break;
                sb.append(block);
            } catch (Throwable ignored) {
            }
        }
        return sb.length() == 0 ? "" : "\n\n=== Addon Context ===\n" + sb.toString().trim();
    }

    public static boolean pushVisualGraph(String title, String nodesJson, String edgesJson) {
        try {
            GraphModel.GraphDocument doc = GraphModel.fromAgentJson(title, nodesJson, edgesJson);
            if (doc.nodes().isEmpty()) return false;
            GraphModel.GraphStore.getInstance().addGraph(doc);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
