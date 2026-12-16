package com.justenoughagents;

import com.justenoughagents.agent.TaskTracker;
import com.justenoughagents.config.JeaApiKeyStore;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.crafting.CraftingTreeSolver;
import com.justenoughagents.crafting.RecipeData;
import com.justenoughagents.llm.LlmErrorTranslator;
import com.justenoughagents.safety.ActionExecutionMode;
import com.justenoughagents.safety.PathSandbox;
import com.justenoughagents.safety.ScriptSafetyClassifier;
import com.justenoughagents.storage.StorageAggregator;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Pure Java 8 JUnit 4 test suite for Just Enough Agents (1.12.2 Forge port).
 */
public class Jea112CoreTest {
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testActionExecutionModeThreeTiers() {
        assertFalse(ActionExecutionMode.ASK.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.SAFE));
        assertFalse(ActionExecutionMode.ASK.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.MODERATE));
        assertFalse(ActionExecutionMode.ASK.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.HIGH_RISK));

        assertTrue(ActionExecutionMode.AUTO_SAFE.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.SAFE));
        assertFalse(ActionExecutionMode.AUTO_SAFE.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.MODERATE));
        assertFalse(ActionExecutionMode.AUTO_SAFE.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.HIGH_RISK));

        assertTrue(ActionExecutionMode.TURBO.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.SAFE));
        assertTrue(ActionExecutionMode.TURBO.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.MODERATE));
        assertTrue(ActionExecutionMode.TURBO.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.HIGH_RISK));

        assertEquals(ActionExecutionMode.AUTO_SAFE, ActionExecutionMode.ASK.next());
        assertEquals(ActionExecutionMode.TURBO, ActionExecutionMode.AUTO_SAFE.next());
        assertEquals(ActionExecutionMode.ASK, ActionExecutionMode.TURBO.next());
    }

    @Test
    public void testLlmErrorTranslatorCategories() {
        assertEquals(LlmErrorTranslator.ErrorCategory.NOT_PLUGGED, LlmErrorTranslator.classify(null, null));
        assertEquals(LlmErrorTranslator.ErrorCategory.NOT_PLUGGED, LlmErrorTranslator.classify("null", null));
        assertEquals(LlmErrorTranslator.ErrorCategory.REGION_BLOCKED,
                LlmErrorTranslator.classify("User location is not supported for the API use.", null));
        assertEquals(LlmErrorTranslator.ErrorCategory.TOKEN_LIMIT,
                LlmErrorTranslator.classify("context_length_exceeded: maximum context length", null));
        assertEquals(LlmErrorTranslator.ErrorCategory.RATE_LIMIT,
                LlmErrorTranslator.classify("HTTP 429 RESOURCE_EXHAUSTED", null));
        assertEquals(LlmErrorTranslator.ErrorCategory.QUOTA,
                LlmErrorTranslator.classify("402 insufficient_quota", null));
        assertEquals(LlmErrorTranslator.ErrorCategory.AUTH,
                LlmErrorTranslator.classify("HTTP 401 invalid_api_key", null));
    }

    @Test
    public void testCraftingTreeAvoidsGregTechNeutroniumTrap() {
        final Map<String, List<RecipeData.RecipeEntry>> db = new HashMap<String, List<RecipeData.RecipeEntry>>();

        RecipeData.RecipeEntry badGregTech = new RecipeData.RecipeEntry(
                "gregtech:piston_neutronium_recycling",
                "minecraft:piston",
                1,
                RecipeData.RecipeCategory.CRAFTING,
                "Crafting",
                Arrays.asList(
                        new RecipeData.IngredientSlot(Collections.singletonList("gregtech:neutronium_ingot"), 4, "Neutronium"),
                        new RecipeData.IngredientSlot(Collections.singletonList("minecraft:cobblestone"), 4, "Cobblestone")
                )
        );
        RecipeData.RecipeEntry vanillaPiston = new RecipeData.RecipeEntry(
                "minecraft:piston",
                "minecraft:piston",
                1,
                RecipeData.RecipeCategory.CRAFTING,
                "Crafting",
                Arrays.asList(
                        new RecipeData.IngredientSlot(Collections.singletonList("minecraft:planks"), 3, "Planks"),
                        new RecipeData.IngredientSlot(Collections.singletonList("minecraft:cobblestone"), 4, "Cobblestone"),
                        new RecipeData.IngredientSlot(Collections.singletonList("minecraft:iron_ingot"), 1, "Iron Ingot"),
                        new RecipeData.IngredientSlot(Collections.singletonList("minecraft:redstone"), 1, "Redstone")
                )
        );
        db.put("minecraft:piston", Arrays.asList(badGregTech, vanillaPiston));

        RecipeData.RecipeSource source = new RecipeData.RecipeSource() {
            @Override
            public List<RecipeData.RecipeEntry> findRecipesForOutput(String itemId) {
                List<RecipeData.RecipeEntry> list = db.get(itemId);
                return list == null ? Collections.<RecipeData.RecipeEntry>emptyList() : list;
            }

            @Override
            public String resolveDisplayName(String itemId) {
                return itemId;
            }
        };

        CraftingTreeSolver solver = new CraftingTreeSolver(source);
        CraftingTreeResult result = solver.solve("minecraft:piston", 2, Collections.<String, Long>emptyMap(), null);
        assertNotNull(result);

        boolean hasNeutronium = false;
        boolean hasIron = false;
        for (CraftingTreeResult.RawMaterialLine line : result.getRawMaterials()) {
            if (line.itemId().contains("neutronium")) {
                hasNeutronium = true;
            }
            if ("minecraft:iron_ingot".equals(line.itemId())) {
                hasIron = true;
                assertEquals(2L, line.totalRequired());
            }
        }
        assertFalse("Solver must not pick GregTech Neutronium recipe for vanilla piston", hasNeutronium);
        assertTrue("Solver must pick vanilla iron recipe for piston", hasIron);
    }

    @Test
    public void testTaskTrackerAndStoragePriority() {
        TaskTracker tracker = TaskTracker.getInstance();
        tracker.clearTask();
        assertNull(tracker.getActiveTask());

        TaskTracker.TaskDocument doc = TaskTracker.fromAgentJson(
                "Build Blast Furnace",
                "[{\"item\":\"iron_ingot\",\"label\":\"Iron Ingot\",\"required\":16}]",
                "[\"Smelt iron\",\"Assemble multiblock\"]"
        );
        tracker.setActiveTask(doc);
        assertNotNull(tracker.getActiveTask());
        assertEquals(2, tracker.getActiveTask().steps().size());
        assertTrue(tracker.markStepDone(1, true));
        assertTrue(tracker.getActiveTask().steps().get(0).done());
        assertFalse(tracker.getActiveTask().steps().get(1).done());

        Map<String, Long> totals = new HashMap<String, Long>();
        totals.put("minecraft:iron_ingot", 20L);
        Map<String, Long> sources = new LinkedHashMap<String, Long>();
        sources.put("Nearby Containers", 12L);
        sources.put("AE2 Storage", 8L);
        Map<String, Map<String, Long>> breakdown = new HashMap<String, Map<String, Long>>();
        breakdown.put("minecraft:iron_ingot", sources);

        StorageAggregator.StorageSnapshot snap = new StorageAggregator.StorageSnapshot(
                totals, breakdown, Arrays.asList("AE2 Storage", "Nearby Containers"));
        List<TaskTracker.MaterialProgress> progress = TaskTracker.evaluateProgress(tracker.getActiveTask(), snap);
        assertEquals(1, progress.size());
        assertTrue(progress.get(0).isComplete());
        assertEquals("AE2", progress.get(0).primarySourceBadge());
        assertEquals("AE2 Storage", progress.get(0).sourceBreakdown().keySet().iterator().next());

        tracker.clearTask();
        assertNull(tracker.getActiveTask());
    }

    @Test
    public void testPathSandboxBlocksTraversalAndProtectedFolders() throws Exception {
        Path root = tempFolder.newFolder("sandbox").toPath();
        try {
            PathSandbox.resolveSafePath(root, "../evil.lua", ".lua");
            fail("Expected SecurityException for traversal");
        } catch (SecurityException expected) {
            // ok
        }
        try {
            PathSandbox.resolveSafePath(root, "region/r.0.0.mca", ".lua");
            fail("Expected SecurityException for protected world segment");
        } catch (SecurityException expected) {
            // ok
        }
        Path written = PathSandbox.writeSafelyWithBackup(root, "farm/harvest", ".lua", "print('hi')");
        assertTrue(written.toString().endsWith("harvest.lua"));
    }

    @Test
    public void testApiKeyStoreFilenameIsolation() {
        assertEquals("jeaApi_PRIVITE_DO_NOT_SHARE", JeaApiKeyStore.FILE_NAME);
    }

    @Test
    public void testGregTechMetaItemKeyParsingAndToolHandling() {
        com.justenoughagents.compat.GregTechMetaItemSupport.ParsedItemKey p1 =
                com.justenoughagents.compat.GregTechMetaItemSupport.parseItemKey("gregtech:meta_item_1@127");
        assertEquals("gregtech:meta_item_1", p1.registryName());
        assertEquals(127, p1.meta());
        assertTrue(p1.hasExplicitMeta());

        com.justenoughagents.compat.GregTechMetaItemSupport.ParsedItemKey p2 =
                com.justenoughagents.compat.GregTechMetaItemSupport.parseItemKey("gregtech:meta_plate:324");
        assertEquals("gregtech:meta_plate", p2.registryName());
        assertEquals(324, p2.meta());
        assertTrue(p2.hasExplicitMeta());

        assertTrue(com.justenoughagents.compat.GregTechMetaItemSupport.isGregTechCraftingTool("gregtech:meta_tool@12"));

        // Verify MetaItems with different metadata do not collide in CraftingTreeSolver
        final Map<String, List<RecipeData.RecipeEntry>> db = new HashMap<String, List<RecipeData.RecipeEntry>>();
        db.put("gregtech:meta_item_1@127", Collections.singletonList(new RecipeData.RecipeEntry(
                "gregtech:lv_motor", "gregtech:meta_item_1@127", 1,
                RecipeData.RecipeCategory.CRAFTING, "GT assembler",
                Arrays.asList(
                        new RecipeData.IngredientSlot(Collections.singletonList("gregtech:meta_item_1@128"), 2, "Cable"),
                        new RecipeData.IngredientSlot(Collections.singletonList("gregtech:meta_tool@12"), 1, "GT Wrench")
                )
        )));
        RecipeData.RecipeSource src = new RecipeData.RecipeSource() {
            @Override public List<RecipeData.RecipeEntry> findRecipesForOutput(String id) {
                List<RecipeData.RecipeEntry> l = db.get(id);
                return l == null ? Collections.<RecipeData.RecipeEntry>emptyList() : l;
            }
            @Override public String resolveDisplayName(String id) { return id; }
        };
        CraftingTreeSolver solver = new CraftingTreeSolver(src);
        CraftingTreeResult res = solver.solve("gregtech:meta_item_1@127", 1, Collections.<String, Long>emptyMap(), null);
        boolean foundCable = false;
        boolean foundTool = false;
        for (CraftingTreeResult.RawMaterialLine line : res.getRawMaterials()) {
            if ("gregtech:meta_item_1@128".equals(line.itemId())) foundCable = true;
            if ("gregtech:meta_tool@12".equals(line.itemId())) foundTool = true;
        }
        assertTrue("Distinct MetaItem @128 must be resolved without colliding with @127", foundCable);
        assertTrue("GT MetaTool must be preserved as a leaf tool", foundTool);
    }

    @Test
    public void testMultiblockCoreDetectionForGregTechMachineId() {
        com.justenoughagents.agent.TargetInspector.TargetInfo ebf =
                new com.justenoughagents.agent.TargetInspector.TargetInfo(
                        false, "gregtech:machine@1000", "Electric Blast Furnace", "gregtech",
                        null, Collections.<String>emptyList(),
                        "GT MetaTileEntity: gregtech:electric_blast_furnace [Multiblock INCOMPLETE] | Tier=LV",
                        null
                );
        assertTrue("GregTech EBF with machine@1000 must be detected as a multiblock core",
                com.justenoughagents.agent.TargetInspector.isLikelyMultiblockCore(ebf));
    }

    @Test
    public void testBetterQuestingReader() throws Exception {
        Path gameDir = tempFolder.newFolder("mc_bq").toPath();
        Path bqDir = gameDir.resolve("config").resolve("betterquesting");
        java.nio.file.Files.createDirectories(bqDir);
        String sampleJson = "{\n"
                + "  \"questDatabase:9\": {\n"
                + "    \"0:10\": {\n"
                + "      \"questID:3\": 42,\n"
                + "      \"properties:10\": {\n"
                + "        \"betterquesting:10\": {\n"
                + "          \"name:8\": \"§aElectric Blast Furnace\",\n"
                + "          \"desc:8\": \"Build an EBF with Cupronickel Coils to smelt Aluminium.\"\n"
                + "        }\n"
                + "      },\n"
                + "      \"tasks:9\": {\n"
                + "        \"0:10\": {\n"
                + "          \"requiredItems:9\": {\n"
                + "            \"0:10\": { \"id:8\": \"gregtech:machine\", \"Damage:2\": 1000, \"Count:3\": 1 }\n"
                + "          }\n"
                + "        }\n"
                + "      }\n"
                + "    }\n"
                + "  }\n"
                + "}";
        java.nio.file.Files.write(bqDir.resolve("DefaultQuests.json"), sampleJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String res = com.justenoughagents.agent.QuestBookReader.searchQuests(gameDir, "blast furnace", 10);
        assertTrue(res.contains("Electric Blast Furnace"));
        assertTrue(res.contains("gregtech:machine@1000"));
        assertTrue(res.contains("Cupronickel Coils"));
    }

    @Test
    public void testModpack112WorldgenAndScriptReader() throws Exception {
        Path gameDir = tempFolder.newFolder("mc_gt_pack").toPath();
        Path gtVeinDir = gameDir.resolve("config").resolve("gregtech").resolve("worldgen").resolve("vein").resolve("overworld");
        java.nio.file.Files.createDirectories(gtVeinDir);
        java.nio.file.Files.write(gtVeinDir.resolve("copper_vein.json"),
                "{\"name\":\"tetrahedrite_vein\",\"min_height\":80,\"max_height\":120,\"primary\":\"chalcopyrite\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String wg = com.justenoughagents.agent.Modpack112Inspector.inspectWorldgen(gameDir, "tetrahedrite", 10);
        assertTrue(wg.contains("GT Worldgen"));
        assertTrue(wg.contains("copper_vein.json"));

        Path scriptsDir = gameDir.resolve("scripts");
        java.nio.file.Files.createDirectories(scriptsDir);
        java.nio.file.Files.write(scriptsDir.resolve("gt.zs"),
                "recipes.addShaped(<gregtech:meta_item_1:127>, []);\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String readOk = com.justenoughagents.agent.Modpack112Inspector.readModpackScript(gameDir, "scripts/gt.zs", 1, 20);
        assertTrue(readOk.contains("gregtech:meta_item_1:127"));
        String readBlocked = com.justenoughagents.agent.Modpack112Inspector.readModpackScript(gameDir, "../jeaApi_PRIVITE_DO_NOT_SHARE", 1, 20);
        assertTrue(readBlocked.contains("Blocked"));
    }
}
