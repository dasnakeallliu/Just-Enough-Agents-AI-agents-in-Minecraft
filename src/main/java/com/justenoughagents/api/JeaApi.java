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
 * Public entry point for Just Enough Agents (JEA) addon developers.
 *
 * <p>Addons can either listen to {@link JeaRegisterEvent} on {@code MinecraftForge.EVENT_BUS}
 * or call the static registration methods here during {@code FMLCommonSetupEvent}.</p>
 */
public final class JeaApi {
    public static final String API_VERSION = "1.0.0";

    private static final Object LOCK = new Object();
    private static final Map<String, JeaAddonTool> TOOLS = new LinkedHashMap<>();
    private static final List<JeaStorageAdapter> STORAGE_ADAPTERS = new CopyOnWriteArrayList<>();
    private static final Map<String, JeaContextProvider> CONTEXT_PROVIDERS = new LinkedHashMap<>();

    private JeaApi() {
    }

    public static void registerTool(JeaAddonTool tool) {
        if (tool == null || tool.name() == null || tool.name().isBlank()) {
            return;
        }
        synchronized (LOCK) {
            TOOLS.put(tool.name().trim(), tool);
        }
    }

    public static boolean unregisterTool(String toolName) {
        if (toolName == null || toolName.isBlank()) {
            return false;
        }
        synchronized (LOCK) {
            return TOOLS.remove(toolName.trim()) != null;
        }
    }

    public static List<JeaAddonTool> getRegisteredTools() {
        synchronized (LOCK) {
            return Collections.unmodifiableList(new ArrayList<>(TOOLS.values()));
        }
    }

    public static void registerStorageAdapter(JeaStorageAdapter adapter) {
        if (adapter == null) {
            return;
        }
        STORAGE_ADAPTERS.add(adapter);
    }

    public static List<JeaStorageAdapter> getRegisteredStorageAdapters() {
        return Collections.unmodifiableList(new ArrayList<>(STORAGE_ADAPTERS));
    }

    public static void registerContextProvider(String id, JeaContextProvider provider) {
        if (id == null || id.isBlank() || provider == null) {
            return;
        }
        synchronized (LOCK) {
            CONTEXT_PROVIDERS.put(id.trim(), provider);
        }
    }

    public static boolean unregisterContextProvider(String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        synchronized (LOCK) {
            return CONTEXT_PROVIDERS.remove(id.trim()) != null;
        }
    }

    /**
     * Collects dynamic system prompt sections from all registered addon context providers.
     */
    public static String buildAddonContextPromptSection(Path gameDir, int maxChars) {
        List<Map.Entry<String, JeaContextProvider>> entries;
        synchronized (LOCK) {
            if (CONTEXT_PROVIDERS.isEmpty()) {
                return "";
            }
            entries = new ArrayList<>(CONTEXT_PROVIDERS.entrySet());
        }

        int budget = Math.max(256, maxChars);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, JeaContextProvider> entry : entries) {
            try {
                String text = entry.getValue().provideContext(gameDir);
                if (text == null || text.isBlank()) {
                    continue;
                }
                String block = "[" + entry.getKey() + "]\n" + text.trim() + "\n";
                if (sb.length() + block.length() > budget) {
                    int remaining = budget - sb.length();
                    if (remaining > 32) {
                        sb.append(block, 0, remaining - 3).append("...");
                    }
                    break;
                }
                sb.append(block);
            } catch (Throwable ignored) {
                // Never allow a third-party addon context provider to break JEA agent calls.
            }
        }
        if (sb.isEmpty()) {
            return "";
        }
        return "\n\n=== Addon Context ===\n" + sb.toString().trim();
    }

    /**
     * Programmatically pushes an interactive visual graph into JEA's Graph tab.
     *
     * @param title     Graph title
     * @param nodesJson JSON array: [{"id":"n1","label":"...","subtitle":"...","category":"goal|step|machine|resource|done|warning|missing"}]
     * @param edgesJson JSON array: [{"from":"n1","to":"n2","label":"..."}]
     * @return true if the graph parsed cleanly and was added
     */
    public static boolean pushVisualGraph(String title, String nodesJson, String edgesJson) {
        try {
            GraphModel.GraphDocument doc = GraphModel.fromAgentJson(title, nodesJson, edgesJson);
            if (doc.nodes().isEmpty()) {
                return false;
            }
            GraphModel.GraphStore.getInstance().addGraph(doc);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Clears all registered addon hooks (intended for unit tests).
     */
    public static void clearAllForTests() {
        synchronized (LOCK) {
            TOOLS.clear();
            CONTEXT_PROVIDERS.clear();
        }
        STORAGE_ADAPTERS.clear();
    }
}
