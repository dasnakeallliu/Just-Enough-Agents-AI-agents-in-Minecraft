package com.justenoughagents.api;

import com.google.gson.JsonObject;
import com.justenoughagents.graph.GraphModel;
import com.justenoughagents.util.Java8Compat;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.crafting.RecipeManager;
import net.minecraftforge.eventbus.api.Event;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Public Addon Developer API for Just Enough Agents (1.16.5 Forge, Java 8).
 */
public final class JeaApi {
    public static final String API_VERSION = "1.0.0";

    private static final Object LOCK = new Object();
    private static final Map<String, JeaAddonTool> TOOLS = new LinkedHashMap<String, JeaAddonTool>();
    private static final List<JeaStorageAdapter> STORAGE_ADAPTERS = new CopyOnWriteArrayList<JeaStorageAdapter>();
    private static final Map<String, JeaContextProvider> CONTEXT_PROVIDERS = new LinkedHashMap<String, JeaContextProvider>();

    private JeaApi() {
    }

    public static void registerTool(JeaAddonTool tool) {
        if (tool == null || Java8Compat.isBlank(tool.name())) return;
        synchronized (LOCK) { TOOLS.put(tool.name().trim(), tool); }
    }

    public static boolean unregisterTool(String toolName) {
        if (Java8Compat.isBlank(toolName)) return false;
        synchronized (LOCK) { return TOOLS.remove(toolName.trim()) != null; }
    }

    public static List<JeaAddonTool> getRegisteredTools() {
        synchronized (LOCK) { return Collections.unmodifiableList(new ArrayList<JeaAddonTool>(TOOLS.values())); }
    }

    public static void registerStorageAdapter(JeaStorageAdapter adapter) {
        if (adapter != null) STORAGE_ADAPTERS.add(adapter);
    }

    public static List<JeaStorageAdapter> getRegisteredStorageAdapters() {
        return Collections.unmodifiableList(new ArrayList<JeaStorageAdapter>(STORAGE_ADAPTERS));
    }

    public static void registerContextProvider(String id, JeaContextProvider provider) {
        if (Java8Compat.isBlank(id) || provider == null) return;
        synchronized (LOCK) { CONTEXT_PROVIDERS.put(id.trim(), provider); }
    }

    public static String buildAddonContextPromptSection(Path gameDir, int maxChars) {
        List<Map.Entry<String, JeaContextProvider>> entries;
        synchronized (LOCK) {
            if (CONTEXT_PROVIDERS.isEmpty()) return "";
            entries = new ArrayList<Map.Entry<String, JeaContextProvider>>(CONTEXT_PROVIDERS.entrySet());
        }
        int budget = Math.max(256, maxChars);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, JeaContextProvider> entry : entries) {
            try {
                String text = entry.getValue().provideContext(gameDir);
                if (Java8Compat.isBlank(text)) continue;
                String block = "[" + entry.getKey() + "]\n" + text.trim() + "\n";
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

    public static void clearAllForTests() {
        synchronized (LOCK) {
            TOOLS.clear();
            CONTEXT_PROVIDERS.clear();
        }
        STORAGE_ADAPTERS.clear();
    }
}
