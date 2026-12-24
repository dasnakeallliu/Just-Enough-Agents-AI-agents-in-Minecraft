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

    @Test
    public void testCompletedQuestsAndMandatorySystemPrompt() throws Exception {
        java.io.File gameDir = tempFolder.newFolder("mc1710_completed_quests");
        java.io.File worldDir = new java.io.File(gameDir, "saves/GTNH");
        java.io.File bqDef = new java.io.File(gameDir, "config/betterquesting/DefaultQuests.json");
        bqDef.getParentFile().mkdirs();
        String defJson = "{"
                + "\"questDatabase:9\":{\"0:10\":{\"questID:3\":42,"
                + "\"properties:10\":{\"betterquesting:10\":{\"name:8\":\"Steam Age\",\"desc:8\":\"Craft a boiler.\"}},"
                + "\"tasks:9\":{\"0:10\":{\"requiredItems:9\":{\"0:10\":{\"id:8\":\"gregtech:gt.blockmachines\"}}}}}}}";
        java.nio.file.Files.write(bqDef.toPath(), defJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String uuid = "11111111-2222-3333-4444-555555555555";
        java.nio.file.Files.write(new java.io.File(gameDir, "usercache.json").toPath(),
                ("[{\"name\":\"Steve\",\"uuid\":\"" + uuid + "\"}]").getBytes(java.nio.charset.StandardCharsets.UTF_8));

        java.io.File bqProg = new java.io.File(worldDir, "betterquesting/QuestProgress.json");
        bqProg.getParentFile().mkdirs();
        String progJson = "{\"questProgress:9\":{\"0:10\":{\"questID:3\":42,"
                + "\"completed:9\":{\"0:10\":{\"uuid:8\":\"" + uuid + "\",\"timestamp:4\":1700000000}}}}}";
        java.nio.file.Files.write(bqProg.toPath(), progJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String out = QuestBookReader.inspectCompletedQuests(gameDir.toPath(), worldDir.toPath(), "Steve", "", "all", 25);
        assertTrue(out.contains("Steam Age"));
        assertTrue(out.contains("Completed: 1 / 1"));
        assertTrue(QuestBookReader.inspectCompletedQuests(gameDir.toPath(), worldDir.toPath(), "../x", "", "completed", 10).contains("invalid player"));
        assertTrue(QuestBookReader.inspectCompletedQuests(gameDir.toPath(), null, "Steve", "", "completed", 10).contains("unavailable"));

        String prompt = AgentOrchestrator.DEFAULT_SYSTEM_PROMPT;
        assertTrue(prompt.contains("inspect_recipes"));
        assertTrue(prompt.contains("inspect_crafttweaker_scripts"));
        assertTrue(prompt.contains("inspect_completed_quests"));

        List<AgentTool> tools = JeaToolRegistry.buildDefaultTools(null, null, 16, 25);
        boolean found = false;
        for (AgentTool t : tools) {
            if ("inspect_completed_quests".equals(t.definition().name())) {
                found = true;
                break;
            }
        }
        assertTrue("inspect_completed_quests tool must be registered", found);
    }

    @Test
    public void testGtnhBquSplitQuestsNameCacheLangAndNbtKey210() throws Exception {
        java.io.File gameDir = tempFolder.newFolder("mc1710_gtnh_bqu");
        java.io.File worldDir = new java.io.File(gameDir, "saves/GTNH_World");

        // 1. Two quests using GTNH questIDHigh:4 + questIDLow:4 (no questID:3)
        long h1 = 0x1122334455667788L;
        long l1 = 0x0102030405060708L;
        java.util.UUID q1Uuid = new java.util.UUID(h1, l1);
        String q1B64Url = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                java.nio.ByteBuffer.allocate(16).putLong(h1).putLong(l1).array());

        long h2 = 0L;
        long l2 = 42L;
        java.util.UUID q2Uuid = new java.util.UUID(h2, l2);
        String q2B64Url = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                java.nio.ByteBuffer.allocate(16).putLong(h2).putLong(l2).array());

        // Split GTNH DefaultQuests/Quests/** using questIDHigh/Low + .lang key
        java.io.File q1File = new java.io.File(gameDir,
                "config/betterquesting/DefaultQuests/Quests/Tier0StoneAge-" + q2B64Url + "/BronzeBoiler-" + q1B64Url + ".json");
        q1File.getParentFile().mkdirs();
        String q1Json = "{"
                + "\"questIDHigh:4\":" + h1 + ",\"questIDLow:4\":" + l1 + ","
                + "\"properties:10\":{\"betterquesting:10\":{\"name:8\":\"betterquesting.quest." + q1B64Url + ".name\",\"desc:8\":\"gtnh.quest." + q1B64Url + ".desc\"}},"
                + "\"tasks:9\":{\"0:10\":{\"requiredItems:9\":{\"0:10\":{\"id:8\":\"gregtech:gt.blockmachines\",\"Damage:2\":100,\"Count:3\":1}}}}}";
        java.nio.file.Files.write(q1File.toPath(), q1Json.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // Second quest using questID:8 (base64 URL-safe) and inline name
        java.io.File q2File = new java.io.File(gameDir,
                "config/betterquesting/DefaultQuests/Quests/Tier0StoneAge-" + q2B64Url + "/PrimitiveAlloy.json");
        String q2Json = "{"
                + "\"questID:8\":\"" + q2B64Url + "\","
                + "\"properties:10\":{\"betterquesting:10\":{\"name:8\":\"§6Primitive Alloy Smelter\",\"desc:8\":\"Smelt bronze ingots.\"}}"
                + "}";
        java.nio.file.Files.write(q2File.toPath(), q2Json.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // QuestLines mapping: (a) embedded quests:9 for q1, AND (b) sibling entry JSON for q2 without properties:10
        java.io.File qlFile = new java.io.File(gameDir,
                "config/betterquesting/DefaultQuests/QuestLines/Tier0/QuestLine.json");
        qlFile.getParentFile().mkdirs();
        String qlJson = "{"
                + "\"lineIDHigh:4\":0,\"lineIDLow:4\":1,"
                + "\"properties:10\":{\"betterquesting:10\":{\"name:8\":\"betterquesting.questline.tier0.name\"}},"
                + "\"quests:9\":{"
                + "\"0:10\":{\"idHigh:4\":" + h1 + ",\"idLow:4\":" + l1 + "}"
                + "}}";
        java.nio.file.Files.write(qlFile.toPath(), qlJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.io.File qlSibling = new java.io.File(gameDir,
                "config/betterquesting/DefaultQuests/QuestLines/Tier0/q2_entry.json");
        java.nio.file.Files.write(qlSibling.toPath(),
                ("{\"id:8\":\"" + q2B64Url + "\",\"x:3\":24,\"y:3\":0}").getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // TxLoader en_US.lang (GTNH localization path) with UTF-8 BOM and %n placeholder
        java.io.File langFile = new java.io.File(gameDir, "config/txloader/load/betterquesting/lang/en_US.lang");
        langFile.getParentFile().mkdirs();
        String langContent = "\uFEFFbetterquesting.quest." + q1B64Url + ".name=Small Coal Boiler\n"
                + "# GTNH Quest Lang\n"
                + "gtnh.quest." + q1B64Url + ".desc=Burn coal%nto produce steam.\n"
                + "betterquesting.questline.tier0.name=Tier 0 - Stone Age\n";
        java.nio.file.Files.write(langFile.toPath(), langContent.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // Real bug-report UUID (no dashes in progress/NameCache)
        String rawUuidNoDash = "8033af20102c40cfa108a624d2829d42";
        String hyphenUuid = "8033af20-102c-40cf-a108-a624d2829d42";

        // Better Questing NameCache.json (nameCache:9 with uuid:8 / name:8 / isOP:1)
        java.io.File ncFile = new java.io.File(worldDir, "betterquesting/NameCache.json");
        ncFile.getParentFile().mkdirs();
        String ncJson = "{\"nameCache:9\":{\"0:10\":{\"uuid:8\":\"" + hyphenUuid + "\",\"name:8\":\"GregPlayer\",\"isOP:1\":1}}}";
        java.nio.file.Files.write(ncFile.toPath(), ncJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // QuestProgress.json where entry "2:10" uses questIDHigh/Low, "0:10" uses questID:8, and "1:10" has NO questID field
        java.io.File qpFile = new java.io.File(worldDir, "betterquesting/QuestProgress.json");
        String qpJson = "{\"questProgress:9\":{"
                + "\"2:10\":{\"questIDHigh:4\":" + h1 + ",\"questIDLow:4\":" + l1 + ","
                + "\"completed:9\":{\"0:10\":{\"uuid:8\":\"" + rawUuidNoDash + "\",\"timestamp:4\":1700000100}}},"
                + "\"0:10\":{\"questID:8\":\"" + q2B64Url + "\","
                + "\"completed:9\":{\"0:10\":{\"uuid:8\":\"" + rawUuidNoDash + "\",\"timestamp:4\":1700000200}}},"
                + "\"1:10\":{\"completed:9\":{\"0:10\":{\"uuid:8\":\"" + rawUuidNoDash + "\",\"timestamp:4\":1700000300}}}"
                + "}}";
        java.nio.file.Files.write(qpFile.toPath(), qpJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // A) Query by bare UUID without dashes -> NameCache resolves GregPlayer; "2:10" resolves to Small Coal Boiler; no Quest #2:10!
        String out = QuestBookReader.inspectCompletedQuests(gameDir.toPath(), worldDir.toPath(), rawUuidNoDash, "", "all", 25);
        assertTrue("Player username from NameCache.json must appear first: " + out,
                out.contains("Progress: GregPlayer [" + rawUuidNoDash + "]"));
        assertTrue("questIDHigh/Low entry under 2:10 must resolve .lang title: " + out, out.contains("Small Coal Boiler"));
        assertTrue("questID:8 base64 entry must resolve inline title: " + out, out.contains("Primitive Alloy Smelter"));
        assertTrue("QuestLines .lang chapter name must appear: " + out, out.contains("Tier 0 - Stone Age"));
        assertTrue("Completion count must be 2 / 2 (no alias inflation): " + out, out.contains("Completed: 2 / 2"));
        assertFalse("Must never report Quest #2:10: " + out, out.contains("Quest #2:10"));
        assertFalse("Must never print [#2:10]: " + out, out.contains("[#2:10]"));
        assertFalse("Must never print #2:10: " + out, out.contains("#2:10"));
        assertTrue("Entry lacking quest ID must be noted honestly: " + out, out.contains("1 progress entry/entries lacked a quest ID field"));

        // B) Query by player username resolves via NameCache.json
        String outByName = QuestBookReader.inspectCompletedQuests(gameDir.toPath(), worldDir.toPath(), "GregPlayer", "boiler", "completed", 25);
        assertTrue(outByName.contains("GregPlayer [" + rawUuidNoDash + "]"));
        assertTrue(outByName.contains("Small Coal Boiler"));
        assertFalse(outByName.contains("Primitive Alloy Smelter"));

        // C) Live player name hint wins even when NameCache.json and usercache.json are both absent
        java.nio.file.Files.delete(ncFile.toPath());
        String outLiveHint = QuestBookReader.inspectCompletedQuests(
                gameDir.toPath(), worldDir.toPath(), rawUuidNoDash, "LiveSteve", "", "completed", 25);
        assertTrue("Live player name hint must appear prominently: " + outLiveHint,
                outLiveHint.contains("Progress: LiveSteve [" + rawUuidNoDash + "]"));
        assertTrue(outLiveHint.contains("Small Coal Boiler"));

        // D) read_quest_books / searchQuests also resolves .lang title, desc, and chapter name
        String searchOut = QuestBookReader.searchQuests(gameDir.toPath(), "burn coal", 10);
        assertTrue("searchQuests must find .lang description and return .lang title: " + searchOut,
                searchOut.contains("Small Coal Boiler") && searchOut.contains("Tier 0 - Stone Age"));
        assertFalse("searchQuests must replace %n placeholder", searchOut.contains("%n"));
        assertFalse("searchQuests must not show raw lang key", searchOut.contains("betterquesting.quest." + q1B64Url + ".name"));

        // E) Live player UUID hint also matches when queried by live username with no caches at all
        String outLiveUuidMatch = QuestBookReader.inspectCompletedQuests(
                gameDir.toPath(), worldDir.toPath(), "LiveSteve", "LiveSteve", hyphenUuid, "", "completed", 25);
        assertTrue(outLiveUuidMatch.contains("Progress: LiveSteve [" + rawUuidNoDash + "]"));
        assertTrue(outLiveUuidMatch.contains("Completed: 2 / 2"));
        assertTrue(q1Uuid.toString().length() == 36 && q2Uuid.toString().length() == 36);

        // F) Multi-hyphen filename folder strips only the 22-char Base64URL suffix (not preceding words)
        java.io.File q3File = new java.io.File(gameDir,
                "config/betterquesting/DefaultQuests/Quests/Steam-Age-" + q2B64Url + "/Boiler-Part-" + q1B64Url + ".json");
        q3File.getParentFile().mkdirs();
        String q3Json = "{\"properties:10\":{\"betterquesting:10\":{\"name:8\":\"Multi Hyphen Quest\"}}}";
        java.nio.file.Files.write(q3File.toPath(), q3Json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        // (q3 has same UUID suffix as q1 so verify q3 folder doesn't corrupt q1's title; add unique ID for clean check)
        long h3 = 0L;
        long l3 = 99L;
        String q3B64Url = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                java.nio.ByteBuffer.allocate(16).putLong(h3).putLong(l3).array());
        java.io.File q3Unique = new java.io.File(gameDir,
                "config/betterquesting/DefaultQuests/Quests/Steam-Age-" + q2B64Url + "/Boiler-Part-" + q3B64Url + ".json");
        java.nio.file.Files.delete(q3File.toPath());
        java.nio.file.Files.write(q3Unique.toPath(),
                "{\"properties:10\":{\"betterquesting:10\":{\"name:8\":\"Multi Hyphen Quest\"}}}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String q3Search = QuestBookReader.searchQuests(gameDir.toPath(), "multi hyphen", 10);
        assertTrue("Multi-hyphen folder name must keep 'Steam-Age': " + q3Search,
                q3Search.contains("Steam-Age") && q3Search.contains("Multi Hyphen Quest"));
        assertFalse("Multi-hyphen folder must not retain Base64 suffix: " + q3Search, q3Search.contains(q2B64Url));

        // G) questIDHigh:4=0 + questIDLow:4=7 matches integer questID:3=7 in QuestDatabase.json
        java.io.File q4Db = new java.io.File(gameDir, "config/betterquesting/QuestDatabase.json");
        java.nio.file.Files.write(q4Db.toPath(),
                ("{\"questDatabase:9\":{\"0:10\":{\"questID:3\":7,\"properties:10\":{\"betterquesting:10\":{\"name:8\":\"Seven Bridge Quest\"}}}}}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.io.File q4Prog = new java.io.File(worldDir, "betterquesting/QuestProgress.json");
        java.nio.file.Files.write(q4Prog.toPath(),
                ("{\"questProgress:9\":{\"0:10\":{\"questIDHigh:4\":0,\"questIDLow:4\":7,"
                        + "\"completed:9\":{\"0:10\":{\"uuid:8\":\"" + rawUuidNoDash + "\"}}}}}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String q4Out = QuestBookReader.inspectCompletedQuests(
                gameDir.toPath(), worldDir.toPath(), rawUuidNoDash, "LiveSteve", "", "completed", 25);
        assertTrue("questIDHigh=0, questIDLow=7 must resolve questID:3=7: " + q4Out,
                q4Out.contains("Seven Bridge Quest"));
    }

    @Test
    public void testQuestBookReaderQuestDatabaseAndSplitProgressAndSafety() throws Exception {
        java.io.File gameDir = tempFolder.newFolder("mc1710_bq_db_split");
        java.io.File worldDir = new java.io.File(gameDir, "saves/World1");

        // config/betterquesting/QuestDatabase.json (legacy name) + config/betterquesting/resources/pack/lang/en_US.lang
        java.io.File dbFile = new java.io.File(gameDir, "config/betterquesting/QuestDatabase.json");
        dbFile.getParentFile().mkdirs();
        String dbJson = "{\"questDatabase:9\":{\"0:10\":{\"questID:3\":7,\"integerID:3\":7,"
                + "\"properties:10\":{\"betterquesting:10\":{\"name:8\":\"pack.quest.seven.name\",\"desc:8\":\"Make steel.\"}}}},"
                + "\"questLines:9\":{\"0:10\":{\"lineID:3\":1,\"properties:10\":{\"betterquesting:10\":{\"name:8\":\"LV Age\"}},"
                + "\"quests:9\":{\"0:10\":{\"id:3\":7}}}}}";
        java.nio.file.Files.write(dbFile.toPath(), dbJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        java.io.File langFile = new java.io.File(gameDir, "config/betterquesting/resources/pack/lang/en_US.lang");
        langFile.getParentFile().mkdirs();
        java.nio.file.Files.write(langFile.toPath(),
                "pack.quest.seven.name=Steel Ingot\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // Split QuestProgress/ file using integerID:3 and JSON array completed:9
        String uuid = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        java.io.File splitProg = new java.io.File(worldDir, "betterquesting/QuestProgress/7.json");
        splitProg.getParentFile().mkdirs();
        String progJson = "{\"integerID:3\":7,\"completed:9\":[{\"uuid:8\":\"" + uuid + "\"}]}";
        java.nio.file.Files.write(splitProg.toPath(), progJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // Name resolved from ftbteams SNBT (verify fallback + exact field match, not display_name mismatch)
        java.io.File teamFile = new java.io.File(worldDir, "ftbteams/player/" + uuid + ".snbt");
        teamFile.getParentFile().mkdirs();
        java.nio.file.Files.write(teamFile.toPath(),
                ("{\n\tid: \"" + uuid + "\"\n\tfilename: \"not_player\"\n\tname: \"Alex\"\n}").getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String out = QuestBookReader.inspectCompletedQuests(gameDir.toPath(), worldDir.toPath(), uuid, "", "completed", 25);
        assertTrue(out.contains("Progress: Alex [aaaaaaaabbbbccccddddeeeeeeeeeeee]"));
        assertTrue(out.contains("[LV Age] Steel Ingot (ID 7)"));
        assertFalse(out.contains("not_player"));
        assertTrue(QuestBookReader.inspectCompletedQuests(gameDir.toPath(), worldDir.toPath(), "../evil", "", "completed", 10)
                .contains("invalid player"));
    }

    @Test
    public void testGregTechQuestItemsMetadataAndNbtPreserved() throws Exception {
        java.io.File gameDir = tempFolder.newFolder("mc1710_gt_quest_nbt");
        java.io.File worldDir = new java.io.File(gameDir, "saves/GTNH_NBT");
        java.io.File bqDef = new java.io.File(gameDir, "config/betterquesting/DefaultQuests.json");
        bqDef.getParentFile().mkdirs();
        String defJson = "{\"questDatabase:9\":{\"0:10\":{\"questID:3\":101,"
                + "\"properties:10\":{\"betterquesting:10\":{\"name:8\":\"GT Tools & Circuits\",\"desc:8\":\"Check GT meta and NBT.\"}},"
                + "\"tasks:9\":{"
                + "\"0:10\":{\"requiredItems:9\":{"
                + "\"0:10\":{\"id:8\":\"gregtech:gt.metaitem.01\",\"Damage:2\":17305,\"Count:3\":4},"
                + "\"1:10\":{\"id:8\":\"gregtech:gt.metaitem.01\",\"Damage:2\":0,\"Count:3\":1},"
                + "\"2:10\":{\"id:8\":\"gregtech:gt.metaitem.01\",\"Damage:2\":32767,\"Count:3\":1},"
                + "\"3:10\":{\"id:8\":\"gregtech:gt.metatool.01\",\"Damage:2\":22,\"Count:3\":1,"
                + "\"tag:10\":{\"GT.ToolStats:10\":{\"PrimaryMaterial:8\":\"DamascusSteel\",\"SecondaryMaterial:8\":\"Wood\",\"Damage:4\":500,\"MaxDamage:4\":128000}}},"
                + "\"4:10\":{\"id:8\":\"gregtech:gt.integrated_circuit\",\"Damage:2\":0,\"Count:3\":1,\"tag:10\":{\"Configuration:3\":2}},"
                + "\"5:10\":{\"id:8\":\"gregtech:gt.metaitem.01\",\"Damage:2\":32405,\"Count:3\":2,"
                + "\"tag:10\":{\"Fluid:10\":{\"FluidName:8\":\"water\",\"Amount:3\":1000}}}}},"
                + "\"1:10\":{\"requiredItems:9\":{"
                + "\"0:10\":{\"id:8\":\"bartworks:gt.bwMetaGeneratedingot\",\"Damage:2\":10001,\"Count:3\":8},"
                + "\"1:10\":{\"id:8\":\"tectech:item.data_stick\",\"Damage:2\":0,\"Count:3\":1,\"tag:10\":{\"BioCulture:8\":\"e_coli\",\"Charge:4\":9000}}}},"
                + "\"2:10\":{\"requiredFluids:9\":{\"0:10\":{\"FluidName:8\":\"steam\",\"Amount:3\":4000}}}"
                + "}}}}";
        java.nio.file.Files.write(bqDef.toPath(), defJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String uuid = "8033af20-102c-40cf-a108-a624d2829d42";
        java.io.File qp = new java.io.File(worldDir, "betterquesting/QuestProgress.json");
        qp.getParentFile().mkdirs();
        String progJson = "{\"questProgress:9\":{\"0:10\":{\"questID:3\":101,"
                + "\"completed:9\":{\"0:10\":{\"uuid:8\":\"" + uuid + "\"}}}}}";
        java.nio.file.Files.write(qp.toPath(), progJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String out = QuestBookReader.inspectCompletedQuests(gameDir.toPath(), worldDir.toPath(), uuid, "GTPlayer", "", "completed", 25);
        assertTrue("GT MetaItem @17305 x4 must be preserved: " + out, out.contains("gregtech:gt.metaitem.01@17305 x4"));
        assertTrue("GT MetaItem @0 must be preserved: " + out, out.contains("gregtech:gt.metaitem.01@0"));
        assertTrue("GT wildcard Damage 32767 must format as @*: " + out, out.contains("gregtech:gt.metaitem.01@*"));
        assertFalse("Must not emit raw @32767: " + out, out.contains("@32767"));
        assertTrue("GT MetaTool NBT materials must be preserved: " + out,
                out.contains("gregtech:gt.metatool.01@22{GT.ToolStats.PrimaryMaterial=DamascusSteel,GT.ToolStats.SecondaryMaterial=Wood}"));
        assertFalse("Volatile tool Damage/MaxDamage must not pollute key: " + out, out.contains("MaxDamage"));
        assertTrue("GT programmed circuit Configuration=2 must be preserved: " + out,
                out.contains("gregtech:gt.integrated_circuit@0{Configuration=2}"));
        assertTrue("GT fluid cell FluidName & Amount must be preserved: " + out,
                out.contains("gregtech:gt.metaitem.01@32405{Fluid.FluidName=water} [1000mB] x2"));
        assertTrue("BartWorks GT addon @meta must be preserved: " + out,
                out.contains("bartworks:gt.bwMetaGeneratedingot@10001 x8"));
        assertTrue("TecTech GT addon custom NBT must be preserved: " + out,
                out.contains("tectech:item.data_stick@0{BioCulture=e_coli}"));
        assertFalse("Volatile Charge NBT must be omitted from key: " + out, out.contains("Charge="));
        assertTrue("GTNH fluid task must be preserved: " + out, out.contains("fluid:steam 4000mB"));

        // Verify query filtering by NBT value & @meta works
        String qTool = QuestBookReader.inspectCompletedQuests(gameDir.toPath(), worldDir.toPath(), uuid, "GTPlayer", "DamascusSteel", "completed", 25);
        assertTrue(qTool.contains("GT Tools & Circuits"));
        String qSearch = QuestBookReader.searchQuests(gameDir.toPath(), "Configuration=2", 10);
        assertTrue("read_quest_books must match GT NBT: " + qSearch, qSearch.contains("GT Tools & Circuits"));
    }

    @Test
    public void testGregTechAddonNbtFirstCraftingTreeAndWildcardSafety() {
        // 1. Addon detection & pure-Java NBT-first key parsing/filtering
        assertTrue(GregTech5MetaItemSupport.isGregTechOrAddonKey("gregtech:gt.metaitem.01@17305"));
        assertTrue(GregTech5MetaItemSupport.isGregTechOrAddonKey("bartworks:gt.bwMetaGeneratedingot@10001"));
        assertTrue(GregTech5MetaItemSupport.isGregTechOrAddonKey("miscutils:itemCellPlasma"));
        assertTrue(GregTech5MetaItemSupport.isGregTechOrAddonKey("goodgenerator:fuelRod"));
        assertTrue(GregTech5MetaItemSupport.isGregTechOrAddonKey("tectech:item.data_stick"));
        assertTrue(GregTech5MetaItemSupport.isGregTechOrAddonKey("kubatech:item"));
        assertTrue(GregTech5MetaItemSupport.isGregTechOrAddonKey("gtnhintergalactic:space_module"));
        assertTrue(GregTech5MetaItemSupport.isGregTechOrAddonKey("kekztech:capacitor"));
        assertFalse(GregTech5MetaItemSupport.isGregTechOrAddonKey("minecraft:iron_ingot"));

        // parseItemKey handles @ inside NBT, @* wildcard, @32767, and @0
        GregTech5MetaItemSupport.ParsedItemKey nbtWithAt = GregTech5MetaItemSupport.parseItemKey(
                "tectech:item.data_stick@0{display.Name=Test@Core}");
        assertEquals("tectech:item.data_stick", nbtWithAt.registryName());
        assertEquals(0, nbtWithAt.meta());
        assertTrue(nbtWithAt.hasExplicitMeta());
        assertEquals("{display.Name=Test@Core}", nbtWithAt.nbtSuffix());

        GregTech5MetaItemSupport.ParsedItemKey wild32767 = GregTech5MetaItemSupport.parseItemKey("gregtech:gt.metaitem.01@32767");
        assertTrue(wild32767.isWildcard());
        assertEquals("gregtech:gt.metaitem.01@*", wild32767.canonicalKey());
        assertEquals("gregtech:gt.metaitem.01@*", GregTech5MetaItemSupport.normalizeQueryToItemKey("gregtech:gt.metaitem.01@32767"));
        assertEquals("gregtech:gt.integrated_circuit@0{Configuration=2}",
                GregTech5MetaItemSupport.normalizeQueryToItemKey("gregtech:gt.integrated_circuit@0{Configuration=2}"));

        // Volatile NBT dropped, identity NBT preserved deterministically
        Map<String, String> toolRaw = new LinkedHashMap<String, String>();
        toolRaw.put("GT.ToolStats.SecondaryMaterial", "Wood");
        toolRaw.put("GT.ToolStats.PrimaryMaterial", "DamascusSteel");
        toolRaw.put("GT.ToolStats.Damage", "400");
        toolRaw.put("GT.ToolStats.MaxDamage", "128000");
        toolRaw.put("Charge", "9999");
        Map<String, String> toolId = GregTech5MetaItemSupport.filterGtIdentityNbt(toolRaw);
        String wrenchKey = GregTech5MetaItemSupport.formatItemKey("gregtech:gt.metatool.01", 22, false, toolId);
        assertEquals("gregtech:gt.metatool.01@22{GT.ToolStats.PrimaryMaterial=DamascusSteel,GT.ToolStats.SecondaryMaterial=Wood}", wrenchKey);
        assertEquals("{DamascusSteel/Wood}", GregTech5MetaItemSupport.formatShortNbtBadge(
                GregTech5MetaItemSupport.parseItemKey(wrenchKey).nbtSuffix()));

        // Unlisted custom addon NBT tag MUST be preserved even when a priority tag (e.g. display.Name) is also present
        Map<String, String> vat1Raw = new LinkedHashMap<String, String>();
        vat1Raw.put("display.Name", "Custom Bio Vat");
        vat1Raw.put("VatTier", "1");
        vat1Raw.put("Tank.Amount", "500");
        vat1Raw.put("Unit.Charge", "1200");
        vat1Raw.put("Unit.Energy", "800");
        Map<String, String> vat2Raw = new LinkedHashMap<String, String>();
        vat2Raw.put("display.Name", "Custom Bio Vat");
        vat2Raw.put("VatTier", "2");
        vat2Raw.put("Tank.Amount", "900");
        String vat1Key = GregTech5MetaItemSupport.formatItemKey(
                "bartworks:gt.bwMetaGeneratedingot", 10002, false, GregTech5MetaItemSupport.filterGtIdentityNbt(vat1Raw));
        String vat2Key = GregTech5MetaItemSupport.formatItemKey(
                "bartworks:gt.bwMetaGeneratedingot", 10002, false, GregTech5MetaItemSupport.filterGtIdentityNbt(vat2Raw));
        assertTrue("Unlisted VatTier=1 must be preserved alongside display.Name: " + vat1Key, vat1Key.contains("VatTier=1"));
        assertTrue("Unlisted VatTier=2 must be preserved alongside display.Name: " + vat2Key, vat2Key.contains("VatTier=2"));
        assertFalse("Nested volatile Tank.Amount/Unit.Charge/Unit.Energy must be stripped: " + vat1Key,
                vat1Key.contains("Tank.Amount") || vat1Key.contains("Unit.Charge") || vat1Key.contains("Unit.Energy"));
        assertFalse("display.Name + VatTier=1 must NOT equal VatTier=2",
                GregTech5MetaItemSupport.keysMatchForGt(vat1Key, vat2Key));

        // Strict GT matching rejects bare registry, wildcard, different meta, or different NBT
        assertFalse(GregTech5MetaItemSupport.keysMatchForGt("gregtech:gt.metaitem.01@17305", "gregtech:gt.metaitem.01"));
        assertFalse(GregTech5MetaItemSupport.keysMatchForGt("gregtech:gt.metaitem.01@17305", "gregtech:gt.metaitem.01@*"));
        assertFalse(GregTech5MetaItemSupport.keysMatchForGt("gregtech:gt.metaitem.01@17305", "gregtech:gt.metaitem.01@11000"));
        assertFalse(GregTech5MetaItemSupport.keysMatchForGt(
                "gregtech:gt.integrated_circuit@0{Configuration=1}",
                "gregtech:gt.integrated_circuit@0{Configuration=2}"));
        assertTrue(GregTech5MetaItemSupport.keysMatchForGt(
                "gregtech:gt.integrated_circuit@0{Configuration=2}",
                "gregtech:gt.integrated_circuit@0{Configuration=2}"));

        // 2. CraftingTreeSolver distinguishes GT & addon items sharing registry ID with different meta/NBT,
        // and rejects bare/wildcard recipes for concrete GT items
        final String steelPlate = "gregtech:gt.metaitem.01@17305";
        final String ironDust = "gregtech:gt.metaitem.01@11000";
        final String circuit1 = "gregtech:gt.integrated_circuit@0{Configuration=1}";
        final String circuit2 = "gregtech:gt.integrated_circuit@0{Configuration=2}";
        final String addonAlpha = "bartworks:gt.bwMetaGeneratedingot@10001{BioCulture=alpha}";
        final String addonBeta = "bartworks:gt.bwMetaGeneratedingot@10001{BioCulture=beta}";
        final String target = "gregtech:gt.blockmachines@1000";

        final Map<String, List<RecipeData.RecipeEntry>> db = new HashMap<String, List<RecipeData.RecipeEntry>>();
        db.put(target, Collections.singletonList(new RecipeData.RecipeEntry(
                "gt5:ebf", target, 1, RecipeData.RecipeCategory.MODDED_GENERIC, "GT5 assembler",
                Arrays.asList(
                        new RecipeData.IngredientSlot(Collections.singletonList(steelPlate), 2, "Steel Plate"),
                        new RecipeData.IngredientSlot(Collections.singletonList(circuit2), 1, "Circuit #2"),
                        new RecipeData.IngredientSlot(Collections.singletonList(addonBeta), 1, "BW Beta")
                )
        )));
        // Sloppy wildcard / bare recipe returned for steelPlate must be rejected by solver!
        db.put(steelPlate, Arrays.asList(
                new RecipeData.RecipeEntry("bad:bare", "gregtech:gt.metaitem.01", 1,
                        RecipeData.RecipeCategory.CRAFTING, "crafting",
                        Collections.singletonList(new RecipeData.IngredientSlot(Collections.singletonList("minecraft:dirt"), 99, "Dirt"))),
                new RecipeData.RecipeEntry("bad:wild", "gregtech:gt.metaitem.01@*", 1,
                        RecipeData.RecipeCategory.CRAFTING, "crafting",
                        Collections.singletonList(new RecipeData.IngredientSlot(Collections.singletonList("minecraft:sand"), 99, "Sand")))
        ));
        final Map<String, String> names = new HashMap<String, String>();
        names.put(target, "Electric Blast Furnace");
        names.put(steelPlate, "Steel Plate");
        names.put(ironDust, "Iron Dust");
        names.put(circuit1, "Programmed Circuit {cfg=1}");
        names.put(circuit2, "Programmed Circuit {cfg=2}");
        names.put(addonAlpha, "BW Ingot {alpha}");
        names.put(addonBeta, "BW Ingot {beta}");

        RecipeData.RecipeSource src = new RecipeData.RecipeSource() {
            @Override public List<RecipeData.RecipeEntry> findRecipesForOutput(String id) {
                List<RecipeData.RecipeEntry> l = db.get(id);
                return l == null ? Collections.<RecipeData.RecipeEntry>emptyList() : l;
            }
            @Override public String resolveDisplayName(String id) {
                return names.containsKey(id) ? names.get(id) : id;
            }
        };

        // Inventory holds ONLY ironDust, circuit1, and addonAlpha — NONE should satisfy steelPlate, circuit2, or addonBeta!
        Map<String, Long> storage = new HashMap<String, Long>();
        storage.put(ironDust, 64L);
        storage.put(circuit1, 10L);
        storage.put(addonAlpha, 10L);

        CraftingTreeResult res = new CraftingTreeSolver(src).solve(target, 1, storage, null);
        String ascii = res.toAsciiSummary();
        assertFalse("Must reject bare gregtech:gt.metaitem.01 recipe for @17305: " + ascii, ascii.contains("minecraft:dirt"));
        assertFalse("Must reject wildcard @* recipe for @17305: " + ascii, ascii.contains("minecraft:sand"));
        assertTrue("Tree summary must preserve GT @meta key: " + ascii, ascii.contains(steelPlate));
        assertTrue("Tree summary must preserve GT NBT key: " + ascii, ascii.contains(circuit2));
        assertTrue("Tree summary must preserve addon NBT key: " + ascii, ascii.contains(addonBeta));

        Map<String, Long> missingById = new HashMap<String, Long>();
        for (CraftingTreeResult.RawMaterialLine line : res.getRawMaterials()) {
            missingById.put(line.itemId(), line.missing());
        }
        assertEquals("Steel Plate must NOT subtract Iron Dust stock", Long.valueOf(2L), missingById.get(steelPlate));
        assertEquals("Circuit #2 must NOT subtract Circuit #1 stock", Long.valueOf(1L), missingById.get(circuit2));
        assertEquals("BW Beta must NOT subtract BW Alpha stock", Long.valueOf(1L), missingById.get(addonBeta));
    }
}
