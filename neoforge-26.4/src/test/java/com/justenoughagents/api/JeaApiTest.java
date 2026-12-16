package com.justenoughagents.api;

import com.google.gson.JsonObject;
import com.justenoughagents.agent.AgentTool;
import com.justenoughagents.agent.JeaToolRegistry;
import com.justenoughagents.graph.GraphModel;
import net.minecraft.world.entity.player.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class JeaApiTest {

    @AfterEach
    void cleanup() {
        JeaApi.clearAllForTests();
    }

    @Test
    void registersAndExecutesCustomAddonToolViaJeaRegisterEvent() {
        JeaRegisterEvent event = new JeaRegisterEvent();
        event.registerTool(new JeaAddonTool() {
            @Override
            public String name() {
                return "testaddon_echo";
            }

            @Override
            public String description() {
                return "Echoes input text for testing";
            }

            @Override
            public List<JeaToolParameter> parameters() {
                return List.of(new JeaToolParameter("msg", "string", "Message to echo", true));
            }

            @Override
            public String execute(JsonObject args, JeaToolContext context) {
                return "ECHO:" + args.get("msg").getAsString() + "|fairPlay=" + context.fairPlayRestricted();
            }
        });

        List<AgentTool> allTools = JeaToolRegistry.buildDefaultTools(() -> null, () -> null, () -> null, () -> null, 16, 20);
        AgentTool found = allTools.stream()
                .filter(t -> "testaddon_echo".equals(t.definition().name()))
                .findFirst()
                .orElse(null);
        assertNotNull(found, "Addon tool should be included in JeaToolRegistry");

        JsonObject args = new JsonObject();
        args.addProperty("msg", "hello_jea");
        assertEquals("ECHO:hello_jea|fairPlay=false", found.execute(args));

        assertTrue(JeaApi.unregisterTool("testaddon_echo"));
        assertTrue(JeaApi.getRegisteredTools().isEmpty());
    }

    @Test
    void buildsBoundedContextPromptSectionAndRegistersStorageAndGraphs(@TempDir Path tempDir) {
        JeaRegisterEvent event = new JeaRegisterEvent();
        event.registerContextProvider("test_pack", dir -> "Custom rule: always smelt raw copper in a Foundry.");
        event.registerContextProvider("broken_addon", dir -> {
            throw new RuntimeException("boom");
        });
        event.registerStorageAdapter(new JeaStorageAdapter() {
            @Override
            public String getSourceName() {
                return "Test Vault";
            }

            @Override
            public Map<String, Long> queryItems(Player player, int scanRadius) {
                return Map.of("minecraft:diamond", 42L);
            }
        });

        String promptSection = JeaApi.buildAddonContextPromptSection(tempDir, 2000);
        assertTrue(promptSection.contains("=== Addon Context ==="));
        assertTrue(promptSection.contains("[test_pack]"));
        assertTrue(promptSection.contains("always smelt raw copper in a Foundry"));
        assertEquals(1, JeaApi.getRegisteredStorageAdapters().size());

        boolean pushed = JeaApi.pushVisualGraph(
                "Addon Graph",
                "[{\"id\":\"a\",\"label\":\"Raw Copper\",\"category\":\"resource\"},{\"id\":\"b\",\"label\":\"Copper Ingot\",\"category\":\"goal\"}]",
                "[{\"from\":\"a\",\"to\":\"b\",\"label\":\"smelt\"}]"
        );
        assertTrue(pushed);
        assertNotNull(GraphModel.GraphStore.getInstance().getActive());
    }
}
