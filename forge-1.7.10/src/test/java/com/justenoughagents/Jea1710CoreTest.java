package com.justenoughagents;

import com.google.gson.JsonObject;
import com.justenoughagents.agent.AgentOrchestrator;
import com.justenoughagents.agent.AgentTool;
import com.justenoughagents.agent.JeaToolRegistry;
import com.justenoughagents.agent.Modpack1710Inspector;
import com.justenoughagents.agent.QuestBookReader;
import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.client.gui.RichTextFormatter;
import com.justenoughagents.compat.GregTech5MetaItemSupport;
import com.justenoughagents.config.JeaApiKeyStore;
import com.justenoughagents.config.JeaConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.crafting.CraftingTreeSolver;
import com.justenoughagents.crafting.RecipeData;
import com.justenoughagents.llm.AnthropicClient;
import com.justenoughagents.llm.ContextTokenTracker;
import com.justenoughagents.llm.GeminiClient;
import com.justenoughagents.llm.Java8HttpClient;
import com.justenoughagents.llm.LlmClient;
import com.justenoughagents.llm.LlmErrorTranslator;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.llm.OpenAiCompatibleClient;
import com.justenoughagents.network.ClientSessionState;
import com.justenoughagents.safety.ActionExecutionMode;
import com.justenoughagents.safety.PathSandbox;
import com.justenoughagents.safety.ScriptSafetyClassifier;
import com.justenoughagents.storage.StorageAggregator;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.net.ssl.SSLSocketFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure Java 8 JUnit 4 test suite for Minecraft 1.7.10 Forge port.
 */
public class Jea1710CoreTest {
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testHardenedTls1710SocketFactoryLoadsModernRoots() {
        SSLSocketFactory sf = Java8HttpClient.getHardenedSocketFactory();
        assertNotNull("Hardened TLS 1.2/1.3 socket factory must initialize", sf);
        assertEquals("Tls1710SocketFactory", sf.getClass().getSimpleName());
        assertNotNull(Java8HttpClient.class.getResourceAsStream("/assets/justenoughagents/certs/modern_roots.pem"));
    }

    @Test
    public void testSslErrorClassification() {
        assertEquals(LlmErrorTranslator.ErrorCategory.SSL_TLS,
                LlmErrorTranslator.classify("javax.net.ssl.SSLHandshakeException: PKIX path building failed", null));
        assertEquals(LlmErrorTranslator.ErrorCategory.REGION_BLOCKED,
                LlmErrorTranslator.classify("User location is not supported for the API use.", null));
        assertEquals(LlmErrorTranslator.ErrorCategory.NOT_PLUGGED,
                LlmErrorTranslator.classify(null, null));
    }

    @Test
    public void testActionExecutionModeThreeTiers() {
        assertFalse(ActionExecutionMode.ASK.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.SAFE));
        assertTrue(ActionExecutionMode.AUTO_SAFE.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.SAFE));
        assertFalse(ActionExecutionMode.AUTO_SAFE.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.MODERATE));
        assertTrue(ActionExecutionMode.TURBO.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.HIGH_RISK));
    }

    @Test
    public void testGregTech5MetaItemsAndMultiblockCore() {
        GregTech5MetaItemSupport.ParsedItemKey parsed =
                GregTech5MetaItemSupport.parseItemKey("gregtech:gt.metaitem.01@17305");
        assertEquals("gregtech:gt.metaitem.01", parsed.registryName());
        assertEquals(17305, parsed.meta());
        assertTrue(GregTech5MetaItemSupport.isGregTechCraftingTool("gregtech:gt.metatool.01@12"));

        TargetInspector.TargetInfo ebf = new TargetInspector.TargetInfo(
                false, "gregtech:gt.blockmachines@1000", "Electric Blast Furnace", "gregtech",
                true, 10, 64, 10, Collections.<String>emptyList(),
                "GT5 MetaTileEntity: blastfurnace (ID=1000) [Multiblock INCOMPLETE] | Tier=LV", null
        );
        assertTrue(TargetInspector.isLikelyMultiblockCore(ebf));

        // Verify distinct GT5 MetaItems do not collide in CraftingTreeSolver
        final Map<String, List<RecipeData.RecipeEntry>> db = new HashMap<String, List<RecipeData.RecipeEntry>>();
        db.put("gregtech:gt.metaitem.01@32600", Collections.singletonList(new RecipeData.RecipeEntry(
                "gt5:lv_motor", "gregtech:gt.metaitem.01@32600", 1,
                RecipeData.RecipeCategory.CRAFTING, "crafting",
                Arrays.asList(
                        new RecipeData.IngredientSlot(Collections.singletonList("gregtech:gt.metaitem.01@17305"), 2, "Steel Plate"),
                        new RecipeData.IngredientSlot(Collections.singletonList("gregtech:gt.metatool.01@12"), 1, "GT Wrench")
                )
        )));
        RecipeData.RecipeSource src = new RecipeData.RecipeSource() {
            @Override public List<RecipeData.RecipeEntry> findRecipesForOutput(String id) {
                List<RecipeData.RecipeEntry> l = db.get(id);
                return l == null ? Collections.<RecipeData.RecipeEntry>emptyList() : l;
            }
            @Override public String resolveDisplayName(String id) { return id; }
        };
        CraftingTreeResult res = new CraftingTreeSolver(src).solve("gregtech:gt.metaitem.01@32600", 1, Collections.<String, Long>emptyMap(), null);
        boolean hasPlate = false;
        for (CraftingTreeResult.RawMaterialLine line : res.getRawMaterials()) {
            if ("gregtech:gt.metaitem.01@17305".equals(line.itemId())) hasPlate = true;
        }
        assertTrue(hasPlate);
    }

    @Test
    public void testBetterQuestingAndGt5Worldgen() throws Exception {
        Path gameDir = tempFolder.newFolder("mc1710").toPath();
        Path bqDir = gameDir.resolve("config").resolve("betterquesting");
        Files.createDirectories(bqDir);
        String bqJson = "{\"questDatabase:9\":{\"0:10\":{\"questID:3\":7,\"properties:10\":{\"betterquesting:10\":{\"name:8\":\"Steam Age\",\"desc:8\":\"Craft a Bronze Blast Furnace.\"}}}}}";
        Files.write(bqDir.resolve("DefaultQuests.json"), bqJson.getBytes(StandardCharsets.UTF_8));
        assertTrue(QuestBookReader.searchQuests(gameDir, "steam", 10).contains("Steam Age"));

        Path gtDir = gameDir.resolve("config").resolve("GregTech");
        Files.createDirectories(gtDir);
        Files.write(gtDir.resolve("WorldGeneration.cfg"), "ore.mix.copper {\n    B:Enabled=true\n}\n".getBytes(StandardCharsets.UTF_8));
        assertTrue(Modpack1710Inspector.inspectWorldgen(gameDir, "copper", 10).contains("GT5 WorldGen"));
        assertEquals("jeaApi_PRIVITE_DO_NOT_SHARE", JeaApiKeyStore.FILE_NAME);
        Path sandbox = tempFolder.newFolder("sb").toPath();
        assertTrue(PathSandbox.resolveSafePath(sandbox, "miner", ".lua").toString().endsWith("miner.lua"));
    }

    @Test
    public void testMarkdownEmojiAndInlineItemIds() {
        String h1 = RichTextFormatter.formatMarkdownLine("# Heading");
        assertTrue(h1.contains("\u00A7b\u00A7l") && h1.contains("Heading"));
        String bullet = RichTextFormatter.formatMarkdownLine("- Craft **Steel** with *LV* `gregtech:gt.metaitem.01@17305` \u2705");
        assertTrue(bullet.contains("\u2022"));
        assertTrue(bullet.contains("\u00A7f\u00A7lSteel"));
        assertTrue(bullet.contains("\u00A7e\u00A7oLV"));
        assertTrue(bullet.contains("\u00A7bgregtech:gt.metaitem.01@17305"));
        assertTrue(bullet.contains("[OK]"));

        // Surrogate emoji stripped safely (no stray surrogates)
        String clean = RichTextFormatter.sanitizeEmojis("Hello \uD83E\uDD16 World");
        for (int i = 0; i < clean.length(); i++) {
            assertFalse("No stray surrogates allowed in 1.7.10 font text", Character.isSurrogate(clean.charAt(i)));
        }

        List<String> ids = RichTextFormatter.extractItemIds(
                "Use `minecraft:piston` and gregtech:gt.metaitem.01@17305, not https://example.com:8080");
        assertTrue(ids.contains("minecraft:piston"));
        assertTrue(ids.contains("gregtech:gt.metaitem.01@17305"));
        assertFalse(ids.contains("https://example.com"));

        // Verify §-format codes from Markdown never get swallowed into modid, and [item:...] tags work cleanly
        String formattedCode = RichTextFormatter.formatMarkdownLine("Craft `minecraft:piston` now");
        List<String> codeIds = RichTextFormatter.extractItemIds(formattedCode);
        assertEquals(Collections.singletonList("minecraft:piston"), codeIds);

        String formattedBold = RichTextFormatter.formatMarkdownLine("Need **minecraft:piston** and [item:minecraft:diamond] + [item:gregtech:gt.metaitem.01@17305]");
        List<String> boldAndTagIds = RichTextFormatter.extractItemIds(formattedBold);
        assertEquals(Arrays.asList("minecraft:piston", "minecraft:diamond", "gregtech:gt.metaitem.01@17305"), boldAndTagIds);
        assertFalse(boldAndTagIds.contains("lminecraft:piston"));
        assertFalse(boldAndTagIds.contains("item:minecraft"));

        // Verify resolved item mentions render [icon] <displayName> and hide raw tags, while unresolved mentions stay untouched
        final Map<String, String> fakeRegistry = new HashMap<String, String>();
        fakeRegistry.put("minecraft:piston", "Piston");
        fakeRegistry.put("minecraft:diamond", "Diamond");
        fakeRegistry.put("gregtech:gt.metaitem.01@17305", "Steel Plate");
        RichTextFormatter.ItemNameResolver resolver = new RichTextFormatter.ItemNameResolver() {
            @Override
            public String resolveDisplayName(String itemId) {
                return fakeRegistry.get(itemId);
            }
        };

        String mixedRaw = "Use [item:gregtech:gt.metaitem.01@17305], `minecraft:piston`, **minecraft:diamond**, bare minecraft:piston, and [item:fake:nope] / fake:missing";
        String mixedFmt = RichTextFormatter.formatMarkdownLine(mixedRaw);
        String preview = RichTextFormatter.renderResolvedPreview(mixedFmt, resolver);
        assertTrue(preview.contains("[icon] Steel Plate"));
        assertTrue(preview.contains("\u00A7b[icon] Piston\u00A7r"));
        assertTrue(preview.contains("\u00A7f\u00A7l[icon] Diamond\u00A7r"));
        assertFalse("Raw [item:...] tag must be hidden when resolved", preview.contains("[item:gregtech:gt.metaitem.01@17305]"));
        assertFalse("Raw modid:name must be hidden when resolved", preview.contains("minecraft:piston"));
        assertFalse("Raw modid:name must be hidden when resolved", preview.contains("minecraft:diamond"));
        assertTrue("Unresolved [item:...] tag must remain untouched", preview.contains("[item:fake:nope]"));
        assertTrue("Unresolved bare id must remain untouched", preview.contains("fake:missing"));

        // Verify line wrapping measures iconAdvance + displayName width (not raw tag length) and never splits tags
        RichTextFormatter.TextWidthMeasurer fixedWidth = new RichTextFormatter.TextWidthMeasurer() {
            @Override
            public int measureWidth(String text) {
                if (text == null) return 0;
                int w = 0;
                for (int i = 0; i < text.length(); i++) {
                    if (text.charAt(i) == '\u00A7' && i + 1 < text.length()) {
                        i++;
                        continue;
                    }
                    w += 6;
                }
                return w;
            }
        };
        String gtLine = "Make [item:gregtech:gt.metaitem.01@17305] now";
        // "Make " (30) + icon (11) + "Steel Plate" (66) + " now" (24) = 131px
        // (Raw tag would have been 222px for the tag alone!)
        int measured = RichTextFormatter.measureRichLineWidth(gtLine, 11, resolver, fixedWidth);
        assertEquals(131, measured);
        List<String> fitsOnOneLine = RichTextFormatter.wrapFormattedLine(gtLine, 140, 11, resolver, fixedWidth);
        assertEquals("Resolved short displayName must fit on 1 line even when raw tag is long", 1, fitsOnOneLine.size());
        List<String> wrapsCleanly = RichTextFormatter.wrapFormattedLine(gtLine, 115, 11, resolver, fixedWidth);
        assertEquals(2, wrapsCleanly.size());
        assertTrue("Atomic item tag must not be split across lines", wrapsCleanly.get(0).contains("[item:gregtech:gt.metaitem.01@17305]"));
        for (String wLine : wrapsCleanly) {
            assertTrue("Wrapped line must fit within maxWidth",
                    RichTextFormatter.measureRichLineWidth(wLine, 11, resolver, fixedWidth) <= 115);
        }
    }

    @Test
    public void testMobTagHidingAndEntityResolution1710() {
        final Map<String, String> fakeItems = new HashMap<String, String>();
        fakeItems.put("minecraft:piston", "Piston");
        fakeItems.put("minecraft:diamond_sword", "Diamond Sword");

        final Map<String, String> fakeEntityKeys = new LinkedHashMap<String, String>();
        fakeEntityKeys.put("Zombie", "Zombie");
        fakeEntityKeys.put("Creeper", "Creeper");
        fakeEntityKeys.put("CaveSpider", "Cave Spider");
        fakeEntityKeys.put("PigZombie", "Zombie Pigman");
        fakeEntityKeys.put("TwilightForest.Naga", "Naga");

        RichTextFormatter.ItemNameResolver itemResolver = new RichTextFormatter.ItemNameResolver() {
            @Override
            public String resolveDisplayName(String itemId) {
                return fakeItems.get(itemId);
            }
        };
        RichTextFormatter.EntityNameResolver entityResolver = new RichTextFormatter.EntityNameResolver() {
            @Override
            public String resolveEntityName(String entityId) {
                String matched = RichTextFormatter.matchRegisteredEntityKey(entityId, fakeEntityKeys.keySet());
                return matched != null ? fakeEntityKeys.get(matched) : null;
            }
        };

        // Direct 1.7.10 EntityList key matching (vanilla + modded + aliases, rejecting wrong namespaces)
        assertEquals("Zombie", RichTextFormatter.matchRegisteredEntityKey("minecraft:zombie", fakeEntityKeys.keySet()));
        assertEquals("Creeper", RichTextFormatter.matchRegisteredEntityKey("minecraft:creeper", fakeEntityKeys.keySet()));
        assertEquals("CaveSpider", RichTextFormatter.matchRegisteredEntityKey("minecraft:cave_spider", fakeEntityKeys.keySet()));
        assertEquals("PigZombie", RichTextFormatter.matchRegisteredEntityKey("minecraft:zombie_pigman", fakeEntityKeys.keySet()));
        assertEquals("TwilightForest.Naga", RichTextFormatter.matchRegisteredEntityKey("twilightforest:naga", fakeEntityKeys.keySet()));
        assertEquals("TwilightForest.Naga", RichTextFormatter.matchRegisteredEntityKey("TwilightForest.Naga", fakeEntityKeys.keySet()));
        assertEquals(null, RichTextFormatter.matchRegisteredEntityKey("fake:zombie", fakeEntityKeys.keySet()));
        assertEquals("Brainy Zombie", RichTextFormatter.humanizeEntityKey("Thaumcraft.BrainyZombie"));

        // Mob tags + backtick/bold/bare mob IDs hide raw tags and render ONLY localized name (no [icon]),
        // while item mentions still render [icon] <displayName> and unresolved strings stay untouched.
        String raw = "Fight [mob:minecraft:zombie], [entity:TwilightForest.Naga], `minecraft:creeper`, **minecraft:creeper**, "
                + "bare twilightforest:naga with `minecraft:diamond_sword` and [item:minecraft:piston], ignore [mob:fake:ghost] / fake:nope";
        String fmt = RichTextFormatter.formatMarkdownLine(raw);
        String preview = RichTextFormatter.renderResolvedPreview(fmt, itemResolver, entityResolver);

        assertTrue("Expected localized Zombie", preview.contains("Fight Zombie, "));
        assertTrue("Expected localized Naga from [entity:...]", preview.contains("Naga, "));
        assertTrue("Expected localized Creeper in code style", preview.contains("\u00A7bCreeper\u00A7r"));
        assertTrue("Expected localized Creeper in bold style", preview.contains("\u00A7f\u00A7lCreeper\u00A7r"));
        assertTrue("Expected localized Naga from bare modded id", preview.contains("bare Naga with "));
        assertTrue("Item icons must still work for code items", preview.contains("\u00A7b[icon] Diamond Sword\u00A7r"));
        assertTrue("Item icons must still work for [item:...] tags", preview.contains("[icon] Piston"));

        assertFalse("Raw [mob:...] tag must be hidden", preview.contains("[mob:minecraft:zombie]"));
        assertFalse("Raw [entity:...] tag must be hidden", preview.contains("[entity:TwilightForest.Naga]"));
        assertFalse("Raw minecraft:creeper must be hidden", preview.contains("minecraft:creeper"));
        assertFalse("Raw twilightforest:naga must be hidden", preview.contains("twilightforest:naga"));
        assertFalse("Mobs must not render item icon prefix", preview.contains("[icon] Zombie"));
        assertFalse("Mobs must not render item icon prefix", preview.contains("[icon] Creeper"));

        assertTrue("Unresolved [mob:...] must stay untouched", preview.contains("[mob:fake:ghost]"));
        assertTrue("Unresolved bare string must stay untouched", preview.contains("fake:nope"));

        // Verify width measurement & wrapping use clean mob name width (no iconAdvance)
        RichTextFormatter.TextWidthMeasurer fixedWidth = new RichTextFormatter.TextWidthMeasurer() {
            @Override
            public int measureWidth(String text) {
                if (text == null) return 0;
                int w = 0;
                for (int i = 0; i < text.length(); i++) {
                    if (text.charAt(i) == '\u00A7' && i + 1 < text.length()) {
                        i++;
                        continue;
                    }
                    w += 6;
                }
                return w;
            }
        };
        String mobLine = "Beware [mob:minecraft:zombie]!";
        // "Beware " (42) + "Zombie" (36) + "!" (6) = 84px (no iconAdvance, no raw tag width)
        assertEquals(84, RichTextFormatter.measureRichLineWidth(mobLine, 11, itemResolver, entityResolver, fixedWidth));
        List<String> singleLine = RichTextFormatter.wrapFormattedLine(mobLine, 90, 11, itemResolver, entityResolver, fixedWidth);
        assertEquals(1, singleLine.size());

        // Verify TargetInfo.toShortSummary() omits raw entity ID for entities
        TargetInspector.TargetInfo zombieTarget = new TargetInspector.TargetInfo(
                true, "EntityZombie", "Zombie", "entity", true, 5, 64, -3,
                Collections.<String>emptyList(), "", null);
        String entitySummary = zombieTarget.toShortSummary();
        assertTrue(entitySummary.contains("Entity: Zombie"));
        assertFalse("Entity short summary must not expose raw entity ID", entitySummary.contains("EntityZombie"));
    }

    @Test
    public void testSystemPromptMaxStepsAndZeroDuplicateTools() {
        assertEquals(20, AgentOrchestrator.DEFAULT_MAX_STEPS);
        assertEquals(20, AgentOrchestrator.MAX_AGENT_STEPS);
        assertEquals(20, JeaConfig.maxAgentSteps);
        assertEquals(6, JeaConfig.nextMaxAgentSteps(20));
        assertEquals(10, JeaConfig.nextMaxAgentSteps(6));
        assertEquals(15, JeaConfig.nextMaxAgentSteps(10));
        assertEquals(20, JeaConfig.nextMaxAgentSteps(15));
        assertTrue(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("1.7.10"));
        assertFalse(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("1.12.2"));
        assertTrue(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("NEI"));
        assertTrue(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("stock_summary"));
        assertTrue(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("FairPlay"));

        List<AgentTool> tools = JeaToolRegistry.buildDefaultTools(null, null, 16, 25);
        Set<String> seen = new HashSet<String>();
        for (AgentTool t : tools) {
            String name = t.definition().name();
            assertTrue("Duplicate tool name detected: " + name, seen.add(name));
        }
        assertTrue("stock_summary must be registered", seen.contains("stock_summary"));
        assertTrue("type_in_text_bar must be registered", seen.contains("type_in_text_bar"));
        assertTrue("read_other_chats must be registered", seen.contains("read_other_chats"));
        assertTrue("System prompt must mention read_other_chats", AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("read_other_chats"));
    }

    @Test
    public void testStockSummaryCapAndSourcePriority() {
        Map<String, Long> totals = new LinkedHashMap<String, Long>();
        Map<String, Map<String, Long>> byItem = new LinkedHashMap<String, Map<String, Long>>();
        for (int i = 0; i < 80; i++) {
            String key = "minecraft:item_" + i;
            totals.put(key, (long) (100 - i));
            Map<String, Long> src = new LinkedHashMap<String, Long>();
            src.put("Player Inventory", 10L);
            src.put("AE2 ME Network", (long) (80 - i));
            src.put("Nearby Containers", 10L);
            byItem.put(key, src);
        }
        StorageAggregator.StorageSnapshot snap = new StorageAggregator.StorageSnapshot(
                totals, byItem, Arrays.asList("Player Inventory", "AE2 ME Network", "Nearby Containers"));

        String defSummary = StorageAggregator.summarizeStock(snap, "", 0);
        assertTrue(defSummary.contains("showing up to 30"));
        assertTrue(defSummary.contains("AE2 ME Network"));
        assertTrue(defSummary.contains("Nearby Chests"));
        assertTrue(defSummary.indexOf("AE2 ME Network") < defSummary.indexOf("Nearby Chests"));
        assertTrue(defSummary.contains("+50 more items omitted"));

        String cappedSummary = StorageAggregator.summarizeStock(snap, "", 999);
        assertTrue(cappedSummary.contains("showing up to 60"));
        assertTrue(cappedSummary.contains("+20 more items omitted"));
    }

    @Test
    public void testShortSightSummaryAndMultiProviderThinkingAndDrafts() throws Exception {
        TargetInspector.TargetInfo target = new TargetInspector.TargetInfo(
                false, "gregtech:gt.blockmachines@1000", "Electric Blast Furnace", "gregtech",
                true, 10, 64, 10, Arrays.asList("machineEBF", "gtMultiblock"),
                "{hugeNbtPayload:12345}", null);
        String shortSummary = target.toShortSummary();
        assertTrue(shortSummary.contains("Electric Blast Furnace"));
        assertFalse("Short summary must not dump raw NBT", shortSummary.contains("hugeNbtPayload"));
        assertTrue("Full inspect_target context retains NBT", target.toPromptContext().contains("hugeNbtPayload"));

        // OpenAI / DeepSeek / Grok / Kimi reasoning_content
        LlmModels.LlmResponse oaResp = new OpenAiCompatibleClient().parseResponseBody(
                "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"Done\",\"reasoning_content\":\"Step 1: check recipe\"}}]}");
        assertEquals("Done", oaResp.text());
        assertEquals("Step 1: check recipe", oaResp.thinking());

        // Gemini thought part
        LlmModels.LlmResponse gemResp = new GeminiClient().parseResponseBody(
                "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"thought\":true,\"text\":\"Thinking about GT5\"},{\"text\":\"Use steel plates.\"}]}}]}");
        assertEquals("Use steel plates.", gemResp.text());
        assertEquals("Thinking about GT5", gemResp.thinking());

        // Anthropic thinking block
        LlmModels.LlmResponse antResp = new AnthropicClient().parseResponseBody(
                "{\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"thinking\",\"thinking\":\"Checking OreDict\"},{\"type\":\"text\",\"text\":\"Use plateSteel.\"}]}");
        assertEquals("Use plateSteel.", antResp.text());
        assertEquals("Checking OreDict", antResp.thinking());

        // Draft persistence & Show Thinking default
        assertTrue(JeaConfig.showThinking);
        ClientSessionState.getInstance().setDraftChatText("unsent draft message");
        assertEquals("unsent draft message", ClientSessionState.getInstance().getDraftChatText());
        ClientSessionState.getInstance().setDraftChatText("");
    }

    @Test
    public void testModelContextLimitsAndTokenUsageTracking() throws Exception {
        // Per-model context limits
        assertEquals(1000000, ContextTokenTracker.maxContextTokens(LlmProviderType.GEMINI, "gemini-4-hydrogen"));
        assertEquals(1000000, ContextTokenTracker.maxContextTokens(LlmProviderType.DEEPSEEK, "deepseek-flash"));
        assertEquals(1000000, ContextTokenTracker.maxContextTokens(LlmProviderType.GROK, "grok-4.3"));
        assertEquals(1000000, ContextTokenTracker.maxContextTokens(LlmProviderType.KIMI, "k3.1-pro-highspeed"));
        assertEquals(500000, ContextTokenTracker.maxContextTokens(LlmProviderType.GROK, "grok-4.7"));
        assertEquals(256000, ContextTokenTracker.maxContextTokens(LlmProviderType.OPENAI, "gpt-6-luna"));
        assertEquals(200000, ContextTokenTracker.maxContextTokens(LlmProviderType.ANTHROPIC, "claude-sonnet-5-5"));
        assertEquals(32768, ContextTokenTracker.maxContextTokens(LlmProviderType.CUSTOM_OPENAI, "qwen3:8b"));
        assertEquals(128000, ContextTokenTracker.maxContextTokens(LlmProviderType.MCP_AGENT, "mcp-agent"));
        assertEquals(128000, ContextTokenTracker.maxContextTokens(null, "unknown-model"));

        // Color coding thresholds: green <65%, amber 65-84%, red >=85%
        assertEquals(ContextTokenTracker.COLOR_GREEN, ContextTokenTracker.usageColor(640, 1000));
        assertEquals(ContextTokenTracker.COLOR_AMBER, ContextTokenTracker.usageColor(650, 1000));
        assertEquals(ContextTokenTracker.COLOR_AMBER, ContextTokenTracker.usageColor(840, 1000));
        assertEquals(ContextTokenTracker.COLOR_RED, ContextTokenTracker.usageColor(850, 1000));
        assertEquals("Tokens: 1.5k / 256k", ContextTokenTracker.formatUsageLabel(1500, 256000));
        assertEquals("Tokens: 500k / 1M", ContextTokenTracker.formatUsageLabel(500000, 1000000));

        // Real API usage token capture across OpenAI, Gemini, and Anthropic
        LlmModels.LlmResponse oaResp = new OpenAiCompatibleClient().parseResponseBody(
                "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"Hi\"}}],\"usage\":{\"prompt_tokens\":4321,\"completion_tokens\":12,\"total_tokens\":4333}}");
        assertEquals(4321, ContextTokenTracker.extractPromptTokens(oaResp));

        LlmModels.LlmResponse gemResp = new GeminiClient().parseResponseBody(
                "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"Hi\"}]}}],\"usageMetadata\":{\"promptTokenCount\":5678,\"candidatesTokenCount\":20}}");
        assertEquals(5678, ContextTokenTracker.extractPromptTokens(gemResp));

        LlmModels.LlmResponse antResp = new AnthropicClient().parseResponseBody(
                "{\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"text\",\"text\":\"Hi\"}],\"usage\":{\"input_tokens\":2345,\"output_tokens\":15}}");
        assertEquals(2345, ContextTokenTracker.extractPromptTokens(antResp));

        // Fallback chars/4 estimation vs real API prompt token preference + delta
        List<LlmModels.ChatMessage> hist = Arrays.asList(
                LlmModels.ChatMessage.user("How do I craft a piston?"),
                LlmModels.ChatMessage.assistant("Use 3 planks, 4 cobblestone, 1 iron ingot, 1 redstone.")
        );
        int estimated = ContextTokenTracker.calculateUsedTokens(0, 0, "System prompt text here", hist);
        assertTrue("Estimated tokens must be positive", estimated > 10);

        int withRealUsage = ContextTokenTracker.calculateUsedTokens(4321, 1, "System prompt text here", hist);
        assertEquals(4321 + ContextTokenTracker.estimateMessageTokens(hist.get(1)), withRealUsage);
    }

    @Test
    public void testAutoCompressHandoverAndExtractiveFallback() throws Exception {
        assertTrue("autoCompressChat must default to true", JeaConfig.autoCompressChat);

        // Threshold checks (ON/OFF, 80%, >4 messages)
        assertFalse(ContextTokenTracker.shouldAutoCompress(false, 90000, 100000, 8));
        assertFalse(ContextTokenTracker.shouldAutoCompress(true, 79000, 100000, 8));
        assertFalse(ContextTokenTracker.shouldAutoCompress(true, 90000, 100000, 4));
        assertTrue(ContextTokenTracker.shouldAutoCompress(true, 80000, 100000, 5));

        List<LlmModels.ChatMessage> history = Arrays.asList(
                LlmModels.ChatMessage.user("Old Q1: How do I build a GregTech EBF?"),
                LlmModels.ChatMessage.assistant("Old A1: Use Cupronickel coils and 16 Heat Proof Machine Casings."),
                LlmModels.ChatMessage.user("Old Q2: What voltage tier is needed?"),
                LlmModels.ChatMessage.assistant("Old A2: Two LV energy hatches provide MV 128 EU/t."),
                LlmModels.ChatMessage.user("Recent Q3: Check steel plate recipe"),
                LlmModels.ChatMessage.assistant("Recent A3: Bend 1 Steel Ingot in a Bending Machine."),
                LlmModels.ChatMessage.user("Recent Q4: Check my inventory"),
                LlmModels.ChatMessage.assistant("Recent A4: You have 24 Steel Ingots.")
        );

        // 1. Extractive fallback when LLM throws an IOException
        LlmClient failingClient = new LlmClient() {
            @Override
            public LlmModels.LlmResponse chat(LlmModels.LlmRequest request, java.util.function.Consumer<String> onTokenDelta) throws java.io.IOException {
                throw new java.io.IOException("Simulated network timeout");
            }
        };
        LlmModels.LlmConfig cfg = new LlmModels.LlmConfig(
                LlmProviderType.OPENAI, "https://api.openai.com/v1", "sk-test", "gpt-6-luna", 0.2, 2048, 30);

        ContextTokenTracker.CompressionResult fallbackRes =
                ContextTokenTracker.compressHistory(history, ContextTokenTracker.KEEP_RECENT_MESSAGES, failingClient, cfg);
        assertTrue(fallbackRes.compressed());
        assertFalse(fallbackRes.usedLlm());
        assertEquals(4, fallbackRes.compressedCount());
        assertEquals(5, fallbackRes.messages().size());
        assertEquals(LlmModels.Role.SYSTEM, fallbackRes.messages().get(0).role());
        assertTrue(fallbackRes.messages().get(0).content().startsWith(ContextTokenTracker.HANDOVER_HEADER));
        assertTrue(fallbackRes.messages().get(0).content().contains("GregTech EBF"));
        // Latest 4 messages kept verbatim
        for (int i = 0; i < 4; i++) {
            assertEquals(history.get(4 + i).content(), fallbackRes.messages().get(1 + i).content());
        }

        // 2. LLM summary path when client succeeds
        LlmClient okClient = new LlmClient() {
            @Override
            public LlmModels.LlmResponse chat(LlmModels.LlmRequest request, java.util.function.Consumer<String> onTokenDelta) {
                return new LlmModels.LlmResponse("Goal: Build LV/MV EBF with Cupronickel coils.",
                        Collections.<LlmModels.ToolCall>emptyList(), "stop", Collections.<String, Object>emptyMap());
            }
        };
        ContextTokenTracker.CompressionResult llmRes =
                ContextTokenTracker.compressHistory(history, ContextTokenTracker.KEEP_RECENT_MESSAGES, okClient, cfg);
        assertTrue(llmRes.compressed());
        assertTrue(llmRes.usedLlm());
        assertEquals(5, llmRes.messages().size());
        assertTrue(llmRes.messages().get(0).content().startsWith(ContextTokenTracker.HANDOVER_HEADER));
        assertTrue(llmRes.messages().get(0).content().contains("Cupronickel coils"));
        assertEquals(history.get(7).content(), llmRes.messages().get(4).content());
    }

    @Test
    public void testClearActiveSessionContentAndDedicatedPerChatPersistence() throws Exception {
        Path gameDir = tempFolder.newFolder("mc1710_chats").toPath();
        JeaApiKeyStore.setGameDir(gameDir.toFile());
        ClientSessionState state = ClientSessionState.getInstance();
        state.reloadFromDisk();

        // Populate Chat A
        String chatAId = state.getActiveSessionId();
        state.getActiveSession().title = "EBF Setup";
        state.addMessageToActiveSession(LlmModels.ChatMessage.user("How many Cupronickel coils for EBF?"));
        state.addMessageToActiveSession(LlmModels.ChatMessage.assistant("You need 16 Cupronickel Coils."));
        Path chatAFile = ClientSessionState.resolveSafeChatFile(gameDir, chatAId);
        assertTrue("Chat A dedicated JSON file must exist", Files.isRegularFile(chatAFile));

        // Create Chat B, populate it, set reported tokens, then clear Chat B
        state.createNewSession();
        String chatBId = state.getActiveSessionId();
        assertFalse("New chat must have distinct ID", chatAId.equals(chatBId));
        state.getActiveSession().title = "Ore Processing";
        state.addMessageToActiveSession(LlmModels.ChatMessage.user("Best LV macerator setup?"));
        state.addMessageToActiveSession(LlmModels.ChatMessage.assistant("Pair LV Macerator with Ore Washer."));
        state.getActiveSession().lastReportedPromptTokens = 4200;
        state.getActiveSession().lastReportedHistorySize = 2;

        Path chatBFile = ClientSessionState.resolveSafeChatFile(gameDir, chatBId);
        assertTrue("Chat B dedicated JSON file must exist", Files.isRegularFile(chatBFile));

        // Clear active session (Chat B)
        state.clearActiveSessionContent();
        assertEquals("Active session must stay alive with same ID", chatBId, state.getActiveSessionId());
        assertTrue("Active chat messages must be cleared", state.getChatHistory().isEmpty());
        assertEquals("Reported prompt tokens must reset to 0", 0, state.getActiveSession().lastReportedPromptTokens);
        assertEquals("Reported history size must reset to 0", 0, state.getActiveSession().lastReportedHistorySize);
        assertTrue("Cleared chat JSON file must still exist on disk", Files.isRegularFile(chatBFile));
        ClientSessionState.ChatSession reloadedB = ClientSessionState.loadSessionFromFile(chatBFile);
        assertNotNull(reloadedB);
        assertTrue("Persisted cleared chat JSON must have 0 messages", reloadedB.messages.isEmpty());

        // Reload all sessions from disk and confirm Chat A is untouched
        state.reloadFromDisk();
        state.selectSession(chatAId);
        assertEquals("Chat A must retain its 2 messages", 2, state.getChatHistory().size());
        assertTrue(state.getChatHistory().get(1).content().contains("16 Cupronickel Coils"));

        // Delete Chat B and verify its dedicated JSON file is deleted
        state.deleteSession(chatBId);
        assertFalse("Deleted chat file must be removed from disk", Files.exists(chatBFile));
        assertTrue("Remaining chat A file must still exist", Files.isRegularFile(chatAFile));
    }

    @Test
    public void testReadOtherChatsToolAndPathTraversalRejection() throws Exception {
        Path gameDir = tempFolder.newFolder("mc1710_cross_chat").toPath();
        JeaApiKeyStore.setGameDir(gameDir.toFile());
        ClientSessionState state = ClientSessionState.getInstance();
        state.reloadFromDisk();

        // Chat 1 with 25 messages to also verify max 20 messages / 4000 chars bounding
        String chat1Id = state.getActiveSessionId();
        state.getActiveSession().title = "Steam Turbine Plan";
        for (int i = 1; i <= 25; i++) {
            state.addMessageToActiveSession(LlmModels.ChatMessage.user(
                    "Turn " + i + ": Planning bronze boiler and steam turbine pipe layout #" + i));
        }

        // Switch to Chat 2 as active chat
        state.createNewSession();
        String chat2Id = state.getActiveSessionId();
        state.getActiveSession().title = "Current Base";
        state.addMessageToActiveSession(LlmModels.ChatMessage.user("What did we plan earlier?"));

        // Find read_other_chats tool from JeaToolRegistry
        AgentTool readOtherTool = null;
        for (AgentTool t : JeaToolRegistry.buildDefaultTools(null, null, 16, 25)) {
            if ("read_other_chats".equals(t.definition().name())) {
                readOtherTool = t;
                break;
            }
        }
        assertNotNull("read_other_chats tool must be registered", readOtherTool);

        // 1. Default action='list' when chat_id & query are blank
        String listOut = readOtherTool.execute(new JsonObject());
        assertTrue("List must include Chat 1 ID", listOut.contains(chat1Id));
        assertTrue("List must include Chat 1 title", listOut.contains("Steam Turbine Plan"));
        assertTrue("List must include Chat 2 ID", listOut.contains(chat2Id));
        assertTrue("List must mark active chat", listOut.contains("[ACTIVE]"));

        // 2. Read Chat 1 by chat_id (bounded to max 20 recent messages / 4000 chars)
        JsonObject readByIdArgs = new JsonObject();
        readByIdArgs.addProperty("action", "read");
        readByIdArgs.addProperty("chat_id", chat1Id);
        String readOut = readOtherTool.execute(readByIdArgs);
        assertTrue("Must contain recent Turn 25", readOut.contains("Turn 25"));
        assertTrue("Must contain Turn 6 (20th from end)", readOut.contains("Turn 6"));
        assertFalse("Must omit Turn 1 due to 20-message bound", readOut.contains("Turn 1:"));
        assertTrue("Must be bounded to <= 4000 chars", readOut.length() <= ClientSessionState.MAX_OTHER_CHAT_CHARS);

        // 3. Read by query
        JsonObject queryArgs = new JsonObject();
        queryArgs.addProperty("query", "Steam Turbine");
        String queryOut = readOtherTool.execute(queryArgs);
        assertTrue("Query must resolve Chat 1", queryOut.contains(chat1Id) && queryOut.contains("Turn 25"));

        // 4. Path-traversal rejection (direct & via tool)
        Files.write(gameDir.resolve("secret.json"), "{\"secret\":\"DO_NOT_LEAK\"}".getBytes(StandardCharsets.UTF_8));
        String[] badIds = new String[] { "../secret", "..\\..\\secret", "sub/chat", "a..b", "" };
        for (String bad : badIds) {
            boolean threw = false;
            try {
                ClientSessionState.resolveSafeChatFile(gameDir, bad);
            } catch (IllegalArgumentException expected) {
                threw = true;
            }
            assertTrue("Path traversal / invalid sessionId must be rejected: " + bad, threw);
        }

        JsonObject evilArgs = new JsonObject();
        evilArgs.addProperty("action", "read");
        evilArgs.addProperty("chat_id", "../secret");
        String evilOut = readOtherTool.execute(evilArgs);
        assertTrue("Tool must reject traversal chat_id", evilOut.toLowerCase().contains("error") || evilOut.toLowerCase().contains("invalid"));
        assertFalse("Tool must never leak parent file content", evilOut.contains("DO_NOT_LEAK"));
    }

    @Test
    public void testRenameSessionPersistsAndShowsInReadOtherChats() throws Exception {
        Path gameDir = tempFolder.newFolder("mc1710_rename_chat").toPath();
        JeaApiKeyStore.setGameDir(gameDir.toFile());
        ClientSessionState state = ClientSessionState.getInstance();
        state.reloadFromDisk();

        String chat1Id = state.getActiveSessionId();
        state.addMessageToActiveSession(LlmModels.ChatMessage.user("Plan HV Cleanroom layout"));
        String originalTitle = state.getActiveSession().title;

        // Blank / whitespace-only titles must be ignored
        assertFalse("Blank title must be ignored", state.renameSession(chat1Id, "   \r\n\t  "));
        assertEquals("Title must stay unchanged after blank rename", originalTitle, state.getActiveSession().title);

        // Trim + collapse newlines + persist immediately
        assertTrue(state.renameSession(chat1Id, "  GT5\nSteam\r\nSetup  "));
        assertEquals("GT5 Steam Setup", state.getActiveSession().title);
        Path chat1File = ClientSessionState.resolveSafeChatFile(gameDir, chat1Id);
        assertTrue("Renamed chat JSON file must exist", Files.isRegularFile(chat1File));
        ClientSessionState.ChatSession persisted = ClientSessionState.loadSessionFromFile(chat1File);
        assertNotNull(persisted);
        assertEquals("GT5 Steam Setup", persisted.title);

        // Clamp to 40 chars
        assertTrue(state.renameSession(chat1Id, "0123456789012345678901234567890123456789EXTRA_CHARS"));
        assertEquals(40, state.getActiveSession().title.length());
        assertEquals("0123456789012345678901234567890123456789", state.getActiveSession().title);

        // Rename to a distinct title and verify it persists and shows up in read_other_chats
        assertTrue(state.renameSession(chat1Id, "HV Cleanroom Plan"));
        state.createNewSession();

        AgentTool readOtherTool = null;
        for (AgentTool t : JeaToolRegistry.buildDefaultTools(null, null, 16, 25)) {
            if ("read_other_chats".equals(t.definition().name())) {
                readOtherTool = t;
                break;
            }
        }
        assertNotNull("read_other_chats tool must be registered", readOtherTool);

        String listOut = readOtherTool.execute(new JsonObject());
        assertTrue("read_other_chats list must show renamed title", listOut.contains("HV Cleanroom Plan"));
        assertTrue("read_other_chats list must include chat1Id", listOut.contains(chat1Id));

        JsonObject queryArgs = new JsonObject();
        queryArgs.addProperty("query", "HV Cleanroom Plan");
        String queryOut = readOtherTool.execute(queryArgs);
        assertTrue("read_other_chats query must resolve renamed chat", queryOut.contains(chat1Id) && queryOut.contains("HV Cleanroom Plan"));

        // Verify persistence after reloadFromDisk
        state.reloadFromDisk();
        state.selectSession(chat1Id);
        assertEquals("HV Cleanroom Plan", state.getActiveSession().title);
    }

    @Test
    public void testJeaConfigSaveReloadRoundTrip() throws Exception {
        LlmProviderType prevProvider = JeaConfig.activeProvider;
        String prevModel = JeaConfig.modelOverride;
        String prevBaseUrl = JeaConfig.customBaseUrl;
        String prevMcpUrl = JeaConfig.externalMcpUrl;
        boolean prevMcpAuto = JeaConfig.mcpAutoStart;
        int prevMcpPort = JeaConfig.mcpPort;
        LlmModels.ThinkingDepth prevThinking = JeaConfig.thinkingDepth;
        boolean prevShowThinking = JeaConfig.showThinking;
        ActionExecutionMode prevActionMode = JeaConfig.actionMode;
        int prevMaxSteps = JeaConfig.maxAgentSteps;
        boolean prevAutoCompress = JeaConfig.autoCompressChat;
        boolean prevHudEnabled = JeaConfig.hudEnabled;
        boolean prevHudTask = JeaConfig.hudShowTaskWindow;
        boolean prevHudGraph = JeaConfig.hudShowGraphWindow;

        java.lang.reflect.Field mcHomeField = cpw.mods.fml.relauncher.FMLInjectionData.class.getDeclaredField("minecraftHome");
        mcHomeField.setAccessible(true);
        Object prevMcHome = mcHomeField.get(null);

        try {
            java.io.File cfgDir = tempFolder.newFolder("mc1710_cfg_roundtrip");
            mcHomeField.set(null, cfgDir.getParentFile());
            JeaConfig.load(cfgDir);

            // Mutate every persisted user setting to non-default values and flush to disk
            JeaConfig.activeProvider = LlmProviderType.ANTHROPIC;
            JeaConfig.modelOverride = "claude-sonnet-5-5";
            JeaConfig.customBaseUrl = "http://127.0.0.1:18080/v1";
            JeaConfig.externalMcpUrl = "http://127.0.0.1:3999/mcp";
            JeaConfig.mcpAutoStart = true;
            JeaConfig.mcpPort = 25589;
            JeaConfig.thinkingDepth = LlmModels.ThinkingDepth.HIGH;
            JeaConfig.showThinking = false;
            JeaConfig.actionMode = ActionExecutionMode.AUTO_SAFE;
            JeaConfig.maxAgentSteps = 15;
            JeaConfig.autoCompressChat = false;
            JeaConfig.hudEnabled = false;
            JeaConfig.hudShowTaskWindow = false;
            JeaConfig.hudShowGraphWindow = false;
            JeaConfig.saveClient();

            // Clobber in-memory fields to simulate a fresh game restart before reloading
            JeaConfig.activeProvider = LlmProviderType.OPENAI;
            JeaConfig.modelOverride = "";
            JeaConfig.customBaseUrl = "http://127.0.0.1:11434/v1";
            JeaConfig.externalMcpUrl = "http://127.0.0.1:3000/mcp";
            JeaConfig.mcpAutoStart = false;
            JeaConfig.mcpPort = 25580;
            JeaConfig.thinkingDepth = LlmModels.ThinkingDepth.OFF;
            JeaConfig.showThinking = true;
            JeaConfig.actionMode = ActionExecutionMode.ASK;
            JeaConfig.maxAgentSteps = 6;
            JeaConfig.autoCompressChat = true;
            JeaConfig.hudEnabled = true;
            JeaConfig.hudShowTaskWindow = true;
            JeaConfig.hudShowGraphWindow = true;

            // Reload from disk and verify every setting round-tripped cleanly
            JeaConfig.load(cfgDir);
            assertEquals(LlmProviderType.ANTHROPIC, JeaConfig.activeProvider);
            assertEquals("claude-sonnet-5-5", JeaConfig.modelOverride);
            assertEquals("http://127.0.0.1:18080/v1", JeaConfig.customBaseUrl);
            assertEquals("http://127.0.0.1:3999/mcp", JeaConfig.externalMcpUrl);
            assertTrue(JeaConfig.mcpAutoStart);
            assertEquals(25589, JeaConfig.mcpPort);
            assertEquals(LlmModels.ThinkingDepth.HIGH, JeaConfig.thinkingDepth);
            assertFalse(JeaConfig.showThinking);
            assertEquals(ActionExecutionMode.AUTO_SAFE, JeaConfig.actionMode);
            assertEquals(15, JeaConfig.maxAgentSteps);
            assertFalse(JeaConfig.autoCompressChat);
            assertFalse(JeaConfig.hudEnabled);
            assertFalse(JeaConfig.hudShowTaskWindow);
            assertFalse(JeaConfig.hudShowGraphWindow);
        } finally {
            mcHomeField.set(null, prevMcHome);
            JeaConfig.activeProvider = prevProvider;
            JeaConfig.modelOverride = prevModel;
            JeaConfig.customBaseUrl = prevBaseUrl;
            JeaConfig.externalMcpUrl = prevMcpUrl;
            JeaConfig.mcpAutoStart = prevMcpAuto;
            JeaConfig.mcpPort = prevMcpPort;
            JeaConfig.thinkingDepth = prevThinking;
            JeaConfig.showThinking = prevShowThinking;
            JeaConfig.actionMode = prevActionMode;
            JeaConfig.maxAgentSteps = prevMaxSteps;
            JeaConfig.autoCompressChat = prevAutoCompress;
            JeaConfig.hudEnabled = prevHudEnabled;
            JeaConfig.hudShowTaskWindow = prevHudTask;
            JeaConfig.hudShowGraphWindow = prevHudGraph;
        }
    }
}
