package com.justenoughagents.agent;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class LootTableInspectorTest {

    @Test
    void summarizesMobLootTableWithWeightsLootingAndConditions() {
        String raw = """
                {
                  "type": "minecraft:entity",
                  "pools": [
                    {
                      "rolls": 1,
                      "entries": [
                        {
                          "type": "minecraft:item",
                          "name": "minecraft:coal",
                          "functions": [
                            { "function": "minecraft:set_count", "count": { "min": -1, "max": 1 } },
                            { "function": "minecraft:looting_enchant", "count": { "min": 0, "max": 1 } }
                          ]
                        }
                      ]
                    },
                    {
                      "rolls": 1,
                      "conditions": [
                        { "condition": "minecraft:killed_by_player" },
                        { "condition": "minecraft:random_chance_with_looting", "chance": 0.025, "looting_multiplier": 0.01 }
                      ],
                      "entries": [
                        { "type": "minecraft:item", "name": "minecraft:wither_skeleton_skull" }
                      ]
                    }
                  ]
                }
                """;
        JsonObject json = JsonParser.parseString(raw).getAsJsonObject();

        Set<String> drops = LootTableInspector.extractDroppedItemIds(json);
        assertTrue(drops.contains("minecraft:coal"));
        assertTrue(drops.contains("minecraft:wither_skeleton_skull"));

        String summary = LootTableInspector.summarizeLootTableJson("minecraft:entities/wither_skeleton", json);
        assertTrue(summary.contains("minecraft:entities/wither_skeleton [entity]"));
        assertTrue(summary.contains("minecraft:coal [count=-1..1, looting+0..1]"));
        assertTrue(summary.contains("killed_by_player"));
        assertTrue(summary.contains("chance=0.025+looting*0.01"));
        assertTrue(summary.contains("minecraft:wither_skeleton_skull"));
    }

    @Test
    void scansLocalDatapackLootTablesAndKubeJsLootScripts(@TempDir Path tempGameDir) throws Exception {
        Path lootFile = tempGameDir.resolve("kubejs/data/mypack/loot_tables/chests/custom_vault.json");
        Files.createDirectories(lootFile.getParent());
        Files.writeString(lootFile, """
                {
                  "type": "minecraft:chest",
                  "pools": [
                    {
                      "rolls": { "min": 2, "max": 4 },
                      "entries": [
                        { "type": "minecraft:item", "name": "minecraft:netherite_scrap", "weight": 2 },
                        { "type": "minecraft:item", "name": "minecraft:diamond", "weight": 8 }
                      ]
                    }
                  ]
                }
                """, StandardCharsets.UTF_8);

        Path kubeScript = tempGameDir.resolve("kubejs/server_scripts/custom_loot.js");
        Files.createDirectories(kubeScript.getParent());
        Files.writeString(kubeScript, """
                LootJS.modifiers((event) => {
                  event.addEntityLootModifier("minecraft:blaze").addLoot("minecraft:netherite_scrap");
                });
                """, StandardCharsets.UTF_8);

        String result = LootTableInspector.inspectLootTables(null, tempGameDir, "netherite_scrap", "item", 10);
        assertTrue(result.contains("chests/custom_vault"));
        assertTrue(result.contains("minecraft:netherite_scrap (w=2, 20.0%)"));
        assertTrue(result.contains("KubeJS / LootJS Loot Modifiers"));
        assertTrue(result.contains("custom_loot.js"));
    }
}
