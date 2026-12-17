package com.justenoughagents.client.gui;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MarkdownTextParserTest {

    private static final Map<String, String> ITEM_NAMES = Map.of(
            "minecraft:piston", "Piston",
            "minecraft:diamond", "Diamond",
            "minecraft:redstone", "Redstone Dust",
            "ae2:drive", "ME Drive",
            "minecraft:armor_stand", "Armor Stand"
    );

    private static final Map<String, String> ENTITY_NAMES = Map.of(
            "minecraft:zombie", "Zombie",
            "minecraft:creeper", "Creeper",
            "minecraft:ender_dragon", "Ender Dragon",
            "minecraft:armor_stand", "Armor Stand"
    );

    @Test
    void parsesHeadingsBulletsBoldItalicCodeEmojisAndLocalizedItemDisplay() {
        String md = """
                # Craft Guide :fire:
                ## Steps 🚀
                - Gather **iron** and *redstone* :check:
                - Use `minecraft:piston`, [item:minecraft:diamond], and **minecraft:redstone**
                > Helpful tip
                ---
                Visit https://example.com at 12:30 with fake:item, [item:fake:item], `fake:item`, and ae2:drive.
                """;

        List<MarkdownTextParser.ParsedLine> lines = MarkdownTextParser.parseWithItemNames(md, ITEM_NAMES::get);
        assertEquals(7, lines.size());

        assertEquals(MarkdownTextParser.LineKind.HEADING1, lines.get(0).kind());
        assertTrue(lines.get(0).spans().get(0).bold());
        assertTrue(lines.get(0).spans().get(0).text().contains("🔥"));

        assertEquals(MarkdownTextParser.LineKind.HEADING2, lines.get(1).kind());
        assertTrue(lines.get(1).spans().get(0).text().contains("🚀"));

        assertEquals(MarkdownTextParser.LineKind.BULLET, lines.get(2).kind());
        assertTrue(lines.get(2).spans().stream().anyMatch(s -> s.bold() && "iron".equals(s.text())));
        assertTrue(lines.get(2).spans().stream().anyMatch(s -> s.italic() && "redstone".equals(s.text())));
        assertTrue(lines.get(2).spans().stream().anyMatch(s -> s.text().contains("✔")));

        // Line 3: inline code item, [item:...] tag, and **modid:id** all display localized names and hide raw tags
        List<MarkdownTextParser.Span> line3 = lines.get(3).spans();
        assertTrue(line3.stream().anyMatch(s -> s.isItem() && "minecraft:piston".equals(s.itemId()) && "Piston".equals(s.text()) && !s.code()));
        assertTrue(line3.stream().anyMatch(s -> s.isItem() && "minecraft:diamond".equals(s.itemId()) && "Diamond".equals(s.text())));
        assertTrue(line3.stream().anyMatch(s -> s.isItem() && "minecraft:redstone".equals(s.itemId()) && "Redstone Dust".equals(s.text()) && s.bold()));
        assertFalse(line3.stream().anyMatch(s -> s.text().contains("[item:") || s.text().contains("minecraft:")));

        assertEquals(MarkdownTextParser.LineKind.QUOTE, lines.get(4).kind());
        assertEquals(MarkdownTextParser.LineKind.DIVIDER, lines.get(5).kind());

        // Line 6: URL, timestamp, and invalid item mentions are untouched; bare ae2:drive before '.' resolves to "ME Drive"
        List<MarkdownTextParser.Span> line6 = lines.get(6).spans();
        assertTrue(line6.stream().anyMatch(s -> s.isItem() && "ae2:drive".equals(s.itemId()) && "ME Drive".equals(s.text())));
        assertTrue(line6.stream().anyMatch(s -> !s.isItem() && s.text().equals(".")));
        assertTrue(line6.stream().anyMatch(s -> !s.isItem() && s.text().contains("fake:item")));
        assertTrue(line6.stream().anyMatch(s -> !s.isItem() && s.text().contains("[item:fake:item]")));
        assertTrue(line6.stream().anyMatch(s -> !s.isItem() && s.code() && "fake:item".equals(s.text())));
        assertFalse(line6.stream().anyMatch(s -> s.isItem() && "fake:item".equals(s.itemId())));
        assertFalse(line6.stream().anyMatch(s -> s.isItem() && s.itemId().startsWith("https:")));
    }

    @Test
    void predicateOverloadRemainsCompatible() {
        List<MarkdownTextParser.ParsedLine> lines = MarkdownTextParser.parse(
                "Craft [item:minecraft:piston] now",
                ITEM_NAMES::containsKey
        );
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).spans().stream().anyMatch(s -> s.isItem() && "minecraft:piston".equals(s.itemId())));
    }

    @Test
    void hidesMobAndEntityTagsAndRendersCleanLocalizedNamesWhilePreservingItems() {
        String md = """
                Defeat [mob:minecraft:zombie], [entity:minecraft:creeper], `minecraft:zombie`, and **minecraft:creeper**.
                Watch out for minecraft:ender_dragon. Also equip [item:minecraft:diamond] and minecraft:armor_stand!
                Explicit entity [entity:minecraft:armor_stand] and fallback [mob:modid:wither_skeleton] / `[entity:twilightforest:snow_queen]`.
                Unresolved fake:mob and `fake:entity` stay untouched.
                """;

        List<MarkdownTextParser.ParsedLine> lines = MarkdownTextParser.parseWithNames(md, ITEM_NAMES::get, ENTITY_NAMES::get);
        assertEquals(4, lines.size());

        // Line 0: [mob:...], [entity:...], `minecraft:zombie`, **minecraft:creeper** -> clean localized names, no raw tags, no item icons
        List<MarkdownTextParser.Span> line0 = lines.get(0).spans();
        assertEquals(2, line0.stream().filter(s -> !s.isItem() && !s.code() && "Zombie".equals(s.text())).count());
        assertTrue(line0.stream().anyMatch(s -> !s.isItem() && !s.bold() && "Creeper".equals(s.text())));
        assertTrue(line0.stream().anyMatch(s -> !s.isItem() && s.bold() && "Creeper".equals(s.text())));
        assertFalse(line0.stream().anyMatch(MarkdownTextParser.Span::isItem));
        assertFalse(line0.stream().anyMatch(s -> s.text().contains("[mob:") || s.text().contains("[entity:") || s.text().contains("minecraft:")));

        // Line 1: bare entity resolves cleanly; items still resolve as item spans (including dual item/entity IDs like armor_stand)
        List<MarkdownTextParser.Span> line1 = lines.get(1).spans();
        assertTrue(line1.stream().anyMatch(s -> !s.isItem() && "Ender Dragon".equals(s.text())));
        assertTrue(line1.stream().anyMatch(s -> s.isItem() && "minecraft:diamond".equals(s.itemId()) && "Diamond".equals(s.text())));
        assertTrue(line1.stream().anyMatch(s -> s.isItem() && "minecraft:armor_stand".equals(s.itemId()) && "Armor Stand".equals(s.text())));
        assertFalse(line1.stream().anyMatch(s -> s.text().contains("minecraft:")));

        // Line 2: explicit [entity:...] hides raw tag and does not emit item icon; unknown explicit [mob:...]/[entity:...] use Title Case fallback
        List<MarkdownTextParser.Span> line2 = lines.get(2).spans();
        assertTrue(line2.stream().anyMatch(s -> !s.isItem() && "Armor Stand".equals(s.text())));
        assertTrue(line2.stream().anyMatch(s -> !s.isItem() && "Wither Skeleton".equals(s.text())));
        assertTrue(line2.stream().anyMatch(s -> !s.isItem() && !s.code() && "Snow Queen".equals(s.text())));
        assertFalse(line2.stream().anyMatch(s -> s.text().contains("[mob:") || s.text().contains("[entity:") || s.text().contains("modid:") || s.text().contains("twilightforest:")));

        // Line 3: unresolved non-entity strings stay untouched
        List<MarkdownTextParser.Span> line3 = lines.get(3).spans();
        assertTrue(line3.stream().anyMatch(s -> !s.isItem() && s.text().contains("fake:mob")));
        assertTrue(line3.stream().anyMatch(s -> !s.isItem() && s.code() && "fake:entity".equals(s.text())));
    }
}
