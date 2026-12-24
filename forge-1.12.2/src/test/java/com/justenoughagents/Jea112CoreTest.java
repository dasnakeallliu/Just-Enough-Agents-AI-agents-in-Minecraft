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

    @Test
    public void testMarkdownEmojiAndInlineItemTokenization() {
        // Emoji conversion + zero remaining astral surrogates
        String sanitized = com.justenoughagents.client.gui.MarkdownRichText.sanitizeEmojis(
                "\u2705 Ready \uD83D\uDD25 \uD83E\uDDE0 \uD83D\uDCE6 \uD83E\uDD84");
        assertTrue(sanitized.contains("[OK]"));
        assertTrue(sanitized.contains("[Think]"));
        assertTrue(sanitized.contains("[Box]"));
        for (int i = 0; i < sanitized.length(); i++) {
            assertFalse("No UTF-16 surrogates should remain", Character.isSurrogate(sanitized.charAt(i)));
        }

        // Markdown formatting
        String heading = com.justenoughagents.client.gui.MarkdownRichText.formatMarkdownLine("# Crafting Plan");
        assertTrue(heading.contains("\u00A7b\u00A7l"));
        assertTrue(heading.contains("Crafting Plan"));

        String bullet = com.justenoughagents.client.gui.MarkdownRichText.formatMarkdownLine("- Craft **2x** `minecraft:piston` *now*");
        assertTrue(bullet.contains("\u00A77-\u00A7r "));
        assertTrue(bullet.contains("\u00A7f\u00A7l2x"));
        assertTrue(bullet.contains("\u00A7bminecraft:piston"));
        assertTrue(bullet.contains("\u00A7e\u00A7onow"));

        // Inline item tokenization including GregTech MetaItem @meta and ignoring URLs
        List<com.justenoughagents.client.gui.MarkdownRichText.Segment> segs =
                com.justenoughagents.client.gui.MarkdownRichText.tokenizeInlineItems(
                        "Use minecraft:piston and gregtech:meta_item_1@127 (see https://example.com)");
        boolean foundPiston = false;
        boolean foundGt = false;
        boolean foundUrlAsItem = false;
        for (com.justenoughagents.client.gui.MarkdownRichText.Segment seg : segs) {
            if (seg.isItemRef() && "minecraft:piston".equals(seg.itemId())) foundPiston = true;
            if (seg.isItemRef() && "gregtech:meta_item_1@127".equals(seg.itemId())) foundGt = true;
            if (seg.isItemRef() && seg.itemId().startsWith("https:")) foundUrlAsItem = true;
        }
        assertTrue("Must detect minecraft:piston", foundPiston);
        assertTrue("Must detect gregtech:meta_item_1@127", foundGt);
        assertFalse("Must not treat https URL as item ID", foundUrlAsItem);

        // Verify backticked `minecraft:piston`, bold **minecraft:piston**, and [item:...] tags tokenize cleanly without swallowing § codes
        String formattedMixed = com.justenoughagents.client.gui.MarkdownRichText.formatMarkdownLine(
                "Need `minecraft:piston`, **minecraft:iron_ingot**, [item:minecraft:diamond], and [item:gregtech:meta_item_1@127]");
        List<com.justenoughagents.client.gui.MarkdownRichText.Segment> mixedSegs =
                com.justenoughagents.client.gui.MarkdownRichText.tokenizeInlineItems(formattedMixed);
        java.util.Set<String> foundIds = new java.util.HashSet<String>();
        for (com.justenoughagents.client.gui.MarkdownRichText.Segment seg : mixedSegs) {
            if (seg.isItemRef()) {
                foundIds.add(seg.itemId());
            }
        }
        assertTrue("Backticked minecraft:piston must not swallow §b", foundIds.contains("minecraft:piston"));
        assertTrue("Bold minecraft:iron_ingot must not swallow §l", foundIds.contains("minecraft:iron_ingot"));
        assertTrue("[item:minecraft:diamond] must be recognized", foundIds.contains("minecraft:diamond"));
        assertTrue("[item:gregtech:meta_item_1@127] must be recognized", foundIds.contains("gregtech:meta_item_1@127"));
        assertFalse("Must never produce bminecraft:piston", foundIds.contains("bminecraft:piston"));
        assertFalse("Must never produce lminecraft:iron_ingot", foundIds.contains("lminecraft:iron_ingot"));

        // Verify resolved inline item display hides raw tags/IDs and leaves unresolved text untouched
        com.justenoughagents.client.gui.MarkdownRichText.ItemDisplayResolver resolver =
                new com.justenoughagents.client.gui.MarkdownRichText.ItemDisplayResolver() {
                    @Override
                    public String resolveDisplayName(String itemId) {
                        if ("minecraft:piston".equals(itemId)) return "Piston";
                        if ("minecraft:iron_ingot".equals(itemId)) return "Iron Ingot";
                        if ("minecraft:diamond".equals(itemId)) return "Diamond";
                        if ("gregtech:meta_item_1@127".equals(itemId)) return "LV Electric Motor";
                        return null;
                    }
                };
        String mixedWithUnknown = com.justenoughagents.client.gui.MarkdownRichText.formatMarkdownLine(
                "Use `minecraft:piston`, **minecraft:iron_ingot**, [item:minecraft:diamond], [item:gregtech:meta_item_1@127], [item:fake:missing], and fake:nope");
        List<com.justenoughagents.client.gui.MarkdownRichText.ResolvedSegment> resolved =
                com.justenoughagents.client.gui.MarkdownRichText.resolveSegments(mixedWithUnknown, resolver);
        StringBuilder rendered = new StringBuilder();
        int resolvedCount = 0;
        for (com.justenoughagents.client.gui.MarkdownRichText.ResolvedSegment rs : resolved) {
            if (rs.isResolvedItem()) {
                resolvedCount++;
                rendered.append("[ICON]").append(rs.text());
            } else {
                rendered.append(rs.text());
            }
        }
        String renderedStr = rendered.toString();
        assertEquals("All 4 real item mentions must resolve", 4, resolvedCount);
        assertTrue(renderedStr.contains("[ICON]Piston"));
        assertTrue(renderedStr.contains("[ICON]Iron Ingot"));
        assertTrue(renderedStr.contains("[ICON]Diamond"));
        assertTrue(renderedStr.contains("[ICON]LV Electric Motor"));
        assertFalse("Raw [item:minecraft:diamond] tag must be hidden", renderedStr.contains("[item:minecraft:diamond]"));
        assertFalse("Raw minecraft:piston ID must be hidden", renderedStr.contains("minecraft:piston"));
        assertFalse("Raw gregtech:meta_item_1@127 tag must be hidden", renderedStr.contains("gregtech:meta_item_1@127"));
        assertTrue("Unresolved [item:fake:missing] must remain untouched", renderedStr.contains("[item:fake:missing]"));
        assertTrue("Unresolved bare fake:nope must remain untouched", renderedStr.contains("fake:nope"));

        // Verify line wrapping measures using iconAdvance + displayName width (not raw tag length)
        com.justenoughagents.client.gui.MarkdownRichText.TextWidthMeasurer fixed6px =
                new com.justenoughagents.client.gui.MarkdownRichText.TextWidthMeasurer() {
                    @Override
                    public int getStringWidth(String text) {
                        int count = 0;
                        for (int i = 0; i < text.length(); i++) {
                            if (text.charAt(i) == '\u00A7' && i + 1 < text.length()) {
                                i++;
                                continue;
                            }
                            count++;
                        }
                        return count * 6;
                    }
                };
        // Raw tag "[item:gregtech:meta_item_1@127]" is 31 chars (186px), but icon(11) + "LV Electric Motor"(17*6=102) = 113px -> fits in 140px!
        List<String> wrappedShort = com.justenoughagents.client.gui.MarkdownRichText.wrapLine(
                "Get [item:gregtech:meta_item_1@127]", 140, 11, fixed6px, resolver);
        assertEquals("Should fit on 1 line based on icon + displayName width (24 + 113 = 137 <= 140)", 1, wrappedShort.size());

        // With maxWidth = 120, "Get " (24px) + 113px = 137px > 120px -> wraps cleanly before the item token
        List<String> wrappedSplit = com.justenoughagents.client.gui.MarkdownRichText.wrapLine(
                "Get [item:gregtech:meta_item_1@127]", 120, 11, fixed6px, resolver);
        assertEquals("Should wrap onto 2 lines when icon + displayName exceeds maxWidth", 2, wrappedSplit.size());
        assertEquals("[item:gregtech:meta_item_1@127]", wrappedSplit.get(1));
    }

    @Test
    public void testMobAndEntityTagHidingPreservesInlineItems() {
        com.justenoughagents.client.gui.MarkdownRichText.ItemDisplayResolver itemResolver =
                new com.justenoughagents.client.gui.MarkdownRichText.ItemDisplayResolver() {
                    @Override
                    public String resolveDisplayName(String itemId) {
                        if ("minecraft:diamond_sword".equals(itemId)) return "Diamond Sword";
                        if ("minecraft:piston".equals(itemId)) return "Piston";
                        return null;
                    }
                };
        com.justenoughagents.client.gui.MarkdownRichText.EntityDisplayResolver entityResolver =
                new com.justenoughagents.client.gui.MarkdownRichText.EntityDisplayResolver() {
                    @Override
                    public String resolveEntityDisplayName(String entityId) {
                        if ("minecraft:zombie".equals(entityId)) return "Zombie";
                        if ("minecraft:creeper".equals(entityId)) return "Creeper";
                        if ("minecraft:skeleton".equals(entityId)) return "Skeleton";
                        return null;
                    }
                };

        String formatted = com.justenoughagents.client.gui.MarkdownRichText.formatMarkdownLine(
                "Fight [mob:minecraft:zombie], [entity:minecraft:creeper], `minecraft:skeleton`, "
                        + "**minecraft:creeper**, [mob:twilightforest:ur_ghast] with [item:minecraft:diamond_sword] "
                        + "and `minecraft:piston` (ignore fake:not_a_mob)");

        List<com.justenoughagents.client.gui.MarkdownRichText.ResolvedSegment> resolved =
                com.justenoughagents.client.gui.MarkdownRichText.resolveSegments(formatted, itemResolver, entityResolver);

        StringBuilder rendered = new StringBuilder();
        int itemCount = 0;
        int entityCount = 0;
        for (com.justenoughagents.client.gui.MarkdownRichText.ResolvedSegment rs : resolved) {
            if (rs.isResolvedItem()) {
                itemCount++;
                rendered.append("[ICON]").append(rs.text());
            } else if (rs.isResolvedEntity()) {
                entityCount++;
                rendered.append(rs.text());
            } else {
                rendered.append(rs.text());
            }
        }
        String out = rendered.toString();

        assertEquals("Both item mentions must still resolve with icons", 2, itemCount);
        assertEquals("All 5 mob/entity mentions must resolve without item icons", 5, entityCount);
        assertTrue(out.contains("Zombie"));
        assertTrue(out.contains("Creeper"));
        assertTrue(out.contains("Skeleton"));
        assertTrue("Fallback Title Case must work for [mob:twilightforest:ur_ghast]", out.contains("Ur Ghast"));
        assertTrue("Inline item icon must still render for Diamond Sword", out.contains("[ICON]Diamond Sword"));
        assertTrue("Inline item icon must still render for Piston", out.contains("[ICON]Piston"));

        // Raw mob/entity tags and IDs must be hidden
        assertFalse(out.contains("[mob:minecraft:zombie]"));
        assertFalse(out.contains("[entity:minecraft:creeper]"));
        assertFalse(out.contains("[mob:twilightforest:ur_ghast]"));
        assertFalse(out.contains("minecraft:zombie"));
        assertFalse(out.contains("minecraft:creeper"));
        assertFalse(out.contains("minecraft:skeleton"));
        // Unresolved non-entity strings remain untouched
        assertTrue("Unresolved non-entity string must remain untouched", out.contains("fake:not_a_mob"));

        // Verify line wrapping uses mob display name width (not raw tag length)
        com.justenoughagents.client.gui.MarkdownRichText.TextWidthMeasurer fixed6px =
                new com.justenoughagents.client.gui.MarkdownRichText.TextWidthMeasurer() {
                    @Override
                    public int getStringWidth(String text) {
                        int count = 0;
                        for (int i = 0; i < text.length(); i++) {
                            if (text.charAt(i) == '\u00A7' && i + 1 < text.length()) {
                                i++;
                                continue;
                            }
                            count++;
                        }
                        return count * 6;
                    }
                };
        // "Hit " (24px) + "Zombie" (36px) = 60px <= 80px, whereas raw "[mob:minecraft:zombie]" is 132px
        List<String> wrappedMob = com.justenoughagents.client.gui.MarkdownRichText.wrapLine(
                "Hit [mob:minecraft:zombie]", 80, 11, fixed6px, itemResolver, entityResolver);
        assertEquals("Should fit on 1 line using mob display name width (60 <= 80)", 1, wrappedMob.size());

        // TargetInspector entity short sight summary hides raw entity ID
        com.justenoughagents.agent.TargetInspector.TargetInfo mobTarget =
                new com.justenoughagents.agent.TargetInspector.TargetInfo(
                        true, "minecraft:zombie", "Zombie", "minecraft",
                        null, Collections.<String>emptyList(), "", null);
        assertEquals("Zombie", mobTarget.toShortSightSummary());
    }

    @Test
    public void testThinkingCaptureAcrossAllLlmClients() throws Exception {
        // 1. OpenAI / DeepSeek / Grok / Kimi reasoning_content
        com.justenoughagents.llm.OpenAiCompatibleClient oai = new com.justenoughagents.llm.OpenAiCompatibleClient();
        String oaiJson = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"Use 4 iron.\",\"reasoning_content\":\"Checking recipe first.\"}}]}";
        com.justenoughagents.llm.LlmModels.LlmResponse oaiResp = oai.parseResponseBody(oaiJson);
        assertEquals("Use 4 iron.", oaiResp.text());
        assertEquals("Checking recipe first.", oaiResp.thinking());
        assertTrue(oaiResp.hasThinking());

        // 1b. <think>...</think> fallback
        String thinkTagJson = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"<think>Step A</think>Final answer\"}}]}";
        com.justenoughagents.llm.LlmModels.LlmResponse tagResp = oai.parseResponseBody(thinkTagJson);
        assertEquals("Final answer", tagResp.text());
        assertEquals("Step A", tagResp.thinking());

        // 2. Gemini thought parts
        com.justenoughagents.llm.GeminiClient gem = new com.justenoughagents.llm.GeminiClient();
        String gemJson = "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"Thinking about GT coils\",\"thought\":true},{\"text\":\"Use Cupronickel Coils.\"}]}}]}";
        com.justenoughagents.llm.LlmModels.LlmResponse gemResp = gem.parseResponseBody(gemJson);
        assertEquals("Use Cupronickel Coils.", gemResp.text());
        assertEquals("Thinking about GT coils", gemResp.thinking());

        // 3. Anthropic thinking blocks
        com.justenoughagents.llm.AnthropicClient ant = new com.justenoughagents.llm.AnthropicClient();
        String antJson = "{\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"thinking\",\"thinking\":\"Analyzing AE2 channels\"},{\"type\":\"text\",\"text\":\"Add a Dense Cable.\"}]}";
        com.justenoughagents.llm.LlmModels.LlmResponse antResp = ant.parseResponseBody(antJson);
        assertEquals("Add a Dense Cable.", antResp.text());
        assertEquals("Analyzing AE2 channels", antResp.thinking());
    }

    @Test
    public void testStockSummaryBoundsAndToolRegistryDeduplication() {
        Map<String, Long> totals = new HashMap<String, Long>();
        Map<String, Map<String, Long>> byItem = new HashMap<String, Map<String, Long>>();
        for (int i = 1; i <= 75; i++) {
            String id = "minecraft:item_" + i;
            totals.put(id, (long) (i * 10));
            Map<String, Long> src = new LinkedHashMap<String, Long>();
            src.put("AE2 Storage", (long) (i * 8));
            src.put("Nearby Containers", (long) (i * 2));
            byItem.put(id, src);
        }
        StorageAggregator.StorageSnapshot snap = new StorageAggregator.StorageSnapshot(
                totals, byItem, Arrays.asList("AE2 Storage", "Nearby Containers"));

        // Default cap 30
        String defSummary = StorageAggregator.formatStockSummary(snap, "", 0);
        assertTrue(defSummary.contains("minecraft:item_75: 750 [AE2: 600, Chests: 150]"));
        assertTrue(defSummary.contains("... and 45 more item types"));

        // Hard max cap 60 even if 999 requested
        String maxSummary = StorageAggregator.formatStockSummary(snap, "", 999);
        assertTrue(maxSummary.contains("Showing up to 60"));
        assertTrue(maxSummary.contains("... and 15 more item types"));

        // Tool registry: zero duplicate names, includes stock_summary, check_storage, type_in_text_bar
        List<com.justenoughagents.agent.AgentTool> tools =
                com.justenoughagents.agent.JeaToolRegistry.buildDefaultTools(null, null, 16, 25);
        java.util.Set<String> names = new java.util.HashSet<String>();
        for (com.justenoughagents.agent.AgentTool t : tools) {
            String n = t.definition().name();
            assertFalse("Duplicate tool name registered: " + n, names.contains(n));
            names.add(n);
        }
        assertTrue(names.contains("stock_summary"));
        assertTrue(names.contains("check_storage"));
        assertTrue(names.contains("type_in_text_bar"));
    }

    @Test
    public void testMaxStepsPromptAndShortSightSummary() {
        assertEquals(20, com.justenoughagents.config.JeaConfig.maxAgentSteps);
        assertEquals(20, com.justenoughagents.agent.AgentOrchestrator.DEFAULT_MAX_STEPS);
        assertEquals(20, com.justenoughagents.agent.AgentOrchestrator.MAX_ALLOWED_STEPS);
        assertEquals(20, com.justenoughagents.agent.AgentOrchestrator.clampMaxSteps(0));
        assertEquals(20, com.justenoughagents.agent.AgentOrchestrator.clampMaxSteps(20));
        assertEquals(20, com.justenoughagents.agent.AgentOrchestrator.clampMaxSteps(50));
        assertEquals(12, com.justenoughagents.agent.AgentOrchestrator.clampMaxSteps(12));
        assertEquals(10, com.justenoughagents.config.JeaConfig.nextMaxAgentSteps(6));
        assertEquals(15, com.justenoughagents.config.JeaConfig.nextMaxAgentSteps(10));
        assertEquals(20, com.justenoughagents.config.JeaConfig.nextMaxAgentSteps(15));
        assertEquals(6, com.justenoughagents.config.JeaConfig.nextMaxAgentSteps(20));
        assertTrue(com.justenoughagents.agent.AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("stock_summary"));
        assertTrue(com.justenoughagents.agent.AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("@meta"));
        assertTrue(com.justenoughagents.agent.AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("Fair-Play"));

        com.justenoughagents.agent.TargetInspector.TargetInfo target =
                new com.justenoughagents.agent.TargetInspector.TargetInfo(
                        false, "gregtech:machine@1000", "Electric Blast Furnace", "gregtech",
                        null, Arrays.asList("machineEbf", "gtMultiblock"),
                        "{HugeRawNbtCompound:12345}", null);
        String shortSummary = target.toShortSightSummary();
        assertEquals("Electric Blast Furnace (gregtech:machine@1000)", shortSummary);
        assertFalse("Short summary must not include raw NBT", shortSummary.contains("HugeRawNbtCompound"));
        assertTrue("Full prompt context for inspect_target must keep raw NBT", target.toPromptContext().contains("HugeRawNbtCompound"));
    }

    @Test
    public void testContextTokenModelLimitsAndEstimation() throws Exception {
        // 1. Model context window limits
        assertEquals(1_000_000, com.justenoughagents.llm.ContextTokenTracker.maxContextTokens(
                com.justenoughagents.llm.LlmProviderType.GEMINI, "gemini-4-hydrogen"));
        assertEquals(1_000_000, com.justenoughagents.llm.ContextTokenTracker.maxContextTokens(
                com.justenoughagents.llm.LlmProviderType.DEEPSEEK, "deepseek-flash"));
        assertEquals(1_000_000, com.justenoughagents.llm.ContextTokenTracker.maxContextTokens(
                com.justenoughagents.llm.LlmProviderType.GROK, "grok-4.3"));
        assertEquals(1_000_000, com.justenoughagents.llm.ContextTokenTracker.maxContextTokens(
                com.justenoughagents.llm.LlmProviderType.KIMI, "k3.1-pro-highspeed"));
        assertEquals(500_000, com.justenoughagents.llm.ContextTokenTracker.maxContextTokens(
                com.justenoughagents.llm.LlmProviderType.GROK, "grok-4.7"));
        assertEquals(256_000, com.justenoughagents.llm.ContextTokenTracker.maxContextTokens(
                com.justenoughagents.llm.LlmProviderType.OPENAI, "gpt-6-luna"));
        assertEquals(200_000, com.justenoughagents.llm.ContextTokenTracker.maxContextTokens(
                com.justenoughagents.llm.LlmProviderType.ANTHROPIC, "claude-sonnet-5-5"));
        assertEquals(32_768, com.justenoughagents.llm.ContextTokenTracker.maxContextTokens(
                com.justenoughagents.llm.LlmProviderType.CUSTOM_OPENAI, "qwen3:8b"));
        assertEquals(128_000, com.justenoughagents.llm.ContextTokenTracker.maxContextTokens(
                com.justenoughagents.llm.LlmProviderType.DEEPSEEK, "deepseek-v4-pro"));
        assertEquals(128_000, com.justenoughagents.llm.ContextTokenTracker.maxContextTokens(null, "unknown-model"));

        // 2. chars/4 fallback estimation & color thresholds
        assertEquals(0, com.justenoughagents.llm.ContextTokenTracker.estimateTokens(""));
        assertEquals(10, com.justenoughagents.llm.ContextTokenTracker.estimateTokens("0123456789012345678901234567890123456789"));

        com.justenoughagents.llm.ContextTokenTracker.UsageSnapshot green =
                new com.justenoughagents.llm.ContextTokenTracker.UsageSnapshot(60_000, 100_000, false);
        assertEquals(com.justenoughagents.llm.ContextTokenTracker.COLOR_GREEN, green.colorHex());
        assertEquals("Tokens: 60k / 100k", green.formatCompact());

        com.justenoughagents.llm.ContextTokenTracker.UsageSnapshot amber =
                new com.justenoughagents.llm.ContextTokenTracker.UsageSnapshot(70_000, 100_000, false);
        assertEquals(com.justenoughagents.llm.ContextTokenTracker.COLOR_AMBER, amber.colorHex());

        com.justenoughagents.llm.ContextTokenTracker.UsageSnapshot red =
                new com.justenoughagents.llm.ContextTokenTracker.UsageSnapshot(85_000, 100_000, true);
        assertEquals(com.justenoughagents.llm.ContextTokenTracker.COLOR_RED, red.colorHex());
        assertTrue(red.isFromApi());

        // 3. Real API prompt token capture across OpenAI, Gemini, Anthropic
        com.justenoughagents.llm.OpenAiCompatibleClient oai = new com.justenoughagents.llm.OpenAiCompatibleClient();
        com.justenoughagents.llm.LlmModels.LlmResponse oaiResp = oai.parseResponseBody(
                "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"ok\"}}],\"usage\":{\"prompt_tokens\":4321,\"completion_tokens\":12}}");
        assertEquals(4321, oaiResp.promptTokens());

        com.justenoughagents.llm.GeminiClient gem = new com.justenoughagents.llm.GeminiClient();
        com.justenoughagents.llm.LlmModels.LlmResponse gemResp = gem.parseResponseBody(
                "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"ok\"}]}}],\"usageMetadata\":{\"promptTokenCount\":9876}}");
        assertEquals(9876, gemResp.promptTokens());

        com.justenoughagents.llm.AnthropicClient ant = new com.justenoughagents.llm.AnthropicClient();
        com.justenoughagents.llm.LlmModels.LlmResponse antResp = ant.parseResponseBody(
                "{\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"text\",\"text\":\"ok\"}],\"usage\":{\"input_tokens\":5432,\"output_tokens\":20}}");
        assertEquals(5432, antResp.promptTokens());

        // 4. computeUsage prefers real API tokens when available
        List<com.justenoughagents.llm.LlmModels.ChatMessage> hist = Arrays.asList(
                com.justenoughagents.llm.LlmModels.ChatMessage.user("Hello"),
                com.justenoughagents.llm.LlmModels.ChatMessage.assistant("Hi there")
        );
        com.justenoughagents.llm.ContextTokenTracker.UsageSnapshot apiUsage =
                com.justenoughagents.llm.ContextTokenTracker.computeUsage(
                        com.justenoughagents.llm.LlmProviderType.OPENAI, "gpt-6-luna", 12_345, 2, "sys", hist);
        assertTrue(apiUsage.isFromApi());
        assertEquals(12_345, apiUsage.usedTokens());
        assertEquals(256_000, apiUsage.maxTokens());
    }

    @Test
    public void testAutoCompressHandoverAndFallback() {
        assertTrue("autoCompressChat must default to true", com.justenoughagents.config.JeaConfig.autoCompressChat);

        // Threshold checks: >= 80% and > 4 messages and autoCompress ON
        assertFalse(com.justenoughagents.llm.ContextTokenTracker.shouldAutoCompress(false, 90_000, 100_000, 8));
        assertFalse(com.justenoughagents.llm.ContextTokenTracker.shouldAutoCompress(true, 79_000, 100_000, 8));
        assertFalse(com.justenoughagents.llm.ContextTokenTracker.shouldAutoCompress(true, 90_000, 100_000, 4));
        assertTrue(com.justenoughagents.llm.ContextTokenTracker.shouldAutoCompress(true, 80_000, 100_000, 5));

        List<com.justenoughagents.llm.LlmModels.ChatMessage> history = Arrays.asList(
                com.justenoughagents.llm.LlmModels.ChatMessage.user("How do I build an EBF?"),
                com.justenoughagents.llm.LlmModels.ChatMessage.assistant("Use Cupronickel coils and gregtech:machine@1000."),
                com.justenoughagents.llm.LlmModels.ChatMessage.user("Check my iron stock."),
                com.justenoughagents.llm.LlmModels.ChatMessage.assistant("You have 64 minecraft:iron_ingot in AE2."),
                com.justenoughagents.llm.LlmModels.ChatMessage.user("Recent msg 1"),
                com.justenoughagents.llm.LlmModels.ChatMessage.assistant("Recent msg 2"),
                com.justenoughagents.llm.LlmModels.ChatMessage.user("Recent msg 3"),
                com.justenoughagents.llm.LlmModels.ChatMessage.assistant("Recent msg 4")
        );

        // 1. Deterministic extractive fallback (client == null)
        com.justenoughagents.llm.ContextTokenTracker.CompressionResult fallbackRes =
                com.justenoughagents.llm.ContextTokenTracker.compressHistory(history, null, null);
        assertTrue(fallbackRes.compressed());
        assertFalse(fallbackRes.usedLlm());
        assertEquals(4, fallbackRes.compressedCount());
        assertEquals(4, fallbackRes.keptCount());
        assertEquals(5, fallbackRes.history().size());
        assertTrue(fallbackRes.history().get(0).content().startsWith(com.justenoughagents.llm.ContextTokenTracker.HANDOVER_HEADER));
        assertTrue(fallbackRes.history().get(0).content().contains("gregtech:machine@1000"));
        // Latest 4 messages kept verbatim
        assertEquals("Recent msg 1", fallbackRes.history().get(1).content());
        assertEquals("Recent msg 2", fallbackRes.history().get(2).content());
        assertEquals("Recent msg 3", fallbackRes.history().get(3).content());
        assertEquals("Recent msg 4", fallbackRes.history().get(4).content());
        assertTrue(fallbackRes.notice().contains("Auto-compressed 4"));

        // 2. LLM summary path
        com.justenoughagents.llm.LlmModels.LlmConfig cfg = new com.justenoughagents.llm.LlmModels.LlmConfig(
                com.justenoughagents.llm.LlmProviderType.CUSTOM_OPENAI, "http://127.0.0.1:11434/v1", "", "qwen3:8b", 0.2, 512, 15);
        com.justenoughagents.llm.LlmClient fakeClient = new com.justenoughagents.llm.LlmClient() {
            @Override
            public com.justenoughagents.llm.LlmModels.LlmResponse chat(
                    com.justenoughagents.llm.LlmModels.LlmRequest request, java.util.function.Consumer<String> onTokenDelta) {
                return new com.justenoughagents.llm.LlmModels.LlmResponse(
                        "Goal: Build EBF with Cupronickel coils; 64 iron available.",
                        Collections.<com.justenoughagents.llm.LlmModels.ToolCall>emptyList(),
                        "stop",
                        Collections.<String, Object>emptyMap()
                );
            }
        };
        com.justenoughagents.llm.ContextTokenTracker.CompressionResult llmRes =
                com.justenoughagents.llm.ContextTokenTracker.compressHistory(history, cfg, fakeClient);
        assertTrue(llmRes.compressed());
        assertTrue(llmRes.usedLlm());
        assertEquals(5, llmRes.history().size());
        assertTrue(llmRes.history().get(0).content().startsWith(com.justenoughagents.llm.ContextTokenTracker.HANDOVER_HEADER));
        assertTrue(llmRes.history().get(0).content().contains("Goal: Build EBF"));
        assertEquals("Recent msg 4", llmRes.history().get(4).content());
    }

    @Test
    public void testClearActiveSessionContentAndPerChatPersistence() throws Exception {
        Path gameDir = tempFolder.newFolder("mc_chats_clear").toPath();
        JeaApiKeyStore.setGameDir(gameDir.toFile());

        com.justenoughagents.network.ClientSessionState state = com.justenoughagents.network.ClientSessionState.getInstance();
        state.reloadFromDisk(gameDir);

        // Populate first session and persist
        com.justenoughagents.network.ClientSessionState.ChatSession first = state.getSessions().get(0);
        first.title = "EBF Notes";
        first.messages.add(com.justenoughagents.llm.LlmModels.ChatMessage.user("Need 16 Cupronickel Coils"));
        first.messages.add(com.justenoughagents.llm.LlmModels.ChatMessage.assistant("Craft 16 coils for the EBF.", "Checking GT coils"));
        first.lastReportedPromptTokens = 4200;
        first.lastReportedMessageCount = 2;
        state.persistSession(first);

        // Create second (active) session, populate, and persist
        state.createNewSession();
        com.justenoughagents.network.ClientSessionState.ChatSession second = state.getSessions().get(0);
        String secondId = second.id;
        assertFalse(first.id.equals(secondId));
        second.title = "Temporary Scratchpad";
        second.messages.add(com.justenoughagents.llm.LlmModels.ChatMessage.user("Old message 1"));
        second.messages.add(com.justenoughagents.llm.LlmModels.ChatMessage.assistant("Old reply 1"));
        second.lastReportedPromptTokens = 9100;
        second.lastReportedMessageCount = 2;
        state.persistSession(second);

        Path firstFile = com.justenoughagents.network.ClientSessionState.resolveSessionFile(gameDir, first.id);
        Path secondFile = com.justenoughagents.network.ClientSessionState.resolveSessionFile(gameDir, secondId);
        assertTrue(java.nio.file.Files.isRegularFile(firstFile));
        assertTrue(java.nio.file.Files.isRegularFile(secondFile));

        // Clear active session content
        state.clearActiveSessionContent();
        assertEquals("Active session ID must remain alive after clear", secondId, state.getActiveSessionId());
        assertTrue("Active chat messages must be empty after clear", state.getChatHistory().isEmpty());
        assertEquals(-1, second.lastReportedPromptTokens);
        assertEquals(-1, second.lastReportedMessageCount);

        // Verify persisted dedicated JSON file for cleared active chat is empty while other chat is untouched
        com.justenoughagents.network.ClientSessionState.ChatSession reloadedSecond =
                com.justenoughagents.network.ClientSessionState.loadSessionFromDisk(secondFile);
        assertNotNull(reloadedSecond);
        assertTrue(reloadedSecond.messages.isEmpty());
        assertEquals(-1, reloadedSecond.lastReportedPromptTokens);

        com.justenoughagents.network.ClientSessionState.ChatSession reloadedFirst =
                com.justenoughagents.network.ClientSessionState.loadSessionFromDisk(firstFile);
        assertNotNull(reloadedFirst);
        assertEquals("EBF Notes", reloadedFirst.title);
        assertEquals(2, reloadedFirst.messages.size());
        assertEquals("Checking GT coils", reloadedFirst.messages.get(1).thinking());

        // Reload all sessions from disk and verify deleteSession removes the dedicated file
        state.reloadFromDisk(gameDir);
        assertEquals(2, state.getSessions().size());
        state.deleteSession(secondId);
        assertFalse("Deleted session file must be removed from disk", java.nio.file.Files.exists(secondFile));
        assertTrue("Remaining session file must stay on disk", java.nio.file.Files.isRegularFile(firstFile));
    }

    @Test
    public void testReadOtherChatsToolAndPathTraversalRejection() throws Exception {
        Path gameDir = tempFolder.newFolder("mc_chats_cross").toPath();
        JeaApiKeyStore.setGameDir(gameDir.toFile());

        com.justenoughagents.network.ClientSessionState state = com.justenoughagents.network.ClientSessionState.getInstance();
        state.reloadFromDisk(gameDir);

        // Chat A: 25 messages (to test 20-message bound)
        com.justenoughagents.network.ClientSessionState.ChatSession chatA =
                new com.justenoughagents.network.ClientSessionState.ChatSession("chat_ebf_01", "Electric Blast Furnace Plan");
        for (int i = 1; i <= 25; i++) {
            chatA.messages.add(com.justenoughagents.llm.LlmModels.ChatMessage.user("EBF step message #" + i));
        }
        chatA.updatedAtMs = System.currentTimeMillis() - 1000L;
        com.justenoughagents.network.ClientSessionState.saveSessionToDisk(gameDir, chatA);

        // Chat B: active session
        com.justenoughagents.network.ClientSessionState.ChatSession chatB =
                new com.justenoughagents.network.ClientSessionState.ChatSession("chat_active_02", "Current Mining Trip");
        chatB.messages.add(com.justenoughagents.llm.LlmModels.ChatMessage.user("Where did I leave my EBF notes?"));
        chatB.updatedAtMs = System.currentTimeMillis();
        com.justenoughagents.network.ClientSessionState.saveSessionToDisk(gameDir, chatB);

        state.reloadFromDisk(gameDir);
        state.selectSession("chat_active_02");

        // Verify prompt mentions read_other_chats and tool is registered with zero duplicates
        assertTrue(com.justenoughagents.agent.AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("read_other_chats"));
        List<com.justenoughagents.agent.AgentTool> tools =
                com.justenoughagents.agent.JeaToolRegistry.buildDefaultTools(null, null, 16, 25);
        com.justenoughagents.agent.AgentTool readOtherTool = null;
        java.util.Set<String> names = new java.util.HashSet<String>();
        for (com.justenoughagents.agent.AgentTool t : tools) {
            String n = t.definition().name();
            assertFalse("Duplicate tool name: " + n, names.contains(n));
            names.add(n);
            if ("read_other_chats".equals(n)) {
                readOtherTool = t;
            }
        }
        assertNotNull("read_other_chats tool must be registered", readOtherTool);

        // 1. Default list action when chat_id & query are blank
        String listOut = readOtherTool.execute(new com.google.gson.JsonObject());
        assertTrue(listOut.contains("chat_ebf_01"));
        assertTrue(listOut.contains("Electric Blast Furnace Plan"));
        assertTrue(listOut.contains("25 msgs"));
        assertTrue(listOut.contains("[chat_active_02] \"Current Mining Trip\" (1 msgs) [ACTIVE]"));

        // 2. Read by chat_id (bounded to max 20 recent messages)
        com.google.gson.JsonObject readByIdArgs = new com.google.gson.JsonObject();
        readByIdArgs.addProperty("action", "read");
        readByIdArgs.addProperty("chat_id", "chat_ebf_01");
        readByIdArgs.addProperty("max_messages", 50);
        String readOut = readOtherTool.execute(readByIdArgs);
        assertTrue(readOut.contains("showing last 20"));
        assertFalse("Oldest message #1 must be excluded by 20-message bound", readOut.contains("EBF step message #1\n"));
        assertTrue("Message #6 must be included", readOut.contains("EBF step message #6"));
        assertTrue("Newest message #25 must be included", readOut.contains("EBF step message #25"));
        assertTrue("Output must be bounded to <= 4000 chars", readOut.length() <= 4000);

        // 3. Read by query
        com.google.gson.JsonObject queryArgs = new com.google.gson.JsonObject();
        queryArgs.addProperty("query", "Blast Furnace");
        String queryOut = readOtherTool.execute(queryArgs);
        assertTrue(queryOut.contains("chat_ebf_01"));
        assertTrue(queryOut.contains("EBF step message #25"));

        // 4. Path-traversal rejection in resolveSessionFile and tool execution
        String[] badIds = new String[] { "../evil", "..\\evil", "sub/chat", "chat.json", "bad id", "" };
        for (String bad : badIds) {
            try {
                com.justenoughagents.network.ClientSessionState.resolveSessionFile(gameDir, bad);
                fail("Expected SecurityException for invalid sessionId: " + bad);
            } catch (SecurityException expected) {
                // ok
            }
        }
        com.google.gson.JsonObject traversalArgs = new com.google.gson.JsonObject();
        traversalArgs.addProperty("action", "read");
        traversalArgs.addProperty("chat_id", "../jeaApi_PRIVITE_DO_NOT_SHARE");
        String blockedOut = readOtherTool.execute(traversalArgs);
        assertTrue("Path traversal via tool must be blocked", blockedOut.contains("Blocked"));
    }

    @Test
    public void testRenameSessionPersistsAndShowsInReadOtherChats() throws Exception {
        Path gameDir = tempFolder.newFolder("mc_chats_rename").toPath();
        JeaApiKeyStore.setGameDir(gameDir.toFile());

        com.justenoughagents.network.ClientSessionState state = com.justenoughagents.network.ClientSessionState.getInstance();
        state.reloadFromDisk(gameDir);

        com.justenoughagents.network.ClientSessionState.ChatSession sess = state.getSessions().get(0);
        String sessId = sess.id;
        sess.updatedAtMs = 1000L;
        sess.messages.add(com.justenoughagents.llm.LlmModels.ChatMessage.user("How do I automate aluminum?"));
        state.persistSession(sess);

        // Blank / whitespace-only title must be ignored
        assertFalse(state.renameSession(sessId, "   \r\n  "));
        assertEquals("New Chat", sess.title);
        assertEquals(1000L, sess.updatedAtMs);

        // Newlines collapsed, trimmed, persisted immediately to <safeId>.json
        assertTrue(state.renameSession(sessId, "  GTNH\r\n  Aluminum\nLine  "));
        assertEquals("GTNH Aluminum Line", sess.title);
        assertTrue("updatedAtMs must advance on rename", sess.updatedAtMs > 1000L);

        Path sessFile = com.justenoughagents.network.ClientSessionState.resolveSessionFile(gameDir, sessId);
        assertTrue(java.nio.file.Files.isRegularFile(sessFile));
        com.justenoughagents.network.ClientSessionState.ChatSession reloaded =
                com.justenoughagents.network.ClientSessionState.loadSessionFromDisk(sessFile);
        assertNotNull(reloaded);
        assertEquals("GTNH Aluminum Line", reloaded.title);

        // Shows up in read_other_chats tool (list and query)
        List<com.justenoughagents.agent.AgentTool> tools =
                com.justenoughagents.agent.JeaToolRegistry.buildDefaultTools(null, null, 16, 25);
        com.justenoughagents.agent.AgentTool readOtherTool = null;
        for (com.justenoughagents.agent.AgentTool t : tools) {
            if ("read_other_chats".equals(t.definition().name())) {
                readOtherTool = t;
                break;
            }
        }
        assertNotNull("read_other_chats tool must be registered", readOtherTool);

        String listOut = readOtherTool.execute(new com.google.gson.JsonObject());
        assertTrue("Renamed title must appear in read_other_chats list", listOut.contains("GTNH Aluminum Line"));

        com.google.gson.JsonObject queryArgs = new com.google.gson.JsonObject();
        queryArgs.addProperty("query", "Aluminum Line");
        String queryOut = readOtherTool.execute(queryArgs);
        assertTrue("Renamed title must be searchable via read_other_chats", queryOut.contains("GTNH Aluminum Line"));

        // Clamping to 40 chars
        assertTrue(state.renameSession(sessId, "1234567890123456789012345678901234567890EXTRA"));
        assertEquals(40, sess.title.length());
        assertEquals("1234567890123456789012345678901234567890", sess.title);
    }

    @Test
    public void testJeaConfigSaveReloadRoundTrip() throws Exception {
        com.justenoughagents.llm.LlmProviderType origProvider = com.justenoughagents.config.JeaConfig.activeProvider;
        String origModel = com.justenoughagents.config.JeaConfig.modelOverride;
        String origCustomBaseUrl = com.justenoughagents.config.JeaConfig.customBaseUrl;
        String origExternalMcpUrl = com.justenoughagents.config.JeaConfig.externalMcpUrl;
        boolean origMcpAutoStart = com.justenoughagents.config.JeaConfig.mcpAutoStart;
        int origMcpPort = com.justenoughagents.config.JeaConfig.mcpPort;
        com.justenoughagents.llm.LlmModels.ThinkingDepth origThinkingDepth = com.justenoughagents.config.JeaConfig.thinkingDepth;
        boolean origShowThinking = com.justenoughagents.config.JeaConfig.showThinking;
        ActionExecutionMode origActionMode = com.justenoughagents.config.JeaConfig.actionMode;
        int origMaxSteps = com.justenoughagents.config.JeaConfig.maxAgentSteps;
        boolean origAutoCompress = com.justenoughagents.config.JeaConfig.autoCompressChat;
        boolean origHudEnabled = com.justenoughagents.config.JeaConfig.hudEnabled;
        boolean origHudTask = com.justenoughagents.config.JeaConfig.hudShowTaskWindow;
        boolean origHudGraph = com.justenoughagents.config.JeaConfig.hudShowGraphWindow;

        java.lang.reflect.Field mcHomeField = net.minecraftforge.fml.relauncher.FMLInjectionData.class.getDeclaredField("minecraftHome");
        mcHomeField.setAccessible(true);
        Object origMcHome = mcHomeField.get(null);

        try {
            java.io.File cfgDir = tempFolder.newFolder("jea_cfg_roundtrip");
            mcHomeField.set(null, cfgDir.getParentFile());
            com.justenoughagents.config.JeaConfig.load(cfgDir);

            com.justenoughagents.config.JeaConfig.activeProvider = com.justenoughagents.llm.LlmProviderType.ANTHROPIC;
            com.justenoughagents.config.JeaConfig.modelOverride = "claude-sonnet-5-5";
            com.justenoughagents.config.JeaConfig.customBaseUrl = "http://127.0.0.1:11434/v1";
            com.justenoughagents.config.JeaConfig.externalMcpUrl = "http://127.0.0.1:4321/mcp";
            com.justenoughagents.config.JeaConfig.mcpAutoStart = true;
            com.justenoughagents.config.JeaConfig.mcpPort = 25599;
            com.justenoughagents.config.JeaConfig.thinkingDepth = com.justenoughagents.llm.LlmModels.ThinkingDepth.HIGH;
            com.justenoughagents.config.JeaConfig.showThinking = false;
            com.justenoughagents.config.JeaConfig.actionMode = ActionExecutionMode.AUTO_SAFE;
            com.justenoughagents.config.JeaConfig.maxAgentSteps = 12;
            com.justenoughagents.config.JeaConfig.autoCompressChat = false;
            com.justenoughagents.config.JeaConfig.hudEnabled = false;
            com.justenoughagents.config.JeaConfig.hudShowTaskWindow = false;
            com.justenoughagents.config.JeaConfig.hudShowGraphWindow = false;

            com.justenoughagents.config.JeaConfig.saveClient();

            java.io.File cfgFile = new java.io.File(cfgDir, "justenoughagents-client.cfg");
            assertTrue("justenoughagents-client.cfg must be written to disk", cfgFile.isFile());

            // Overwrite in-memory values before reloading to prove values come from disk
            com.justenoughagents.config.JeaConfig.activeProvider = com.justenoughagents.llm.LlmProviderType.OPENAI;
            com.justenoughagents.config.JeaConfig.modelOverride = "";
            com.justenoughagents.config.JeaConfig.customBaseUrl = "";
            com.justenoughagents.config.JeaConfig.externalMcpUrl = "";
            com.justenoughagents.config.JeaConfig.mcpAutoStart = false;
            com.justenoughagents.config.JeaConfig.mcpPort = 25580;
            com.justenoughagents.config.JeaConfig.thinkingDepth = com.justenoughagents.llm.LlmModels.ThinkingDepth.OFF;
            com.justenoughagents.config.JeaConfig.showThinking = true;
            com.justenoughagents.config.JeaConfig.actionMode = ActionExecutionMode.ASK;
            com.justenoughagents.config.JeaConfig.maxAgentSteps = 20;
            com.justenoughagents.config.JeaConfig.autoCompressChat = true;
            com.justenoughagents.config.JeaConfig.hudEnabled = true;
            com.justenoughagents.config.JeaConfig.hudShowTaskWindow = true;
            com.justenoughagents.config.JeaConfig.hudShowGraphWindow = true;

            com.justenoughagents.config.JeaConfig.load(cfgDir);

            assertEquals(com.justenoughagents.llm.LlmProviderType.ANTHROPIC, com.justenoughagents.config.JeaConfig.activeProvider);
            assertEquals("claude-sonnet-5-5", com.justenoughagents.config.JeaConfig.modelOverride);
            assertEquals("http://127.0.0.1:11434/v1", com.justenoughagents.config.JeaConfig.customBaseUrl);
            assertEquals("http://127.0.0.1:4321/mcp", com.justenoughagents.config.JeaConfig.externalMcpUrl);
            assertTrue(com.justenoughagents.config.JeaConfig.mcpAutoStart);
            assertEquals(25599, com.justenoughagents.config.JeaConfig.mcpPort);
            assertEquals(com.justenoughagents.llm.LlmModels.ThinkingDepth.HIGH, com.justenoughagents.config.JeaConfig.thinkingDepth);
            assertFalse(com.justenoughagents.config.JeaConfig.showThinking);
            assertEquals(ActionExecutionMode.AUTO_SAFE, com.justenoughagents.config.JeaConfig.actionMode);
            assertEquals(12, com.justenoughagents.config.JeaConfig.maxAgentSteps);
            assertFalse(com.justenoughagents.config.JeaConfig.autoCompressChat);
            assertFalse(com.justenoughagents.config.JeaConfig.hudEnabled);
            assertFalse(com.justenoughagents.config.JeaConfig.hudShowTaskWindow);
            assertFalse(com.justenoughagents.config.JeaConfig.hudShowGraphWindow);
        } finally {
            mcHomeField.set(null, origMcHome);
            com.justenoughagents.config.JeaConfig.activeProvider = origProvider;
            com.justenoughagents.config.JeaConfig.modelOverride = origModel;
            com.justenoughagents.config.JeaConfig.customBaseUrl = origCustomBaseUrl;
            com.justenoughagents.config.JeaConfig.externalMcpUrl = origExternalMcpUrl;
            com.justenoughagents.config.JeaConfig.mcpAutoStart = origMcpAutoStart;
            com.justenoughagents.config.JeaConfig.mcpPort = origMcpPort;
            com.justenoughagents.config.JeaConfig.thinkingDepth = origThinkingDepth;
            com.justenoughagents.config.JeaConfig.showThinking = origShowThinking;
            com.justenoughagents.config.JeaConfig.actionMode = origActionMode;
            com.justenoughagents.config.JeaConfig.maxAgentSteps = origMaxSteps;
            com.justenoughagents.config.JeaConfig.autoCompressChat = origAutoCompress;
            com.justenoughagents.config.JeaConfig.hudEnabled = origHudEnabled;
            com.justenoughagents.config.JeaConfig.hudShowTaskWindow = origHudTask;
            com.justenoughagents.config.JeaConfig.hudShowGraphWindow = origHudGraph;
        }
    }

    @Test
    public void testCompletedQuestsAndMandatorySystemPrompt() throws Exception {
        java.io.File gameDir = tempFolder.newFolder("mc1122_completed_quests");
        java.io.File worldDir = new java.io.File(gameDir, "saves/Pack112");
        java.io.File bqDef = new java.io.File(gameDir, "config/betterquesting/DefaultQuests.json");
        bqDef.getParentFile().mkdirs();
        String defJson = "{"
                + "\"questDatabase:9\":{\"0:10\":{\"questID:3\":9,"
                + "\"properties:10\":{\"betterquesting:10\":{\"name:8\":\"LV Circuit\",\"desc:8\":\"Craft a circuit.\"}},"
                + "\"tasks:9\":{\"0:10\":{\"requiredItems:9\":{\"0:10\":{\"id:8\":\"gregtech:meta_item_1\"}}}}}}}";
        java.nio.file.Files.write(bqDef.toPath(), defJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String uuid = "11111111-2222-3333-4444-555555555555";
        java.nio.file.Files.write(new java.io.File(gameDir, "usercache.json").toPath(),
                ("[{\"name\":\"Alex\",\"uuid\":\"" + uuid + "\"}]").getBytes(java.nio.charset.StandardCharsets.UTF_8));

        java.io.File bqProg = new java.io.File(worldDir, "betterquesting/QuestProgress.json");
        bqProg.getParentFile().mkdirs();
        String progJson = "{\"questProgress:9\":{\"0:10\":{\"questID:3\":9,"
                + "\"completed:9\":{\"0:10\":{\"uuid:8\":\"" + uuid + "\",\"timestamp:4\":1700000000}}}}}";
        java.nio.file.Files.write(bqProg.toPath(), progJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String out = com.justenoughagents.agent.QuestBookReader.inspectCompletedQuests(gameDir.toPath(), worldDir.toPath(), "Alex", "", "all", 25);
        assertTrue(out.contains("LV Circuit"));
        assertTrue(out.contains("Completed: 1 / 1"));
        assertTrue(com.justenoughagents.agent.QuestBookReader.inspectCompletedQuests(gameDir.toPath(), worldDir.toPath(), "../x", "", "completed", 10).contains("invalid player"));
        assertTrue(com.justenoughagents.agent.QuestBookReader.inspectCompletedQuests(gameDir.toPath(), null, "Alex", "", "completed", 10).contains("unavailable"));

        String prompt = com.justenoughagents.agent.AgentOrchestrator.DEFAULT_SYSTEM_PROMPT;
        assertTrue(prompt.contains("inspect_recipes"));
        assertTrue(prompt.contains("inspect_crafttweaker_scripts"));
        assertTrue(prompt.contains("inspect_completed_quests"));

        List<com.justenoughagents.agent.AgentTool> tools =
                com.justenoughagents.agent.JeaToolRegistry.buildDefaultTools(null, null, 16, 25);
        boolean found = false;
        for (com.justenoughagents.agent.AgentTool t : tools) {
            if ("inspect_completed_quests".equals(t.definition().name())) {
                found = true;
                break;
            }
        }
        assertTrue("inspect_completed_quests tool must be registered", found);
    }

    @Test
    public void testBquSplitQuestsQuestIdHighLow210NameCacheLiveHintAndLang() throws Exception {
        Path gameDir = tempFolder.newFolder("gtnh_1122_bqu").toPath();
        Path worldDir = gameDir.resolve("saves").resolve("GTNHWorld");
        String dashedUuid = "8033af20-102c-40cf-a108-a624d2829d42";
        String undashedUuid = "8033af20102c40cfa108a624d2829d42";

        // 1. .lang localization (with UTF-8 BOM and color codes)
        Path langFile = gameDir.resolve("config").resolve("betterquesting").resolve("resources")
                .resolve("betterquesting").resolve("lang").resolve("en_US.lang");
        java.nio.file.Files.createDirectories(langFile.getParent());
        String langContent = "\uFEFF"
                + "# GTNH test lang\n"
                + "gtnh.line.steam.name=§6Tier 0 - Steam Age\n"
                + "gtnh.quest42.name=§aSmall Coal Boiler\n"
                + "gtnh.quest42.desc=Boil water%nto produce §bSteam§r.\n"
                + "gtnh.quest999.name=High-Bit UUID Quest\n"
                + "gtnh.quest999.desc=Resolved via non-zero questIDHigh:4 + questIDLow:4.\n";
        java.nio.file.Files.write(langFile, langContent.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // 2. BQU split QuestLine (QuestLine.json holds chapter name; sibling file holds quest ref idHigh:4/idLow:4)
        String lineFolder = "SteamAge-AAAAAAAAAAAAAAAAAAAAAg==";
        Path lineFile = gameDir.resolve("config").resolve("betterquesting").resolve("DefaultQuests")
                .resolve("QuestLines").resolve(lineFolder).resolve("QuestLine.json");
        java.nio.file.Files.createDirectories(lineFile.getParent());
        String lineJson = "{\n"
                + "  \"properties:10\": { \"betterquesting:10\": { \"name:8\": \"gtnh.line.steam.name\" } },\n"
                + "  \"quests:9\": {\n"
                + "    \"0:10\": { \"idHigh:4\": 0, \"idLow:4\": 42 }\n"
                + "  }\n"
                + "}";
        java.nio.file.Files.write(lineFile, lineJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        // Sibling QuestLine entry file without properties:10 mapping non-zero high/low quest into Steam Age
        java.nio.file.Files.write(lineFile.getParent().resolve("HighLowEntry.json"),
                "{ \"idHigh:4\": 123456789, \"idLow:4\": 987654321 }".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // 3. BQU split Quests: one with Base64 filename only (0, 42 = AAAAAAAAAAAAAAAAAAAAKg==), one with non-zero questIDHigh/Low
        Path questsDir = gameDir.resolve("config").resolve("betterquesting").resolve("DefaultQuests")
                .resolve("Quests").resolve(lineFolder);
        java.nio.file.Files.createDirectories(questsDir);
        String q42B64 = java.util.Base64.getEncoder().encodeToString(
                java.nio.ByteBuffer.allocate(16).putLong(0L).putLong(42L).array());
        String q42Json = "{\n"
                + "  \"properties:10\": {\n"
                + "    \"betterquesting:10\": {\n"
                + "      \"name:8\": \"gtnh.quest42.name\",\n"
                + "      \"desc:8\": \"gtnh.quest42.desc\"\n"
                + "    }\n"
                + "  },\n"
                + "  \"tasks:9\": {\n"
                + "    \"0:10\": { \"requiredItems:9\": { \"0:10\": { \"id:8\": \"railcraft:machine.alpha\", \"Damage:2\": 1 } } }\n"
                + "  }\n"
                + "}";
        java.nio.file.Files.write(questsDir.resolve("SmallBoiler-" + q42B64.replace('+', '-').replace('/', '_') + ".json"),
                q42Json.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String qHighLowJson = "{\n"
                + "  \"questIDHigh:4\": 123456789,\n"
                + "  \"questIDLow:4\": 987654321,\n"
                + "  \"properties:10\": {\n"
                + "    \"betterquesting:10\": {\n"
                + "      \"name:8\": \"gtnh.quest999.name\",\n"
                + "      \"desc:8\": \"gtnh.quest999.desc\"\n"
                + "    }\n"
                + "  }\n"
                + "}";
        Path otherQuestsDir = gameDir.resolve("config").resolve("betterquesting").resolve("DefaultQuests")
                .resolve("Quests").resolve("UnmappedFolder");
        java.nio.file.Files.createDirectories(otherQuestsDir);
        java.nio.file.Files.write(otherQuestsDir.resolve("HighLowQuest.json"),
                qHighLowJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // 4. QuestProgress.json: entry key "2:10" with questIDHigh/Low (0,42), entry "3:10" with questID:8 Base64, entry "4:10" missing ID entirely
        Path progFile = worldDir.resolve("betterquesting").resolve("QuestProgress.json");
        java.nio.file.Files.createDirectories(progFile.getParent());
        String qHighLowB64 = java.util.Base64.getEncoder().encodeToString(
                java.nio.ByteBuffer.allocate(16).putLong(123456789L).putLong(987654321L).array());
        String progJson = "{\n"
                + "  \"questProgress:9\": {\n"
                + "    \"2:10\": {\n"
                + "      \"questIDHigh:4\": 0,\n"
                + "      \"questIDLow:4\": 42,\n"
                + "      \"completed:9\": { \"0:10\": { \"uuid:8\": \"" + dashedUuid + "\", \"timestamp:4\": 1700000000 } }\n"
                + "    },\n"
                + "    \"3:10\": {\n"
                + "      \"questID:8\": \"" + qHighLowB64 + "\",\n"
                + "      \"completed:9\": { \"0:10\": { \"uuid:8\": \"" + undashedUuid + "\", \"timestamp:4\": 1700000001 } }\n"
                + "    },\n"
                + "    \"4:10\": {\n"
                + "      \"completed:9\": { \"0:10\": { \"uuid:8\": \"" + undashedUuid + "\", \"timestamp:4\": 1700000002 } }\n"
                + "    }\n"
                + "  }\n"
                + "}";
        java.nio.file.Files.write(progFile, progJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // 5a. Without NameCache.json, live player name hint MUST resolve username prominently
        String withHint = com.justenoughagents.agent.QuestBookReader.inspectCompletedQuests(
                gameDir, worldDir, undashedUuid, "", "completed", 25, "LiveSteve");
        assertTrue("Live player name hint must appear in header: " + withHint,
                withHint.contains("Better Questing Progress: LiveSteve [" + undashedUuid + "]"));
        assertTrue("Quest 42 title must resolve via .lang + Base64 filename: " + withHint,
                withHint.contains("Small Coal Boiler"));
        assertTrue("Chapter name must resolve via QuestLine .lang: " + withHint,
                withHint.contains("Tier 0 - Steam Age"));
        assertTrue("Non-zero questIDHigh/Low quest must resolve via Base64 questID:8: " + withHint,
                withHint.contains("High-Bit UUID Quest"));
        assertFalse("Must never show #2:10 NBT list entry key: " + withHint, withHint.contains("#2:10"));
        assertFalse("Must never show #4:10 NBT list entry key: " + withHint, withHint.contains("#4:10"));
        assertFalse("Must never mislabel as Chapter 2: " + withHint, withHint.contains("Chapter 2"));
        assertTrue("Missing questID entry must be clearly marked unresolved: " + withHint,
                withHint.contains("[unresolved] Quest entry at list index 4"));

        // 5b. With NameCache.json (and NO live hint), username MUST resolve from NameCache.json
        Path nameCacheFile = worldDir.resolve("betterquesting").resolve("NameCache.json");
        String nameCacheJson = "{\n"
                + "  \"nameCache:9\": {\n"
                + "    \"0:10\": { \"isOP:1\": 1, \"uuid:8\": \"" + dashedUuid + "\", \"name:8\": \"CacheHero\" }\n"
                + "  }\n"
                + "}";
        java.nio.file.Files.write(nameCacheFile, nameCacheJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String fromCache = com.justenoughagents.agent.QuestBookReader.inspectCompletedQuests(
                gameDir, worldDir, undashedUuid, "", "completed", 25);
        assertTrue("NameCache.json username must appear prominently: " + fromCache,
                fromCache.contains("Better Questing Progress: CacheHero [" + undashedUuid + "]"));

        // 5c. Lookup by NameCache username also works
        String byName = com.justenoughagents.agent.QuestBookReader.inspectCompletedQuests(
                gameDir, worldDir, "CacheHero", "steam age", "completed", 25);
        assertTrue(byName.contains("Small Coal Boiler"));
        assertTrue(byName.contains("High-Bit UUID Quest"));

        // 5d. searchQuests (read_quest_books) shares the loader: matches localized .lang title & shows chapter
        String searchHit = com.justenoughagents.agent.QuestBookReader.searchQuests(gameDir, "small coal boiler", 10);
        assertTrue("searchQuests must find localized quest title: " + searchHit, searchHit.contains("Small Coal Boiler"));
        assertTrue("searchQuests must include resolved chapter name: " + searchHit, searchHit.contains("Tier 0 - Steam Age"));
        assertTrue("searchQuests must include localized description: " + searchHit, searchHit.contains("Boil water to produce Steam."));
        assertTrue("searchQuests must keep @Damage item notation: " + searchHit, searchHit.contains("railcraft:machine.alpha@1"));
    }

    @Test
    public void testBqNumericIdMatchesHighLowAndFtbQuestsAndHqmEnrichment() throws Exception {
        Path gameDir = tempFolder.newFolder("mc1122_multi_quest").toPath();
        Path worldDir = gameDir.resolve("saves").resolve("World1");
        String uuid = "22222222-3333-4444-5555-666666666666";
        String normUuid = "22222222333344445555666666666666";

        // Forge usernamecache.json
        java.nio.file.Files.write(gameDir.resolve("usernamecache.json"),
                ("{\"" + uuid + "\":\"ForgeUser\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // 1. Better Questing: QuestDatabase.json with questID:3 = 7, QuestProgress.json with "2:10" + questIDHigh:4=0, questIDLow:4=7
        Path bqDb = gameDir.resolve("config").resolve("betterquesting").resolve("QuestDatabase.json");
        java.nio.file.Files.createDirectories(bqDb.getParent());
        String dbJson = "{\n"
                + "  \"questDatabase:9\": {\n"
                + "    \"0:10\": {\n"
                + "      \"questID:3\": 7,\n"
                + "      \"properties:10\": { \"betterquesting:10\": { \"name:8\": \"Coke Oven\" } }\n"
                + "    }\n"
                + "  },\n"
                + "  \"questLines:9\": {\n"
                + "    \"0:10\": {\n"
                + "      \"properties:10\": { \"betterquesting:10\": { \"name:8\": \"Stone Age\" } },\n"
                + "      \"quests:9\": { \"0:10\": { \"id:3\": 7 } }\n"
                + "    }\n"
                + "  }\n"
                + "}";
        java.nio.file.Files.write(bqDb, dbJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        Path bqProg = worldDir.resolve("betterquesting").resolve("QuestProgress.json");
        java.nio.file.Files.createDirectories(bqProg.getParent());
        String bqProgJson = "{\n"
                + "  \"questProgress:9\": {\n"
                + "    \"2:10\": {\n"
                + "      \"questIDHigh:4\": 0,\n"
                + "      \"questIDLow:4\": 7,\n"
                + "      \"completed:9\": { \"0:10\": { \"uuid:8\": \"" + uuid + "\" } }\n"
                + "    }\n"
                + "  }\n"
                + "}";
        java.nio.file.Files.write(bqProg, bqProgJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // 2. FTB Quests 1.12.2 folder layout: chapters/ch1/chapter.snbt + chapters/ch1/abcdef12.snbt
        Path ftbChDir = gameDir.resolve("config").resolve("ftbquests").resolve("normal").resolve("chapters").resolve("ch1");
        java.nio.file.Files.createDirectories(ftbChDir);
        java.nio.file.Files.write(ftbChDir.resolve("chapter.snbt"),
                "{ title: \"Getting Started\", id: \"ch1\" }".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.nio.file.Files.write(ftbChDir.resolve("abcdef12.snbt"),
                ("{ title: \"Punch a Tree\", id: \"abcdef12\", description: [\"Gather oak logs.\"], "
                        + "tasks: [{ uid: \"11223344\", type: \"item\", item: \"minecraft:log\" }] }")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));

        Path ftbProg = worldDir.resolve("ftbquests").resolve(uuid + ".snbt");
        java.nio.file.Files.createDirectories(ftbProg.getParent());
        java.nio.file.Files.write(ftbProg,
                ("{ uuid: \"" + uuid + "\", name: \"FtbHero\", completed: { \"abcdef12\": 1 } }")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // 3. HQM 1.12.2 set + player progress
        Path hqmSet = gameDir.resolve("config").resolve("hqm").resolve("default").resolve("sets").resolve("intro.json");
        java.nio.file.Files.createDirectories(hqmSet.getParent());
        java.nio.file.Files.write(hqmSet,
                ("{\"name\":\"HQM Intro\",\"quests\":[{\"uuid\":\"hqm-q1\",\"name\":\"First Furnace\","
                        + "\"description\":\"Smelt stone.\",\"tasks\":[{\"items\":[{\"item\":{\"id\":\"minecraft:furnace\"}}]}]}]}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Path hqmPlayer = worldDir.resolve("HardcoreQuesting").resolve("players").resolve(uuid + ".json");
        java.nio.file.Files.createDirectories(hqmPlayer.getParent());
        java.nio.file.Files.write(hqmPlayer,
                "{\"completedQuests\":[\"hqm-q1\"]}".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String allOut = com.justenoughagents.agent.QuestBookReader.inspectCompletedQuests(
                gameDir, worldDir, normUuid, "", "completed", 25);
        assertTrue("Forge usernamecache.json must resolve username: " + allOut,
                allOut.contains("Better Questing Progress: ForgeUser [" + normUuid + "]"));
        assertTrue("questID:3=7 must match questIDHigh=0,questIDLow=7: " + allOut,
                allOut.contains("[#7] Coke Oven (Chapter: Stone Age)"));
        assertFalse("Must never leak #2:10: " + allOut, allOut.contains("#2:10"));
        assertTrue("FTB Quests 1.12.2 name and title/chapter must resolve: " + allOut,
                allOut.contains("FTB Quests Progress: FtbHero") && allOut.contains("Punch a Tree (Chapter: Getting Started)"));
        assertTrue("HQM 1.12.2 title/chapter/item must resolve: " + allOut,
                allOut.contains("First Furnace (Chapter: HQM Intro) [minecraft:furnace]"));

        String ftbSearch = com.justenoughagents.agent.QuestBookReader.searchQuests(gameDir, "punch a tree", 10);
        assertTrue(ftbSearch.contains("Getting Started") && ftbSearch.contains("minecraft:log"));
        String hqmSearch = com.justenoughagents.agent.QuestBookReader.searchQuests(gameDir, "first furnace", 10);
        assertTrue(hqmSearch.contains("HQM Intro") && hqmSearch.contains("minecraft:furnace"));

        // 4. Unmatched UUID with known name (live hint + nested ftbteams properties/extra display_name) never returns bare UUID
        String missingUuid = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        String missingNorm = "aaaaaaaabbbbccccddddeeeeeeeeeeee";
        String unmatchedHint = com.justenoughagents.agent.QuestBookReader.inspectCompletedQuests(
                gameDir, worldDir, missingNorm, "", "completed", 25, "MissingPlayer");
        assertTrue("Unmatched UUID with live hint must display username: " + unmatchedHint,
                unmatchedHint.contains("MissingPlayer [" + missingNorm + "]"));

        Path ftbTeamFile = worldDir.resolve("ftbteams").resolve("player").resolve(missingUuid + ".snbt");
        java.nio.file.Files.createDirectories(ftbTeamFile.getParent());
        java.nio.file.Files.write(ftbTeamFile,
                ("{ id: \"" + missingUuid + "\", properties: { \"ftbteams:display_name\": \"NestedTeamHero\" } }")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String unmatchedTeam = com.justenoughagents.agent.QuestBookReader.inspectCompletedQuests(
                gameDir, worldDir, missingNorm, "", "completed", 25);
        assertTrue("Unmatched UUID with nested ftbteams properties display_name must display username: " + unmatchedTeam,
                unmatchedTeam.contains("NestedTeamHero [" + missingNorm + "]"));
        String extraTeamUuid = "bbbbbbbb-cccc-dddd-eeee-ffffffffffff";
        String extraTeamNorm = "bbbbbbbbccccddddeeeeffffffffffff";
        Path ftbTeamExtra = worldDir.resolve("ftbteams").resolve("player").resolve(extraTeamUuid + ".snbt");
        java.nio.file.Files.write(ftbTeamExtra,
                ("{ id: \"" + extraTeamUuid + "\", extra: { \"ftbteams:display_name\": \"ExtraTeamHero\" } }")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String unmatchedExtra = com.justenoughagents.agent.QuestBookReader.inspectCompletedQuests(
                gameDir, worldDir, extraTeamNorm, "", "completed", 25);
        assertTrue("Unmatched UUID with nested ftbteams extra display_name must display username: " + unmatchedExtra,
                unmatchedExtra.contains("ExtraTeamHero [" + extraTeamNorm + "]"));
    }

    @Test
    public void testGregTechQuestItemsPreserveMetaCountAndNbt() throws Exception {
        Path gameDir = tempFolder.newFolder("gt_1122_quest_nbt").toPath();
        Path worldDir = gameDir.resolve("saves").resolve("GTCEuWorld");
        String uuid = "33333333-4444-5555-6666-777777777777";
        String normUuid = "33333333444455556666777777777777";

        // 1. Better Questing quest with GT MetaItem @127 x4, @0{Configuration=2}, GT addon fluid cell @500, wildcard @*, and requiredFluids
        Path bqDef = gameDir.resolve("config").resolve("betterquesting").resolve("DefaultQuests.json");
        java.nio.file.Files.createDirectories(bqDef.getParent());
        String defJson = "{\n"
                + "  \"questDatabase:9\": {\n"
                + "    \"0:10\": {\n"
                + "      \"questID:3\": 101,\n"
                + "      \"properties:10\": { \"betterquesting:10\": { \"name:8\": \"GT Chemistry Setup\", \"desc:8\": \"Prepare circuits and acid cells.\" } },\n"
                + "      \"tasks:9\": {\n"
                + "        \"0:10\": {\n"
                + "          \"requiredItems:9\": {\n"
                + "            \"0:10\": { \"id:8\": \"gregtech:meta_item_1\", \"Damage:2\": 127, \"Count:3\": 4 },\n"
                + "            \"1:10\": { \"id:8\": \"gregtech:meta_item_1\", \"Damage:2\": 0, \"Count:1\": 1, \"tag:10\": { \"Configuration:3\": 2 } },\n"
                + "            \"2:10\": { \"id:8\": \"gtadditions:ga_meta_item\", \"Damage:2\": 500, \"Count:3\": 2,\n"
                + "                        \"tag:10\": { \"Fluid:10\": { \"FluidName:8\": \"sulfuric_acid\", \"Amount:3\": 1000 },\n"
                + "                                    \"display:10\": { \"Name:8\": \"Sulfuric Acid Cell\" } } },\n"
                + "            \"3:10\": { \"id:8\": \"gregtech:meta_item_1\", \"Damage:2\": 32767, \"Count:3\": 1 }\n"
                + "          },\n"
                + "          \"requiredFluids:9\": {\n"
                + "            \"0:10\": { \"FluidName:8\": \"sulfuric_acid\", \"Amount:3\": 1000 }\n"
                + "          }\n"
                + "        }\n"
                + "      }\n"
                + "    }\n"
                + "  }\n"
                + "}";
        java.nio.file.Files.write(bqDef, defJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        Path bqProg = worldDir.resolve("betterquesting").resolve("QuestProgress.json");
        java.nio.file.Files.createDirectories(bqProg.getParent());
        java.nio.file.Files.write(bqProg,
                ("{\"questProgress:9\":{\"0:10\":{\"questID:3\":101,\"completed:9\":{\"0:10\":{\"uuid:8\":\"" + uuid + "\"}}}}}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.nio.file.Files.write(worldDir.resolve("betterquesting").resolve("NameCache.json"),
                ("{\"nameCache:9\":{\"0:10\":{\"uuid:8\":\"" + uuid + "\",\"name:8\":\"GregPlayer\"}}}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String progOut = com.justenoughagents.agent.QuestBookReader.inspectCompletedQuests(
                gameDir, worldDir, normUuid, "", "completed", 25);
        assertTrue("Must preserve @127 x4: " + progOut, progOut.contains("gregtech:meta_item_1@127 x4"));
        assertTrue("Must preserve GT @0 and Configuration NBT: " + progOut, progOut.contains("gregtech:meta_item_1@0{Configuration=2}"));
        assertTrue("Must preserve GT addon @500, Fluid NBT, count, and display.Name: " + progOut,
                progOut.contains("gtadditions:ga_meta_item@500{Fluid={Amount=1000,FluidName=\"sulfuric_acid\"},display={Name=\"Sulfuric Acid Cell\"}} x2"));
        assertTrue("Must render GT wildcard Damage=32767 as @*: " + progOut, progOut.contains("gregtech:meta_item_1@*"));
        assertTrue("Must include requiredFluids entry: " + progOut, progOut.contains("fluid:sulfuric_acid 1000mB"));

        // Query filtering by NBT tag works
        String cfgHit = com.justenoughagents.agent.QuestBookReader.inspectCompletedQuests(
                gameDir, worldDir, "GregPlayer", "Configuration=2", "completed", 25);
        assertTrue("Query by NBT tag must match quest: " + cfgHit, cfgHit.contains("GT Chemistry Setup"));

        String searchOut = com.justenoughagents.agent.QuestBookReader.searchQuests(gameDir, "sulfuric_acid", 10);
        assertTrue("searchQuests must match and display GT NBT quest item: " + searchOut,
                searchOut.contains("GT Chemistry Setup") && searchOut.contains("gtadditions:ga_meta_item@500"));

        // 2. FTB Quests 1.12.2 inline GT addon item object with Damage, Count, and tag
        Path ftbCh = gameDir.resolve("config").resolve("ftbquests").resolve("normal").resolve("chapters").resolve("gt_ch.snbt");
        java.nio.file.Files.createDirectories(ftbCh.getParent());
        String ftbSnbt = "{ title: \"GTQT Age\", quests: [ { id: \"deadbeef\", title: \"Configure Circuit\", "
                + "tasks: [ { uid: \"1\", type: \"item\", item: { id: \"gtqtcore:meta_item\", Damage: 42s, Count: 3b, tag: { Configuration: 5 } } } ] } ] }";
        java.nio.file.Files.write(ftbCh, ftbSnbt.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String ftbSearch = com.justenoughagents.agent.QuestBookReader.searchQuests(gameDir, "configure circuit", 10);
        assertTrue("FTB Quests 1.12.2 must preserve GT addon @meta, NBT, and count: " + ftbSearch,
                ftbSearch.contains("gtqtcore:meta_item@42{Configuration:5} x3"));

        // 3. HQM 1.12.2 GT item with damage, amount, and nbt
        Path hqmSet = gameDir.resolve("config").resolve("hqm").resolve("default").resolve("sets").resolve("gt_hqm.json");
        java.nio.file.Files.createDirectories(hqmSet.getParent());
        String hqmJson = "{\"name\":\"GT Tools\",\"quests\":[{\"uuid\":\"hqm-gt-1\",\"name\":\"Steel Wrench\","
                + "\"tasks\":[{\"items\":[{\"required\":2,\"item\":{\"id\":\"gregtech:meta_tool\",\"damage\":12,\"nbt\":{\"GT.Tool\":{\"Material\":\"steel\"}}}}]}]}]}";
        java.nio.file.Files.write(hqmSet, hqmJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String hqmSearch = com.justenoughagents.agent.QuestBookReader.searchQuests(gameDir, "steel wrench", 10);
        assertTrue("HQM must preserve GT @meta, NBT, and count: " + hqmSearch,
                hqmSearch.contains("gregtech:meta_tool@12{GT.Tool={Material=\"steel\"}} x2"));
    }

    @Test
    public void testGregTechNbtKeysWildcardSafetyAndCraftingTreeIsolation() {
        // 1. Addon detection
        assertTrue(com.justenoughagents.compat.GregTechMetaItemSupport.isGregTechOrAddonId("gregtech:meta_item_1@127"));
        assertTrue(com.justenoughagents.compat.GregTechMetaItemSupport.isGregTechOrAddonId("gtadditions:ga_meta_item@32001"));
        assertTrue(com.justenoughagents.compat.GregTechMetaItemSupport.isGregTechOrAddonId("gcym:large_multiblock_casing@0"));
        assertTrue(com.justenoughagents.compat.GregTechMetaItemSupport.isGregTechOrAddonId("gtqtcore:meta_item@4"));
        assertTrue(com.justenoughagents.compat.GregTechMetaItemSupport.isGregTechOrAddonId("gtfo:gtfo_meta_item@1"));
        assertTrue(com.justenoughagents.compat.GregTechMetaItemSupport.isGregTechOrAddonId("nomilabs:meta_item@12"));
        assertTrue(com.justenoughagents.compat.GregTechMetaItemSupport.isGregTechOrAddonId("susy:meta_item@5"));
        assertFalse(com.justenoughagents.compat.GregTechMetaItemSupport.isGregTechOrAddonId("minecraft:iron_ingot"));

        // 2. Serialized ItemStack NBT key extraction (exact ItemStack.writeToNBT format)
        net.minecraft.nbt.NBTTagCompound cfg1 = new net.minecraft.nbt.NBTTagCompound();
        cfg1.setString("id", "gregtech:meta_item_1");
        cfg1.setShort("Damage", (short) 461);
        net.minecraft.nbt.NBTTagCompound cfg1Tag = new net.minecraft.nbt.NBTTagCompound();
        cfg1Tag.setInteger("Configuration", 1);
        cfg1.setTag("tag", cfg1Tag);

        net.minecraft.nbt.NBTTagCompound cfg2 = new net.minecraft.nbt.NBTTagCompound();
        cfg2.setString("id", "gregtech:meta_item_1");
        cfg2.setShort("Damage", (short) 461);
        net.minecraft.nbt.NBTTagCompound cfg2Tag = new net.minecraft.nbt.NBTTagCompound();
        cfg2Tag.setInteger("Configuration", 2);
        cfg2.setTag("tag", cfg2Tag);

        String kCfg1 = com.justenoughagents.compat.GregTechMetaItemSupport.itemKeyFromNbt(cfg1);
        String kCfg2 = com.justenoughagents.compat.GregTechMetaItemSupport.itemKeyFromNbt(cfg2);
        assertEquals("gregtech:meta_item_1@461{Configuration=1}", kCfg1);
        assertEquals("gregtech:meta_item_1@461{Configuration=2}", kCfg2);
        assertFalse("Same registry ID + meta with different Configuration NBT must not collide", kCfg1.equals(kCfg2));

        // JSON formatting produces byte-for-byte identical key as NBTTagCompound
        com.google.gson.JsonObject cfg2Json = new com.google.gson.JsonParser()
                .parse("{\"Configuration:3\":2}").getAsJsonObject();
        assertEquals(kCfg2, com.justenoughagents.compat.GregTechMetaItemSupport.formatItemKeyFromJson(
                "gregtech:meta_item_1", 461, cfg2Json));

        // Volatile wear/charge stripped while material identity is preserved
        net.minecraft.nbt.NBTTagCompound steelFresh = new net.minecraft.nbt.NBTTagCompound();
        steelFresh.setString("id", "gregtech:meta_tool");
        steelFresh.setShort("Damage", (short) 12);
        net.minecraft.nbt.NBTTagCompound stFreshTag = new net.minecraft.nbt.NBTTagCompound();
        net.minecraft.nbt.NBTTagCompound stFreshTool = new net.minecraft.nbt.NBTTagCompound();
        stFreshTool.setString("Material", "steel");
        stFreshTool.setInteger("Damage", 0);
        stFreshTag.setTag("GT.Tool", stFreshTool);
        steelFresh.setTag("tag", stFreshTag);

        net.minecraft.nbt.NBTTagCompound steelWornCharged = new net.minecraft.nbt.NBTTagCompound();
        steelWornCharged.setString("id", "gregtech:meta_tool");
        steelWornCharged.setShort("Damage", (short) 12);
        net.minecraft.nbt.NBTTagCompound stWornTag = new net.minecraft.nbt.NBTTagCompound();
        net.minecraft.nbt.NBTTagCompound stWornTool = new net.minecraft.nbt.NBTTagCompound();
        stWornTool.setString("Material", "steel");
        stWornTool.setInteger("Damage", 88);
        stWornTag.setTag("GT.Tool", stWornTool);
        stWornTag.setLong("Charge", 9000L);
        steelWornCharged.setTag("tag", stWornTag);

        net.minecraft.nbt.NBTTagCompound bronzeTool = new net.minecraft.nbt.NBTTagCompound();
        bronzeTool.setString("id", "gregtech:meta_tool");
        bronzeTool.setShort("Damage", (short) 12);
        net.minecraft.nbt.NBTTagCompound brTag = new net.minecraft.nbt.NBTTagCompound();
        net.minecraft.nbt.NBTTagCompound brTool = new net.minecraft.nbt.NBTTagCompound();
        brTool.setString("Material", "bronze");
        brTag.setTag("GT.Tool", brTool);
        bronzeTool.setTag("tag", brTag);

        String kSteelFresh = com.justenoughagents.compat.GregTechMetaItemSupport.itemKeyFromNbt(steelFresh);
        String kSteelWorn = com.justenoughagents.compat.GregTechMetaItemSupport.itemKeyFromNbt(steelWornCharged);
        String kBronze = com.justenoughagents.compat.GregTechMetaItemSupport.itemKeyFromNbt(bronzeTool);
        assertEquals("Worn/charged GT tool must keep same identity key as fresh tool", kSteelFresh, kSteelWorn);
        assertFalse("Steel and bronze GT tools sharing id@12 must not collide", kSteelFresh.equals(kBronze));

        // GT addon Fluid NBT distinction
        net.minecraft.nbt.NBTTagCompound oxyNbt = new net.minecraft.nbt.NBTTagCompound();
        oxyNbt.setString("id", "gtadditions:ga_meta_item");
        oxyNbt.setShort("Damage", (short) 10);
        net.minecraft.nbt.NBTTagCompound oxyTag = new net.minecraft.nbt.NBTTagCompound();
        net.minecraft.nbt.NBTTagCompound oxyFluid = new net.minecraft.nbt.NBTTagCompound();
        oxyFluid.setString("FluidName", "oxygen");
        oxyFluid.setInteger("Amount", 1000);
        oxyTag.setTag("Fluid", oxyFluid);
        oxyNbt.setTag("tag", oxyTag);

        net.minecraft.nbt.NBTTagCompound nitNbt = new net.minecraft.nbt.NBTTagCompound();
        nitNbt.setString("id", "gtadditions:ga_meta_item");
        nitNbt.setShort("Damage", (short) 10);
        net.minecraft.nbt.NBTTagCompound nitTag = new net.minecraft.nbt.NBTTagCompound();
        net.minecraft.nbt.NBTTagCompound nitFluid = new net.minecraft.nbt.NBTTagCompound();
        nitFluid.setString("FluidName", "nitrogen");
        nitFluid.setInteger("Amount", 1000);
        nitTag.setTag("Fluid", nitFluid);
        nitNbt.setTag("tag", nitTag);

        String kOxy = com.justenoughagents.compat.GregTechMetaItemSupport.itemKeyFromNbt(oxyNbt);
        String kNit = com.justenoughagents.compat.GregTechMetaItemSupport.itemKeyFromNbt(nitNbt);
        assertFalse("Oxygen and Nitrogen cells sharing id@10 must not collide", kOxy.equals(kNit));

        // 3. Wildcard safety & parseItemKey / normalizeQueryToItemKey preserving @* and {nbt}
        net.minecraft.nbt.NBTTagCompound meta0 = new net.minecraft.nbt.NBTTagCompound();
        meta0.setString("id", "gregtech:meta_item_1");
        meta0.setShort("Damage", (short) 0);
        net.minecraft.nbt.NBTTagCompound wildcard = new net.minecraft.nbt.NBTTagCompound();
        wildcard.setString("id", "gregtech:meta_item_1");
        wildcard.setShort("Damage", (short) net.minecraftforge.oredict.OreDictionary.WILDCARD_VALUE);
        String kMeta0 = com.justenoughagents.compat.GregTechMetaItemSupport.itemKeyFromNbt(meta0);
        String kWild = com.justenoughagents.compat.GregTechMetaItemSupport.itemKeyFromNbt(wildcard);
        assertEquals("gregtech:meta_item_1@0", kMeta0);
        assertEquals("gregtech:meta_item_1@*", kWild);
        assertFalse("Wildcard GT key must not collapse into meta 0", kMeta0.equals(kWild));

        assertEquals("gregtech:meta_item_1@461{Configuration=2}",
                com.justenoughagents.compat.GregTechMetaItemSupport.normalizeQueryToItemKey("gregtech:meta_item_1:461{Configuration=2}"));
        assertEquals("gregtech:meta_item_1@*",
                com.justenoughagents.compat.GregTechMetaItemSupport.normalizeQueryToItemKey("gregtech:meta_item_1@*"));
        com.justenoughagents.compat.GregTechMetaItemSupport.ParsedItemKey parsed =
                com.justenoughagents.compat.GregTechMetaItemSupport.parseItemKey(kCfg2);
        assertEquals("gregtech:meta_item_1", parsed.registryName());
        assertEquals(461, parsed.meta());
        assertTrue(parsed.hasNbt());
        assertEquals("{Configuration=2}", parsed.nbtKey());

        // 4. CraftingTreeSolver isolates GT/addon NBT keys across recursion, storage subtraction, cycle guard, and ASCII output
        final Map<String, List<RecipeData.RecipeEntry>> db = new HashMap<String, List<RecipeData.RecipeEntry>>();
        db.put(kCfg2, Collections.singletonList(new RecipeData.RecipeEntry(
                "gregtech:configure_2", kCfg2, 1,
                RecipeData.RecipeCategory.CRAFTING, "GT config",
                Arrays.asList(
                        new RecipeData.IngredientSlot(Collections.singletonList(kCfg1), 1, "Circuit Cfg 1"),
                        new RecipeData.IngredientSlot(Collections.singletonList(kOxy), 3, "Oxygen Cell")
                )
        )));
        RecipeData.RecipeSource src = new RecipeData.RecipeSource() {
            @Override public List<RecipeData.RecipeEntry> findRecipesForOutput(String id) {
                List<RecipeData.RecipeEntry> l = db.get(id);
                return l == null ? Collections.<RecipeData.RecipeEntry>emptyList() : l;
            }
            @Override public String resolveDisplayName(String id) {
                if (kCfg2.equals(id)) return "Programmed Circuit";
                if (kCfg1.equals(id)) return "Programmed Circuit";
                if (kOxy.equals(id)) return "Oxygen Cell";
                return id;
            }
        };
        Map<String, Long> storage = new HashMap<String, Long>();
        storage.put(kCfg1, 1L);
        storage.put(kNit, 64L); // wrong fluid sharing same id@10 — must NOT satisfy Oxygen!
        storage.put(kOxy, 1L);  // only 1 oxygen available -> missing 2!

        CraftingTreeSolver solver = new CraftingTreeSolver(src);
        CraftingTreeResult res = solver.solve(kCfg2, 1, storage, null);
        assertFalse("Converting Cfg 1 -> Cfg 2 must not be flagged as a cycle", res.getRoot().cycleDetected());
        boolean foundOxyLine = false;
        for (CraftingTreeResult.RawMaterialLine line : res.getRawMaterials()) {
            if (kOxy.equals(line.itemId())) {
                foundOxyLine = true;
                assertEquals(3L, line.totalRequired());
                assertEquals(1L, line.availableInStorage());
                assertEquals("Nitrogen cell must not subtract from Oxygen cell", 2L, line.missing());
            }
        }
        assertTrue("Oxygen Cell raw material line must exist with full NBT key", foundOxyLine);
        String ascii = res.toAsciiSummary();
        assertTrue("Tree output must preserve full NBT key on nodes: " + ascii, ascii.contains(kCfg2));
        assertTrue("Tree output must preserve Oxygen NBT key: " + ascii, ascii.contains(kOxy));

        // 5. Defense-in-depth strict GT key matching rejects bare, wildcard, wrong-meta, and wrong-NBT recipes
        assertTrue(com.justenoughagents.compat.GregTechMetaItemSupport.keysMatchForGt(kCfg2, kCfg2));
        assertFalse(com.justenoughagents.compat.GregTechMetaItemSupport.keysMatchForGt(kCfg2, "gregtech:meta_item_1"));
        assertFalse(com.justenoughagents.compat.GregTechMetaItemSupport.keysMatchForGt(kCfg2, kWild));
        assertFalse(com.justenoughagents.compat.GregTechMetaItemSupport.keysMatchForGt(kCfg2, kCfg1));
        assertFalse(com.justenoughagents.compat.GregTechMetaItemSupport.keysMatchForGt(kOxy, kNit));

        // Custom RecipeSource returning mismatched bare/wildcard/wrong-NBT recipes must be rejected by CraftingTreeSolver
        final RecipeData.RecipeEntry badBare = new RecipeData.RecipeEntry(
                "gregtech:bad_bare", "gregtech:meta_item_1", 1, RecipeData.RecipeCategory.CRAFTING, "bad",
                Collections.singletonList(new RecipeData.IngredientSlot(Collections.singletonList("minecraft:dirt"), 99, "Dirt")));
        final RecipeData.RecipeEntry badWild = new RecipeData.RecipeEntry(
                "gregtech:bad_wild", kWild, 1, RecipeData.RecipeCategory.CRAFTING, "bad",
                Collections.singletonList(new RecipeData.IngredientSlot(Collections.singletonList("minecraft:sand"), 99, "Sand")));
        final RecipeData.RecipeEntry badWrongNbt = new RecipeData.RecipeEntry(
                "gregtech:bad_nbt", kCfg1, 1, RecipeData.RecipeCategory.CRAFTING, "bad",
                Collections.singletonList(new RecipeData.IngredientSlot(Collections.singletonList("minecraft:cobblestone"), 99, "Cobble")));
        CraftingTreeSolver strictSolver = new CraftingTreeSolver(new RecipeData.RecipeSource() {
            @Override public List<RecipeData.RecipeEntry> findRecipesForOutput(String id) {
                return Arrays.asList(badBare, badWild, badWrongNbt);
            }
            @Override public String resolveDisplayName(String id) { return id; }
        });
        CraftingTreeResult strictRes = strictSolver.solve(kCfg2, 1, Collections.<String, Long>emptyMap(), null);
        assertTrue("Mismatched GT recipes must be rejected leaving target as raw leaf",
                strictRes.getRoot().children().isEmpty() && "raw".equals(strictRes.getRoot().recipeType()));
    }
}
