package com.justenoughagents.crafting;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ModpackScriptInspectorTest {

    @TempDir
    Path gameDir;

    @Test
    void listsSearchesAndReadsKubeJsAndCraftTweakerScripts() throws Exception {
        Path kjs = gameDir.resolve("kubejs/server_scripts/custom_recipes.js");
        Files.createDirectories(kjs.getParent());
        Files.writeString(kjs, "ServerEvents.recipes(event => {\n  event.remove({ output: 'minecraft:piston' })\n  event.shaped('minecraft:piston', ['AAA','BCB','BDB'], { A: '#minecraft:planks' })\n})\n");

        Path ct = gameDir.resolve("scripts/mekanism_tweaks.zs");
        Files.createDirectories(ct.getParent());
        Files.writeString(ct, "// CraftTweaker tweak\ncraftingTable.remove(<item:mekanism:metallurgic_infuser>);\n");

        List<ModpackScriptInspector.ScriptFileInfo> files = ModpackScriptInspector.listScripts(gameDir, "");
        assertEquals(2, files.size());

        String searchHit = ModpackScriptInspector.searchScripts(gameDir, "minecraft:piston", 10);
        assertTrue(searchHit.contains("kubejs/server_scripts/custom_recipes.js"));
        assertTrue(searchHit.contains("event.remove"));

        String ctSearch = ModpackScriptInspector.searchScripts(gameDir, "metallurgic_infuser", 10);
        assertTrue(ctSearch.contains("scripts/mekanism_tweaks.zs"));

        String content = ModpackScriptInspector.readScript(gameDir, "kubejs/server_scripts/custom_recipes.js", 1, 20);
        assertTrue(content.contains("ServerEvents.recipes"));
    }

    @Test
    void blocksReadingOutsideKubeJsAndCraftTweaker() {
        assertThrows(SecurityException.class, () ->
                ModpackScriptInspector.readScript(gameDir, "config/justenoughagents-client.toml", 1, 10));
        assertThrows(SecurityException.class, () ->
                ModpackScriptInspector.readScript(gameDir, "kubejs/../../saves/world/level.dat", 1, 10));
    }
}
