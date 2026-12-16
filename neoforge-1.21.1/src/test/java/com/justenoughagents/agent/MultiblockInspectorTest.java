package com.justenoughagents.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class MultiblockInspectorTest {

    @Test
    void inspectsKubeJsGtceuCustomMultiblockAndPatchouliJson(@TempDir Path tempGameDir) throws Exception {
        // 1. KubeJS GTCEu custom multiblock script
        Path kubeScript = tempGameDir.resolve("kubejs/startup_scripts/mega_smelter.js");
        Files.createDirectories(kubeScript.getParent());
        Files.writeString(kubeScript, """
                GTCEuStartupEvents.registry('gtceu:machine', event => {
                  event.create('mega_alloy_smelter', 'multiblock')
                    .pattern(definition => FactoryBlockPattern.start()
                      .aisle('CCC', 'CGC', 'CCC')
                      .aisle('CCC', 'G G', 'CCC')
                      .aisle('CCC', 'CKC', 'CCC')
                      .where('K', Predicates.controller(Predicates.blocks(definition.get())))
                      .where('C', Predicates.blocks('gtceu:heatproof_machine_casing'))
                      .where('G', Predicates.blocks('gtceu:tempered_glass'))
                      .build())
                });
                """, StandardCharsets.UTF_8);

        // 2. Patchouli / Custom Machinery multiblock JSON
        Path jsonFile = tempGameDir.resolve("kubejs/data/mypack/patchouli_books/guide/en_us/entries/altar_multiblock.json");
        Files.createDirectories(jsonFile.getParent());
        Files.writeString(jsonFile, """
                {
                  "name": "Starlight Altar",
                  "pages": [
                    {
                      "type": "patchouli:multiblock",
                      "multiblock": {
                        "mapping": {
                          "0": "minecraft:gold_block",
                          "S": "minecraft:stone_bricks"
                        },
                        "pattern": [
                          ["SSS", "S0S", "SSS"],
                          ["   ", " 0 ", "   "]
                        ]
                      }
                    }
                  ]
                }
                """, StandardCharsets.UTF_8);

        String gtResult = MultiblockInspector.inspectMultiblocks(tempGameDir, "mega_alloy_smelter", 6);
        assertTrue(gtResult.contains("KubeJS Custom Multiblock Scripts"));
        assertTrue(gtResult.contains("FactoryBlockPattern.start()"));
        assertTrue(gtResult.contains("gtceu:heatproof_machine_casing"));

        String jsonResult = MultiblockInspector.inspectMultiblocks(tempGameDir, "starlight", 6);
        assertTrue(jsonResult.contains("Starlight Altar"));
        assertTrue(jsonResult.contains("'S' = minecraft:stone_bricks"));
        assertTrue(jsonResult.contains("8x minecraft:stone_bricks"));
        assertTrue(jsonResult.contains("2x minecraft:gold_block"));
    }
}
