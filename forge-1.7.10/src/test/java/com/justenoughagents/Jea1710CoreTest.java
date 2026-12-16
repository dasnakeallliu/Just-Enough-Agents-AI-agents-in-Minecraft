package com.justenoughagents;

import com.justenoughagents.agent.Modpack1710Inspector;
import com.justenoughagents.agent.QuestBookReader;
import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.compat.GregTech5MetaItemSupport;
import com.justenoughagents.config.JeaApiKeyStore;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.crafting.CraftingTreeSolver;
import com.justenoughagents.crafting.RecipeData;
import com.justenoughagents.llm.Java8HttpClient;
import com.justenoughagents.llm.LlmErrorTranslator;
import com.justenoughagents.safety.ActionExecutionMode;
import com.justenoughagents.safety.PathSandbox;
import com.justenoughagents.safety.ScriptSafetyClassifier;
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
import java.util.List;
import java.util.Map;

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
}
