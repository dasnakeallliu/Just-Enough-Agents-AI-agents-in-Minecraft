package com.justenoughagents.client.gui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RichTextParserTest {

    @Test
    void parsesMarkdownHeadingsBulletsBoldItalicCodeAndCodeBlocks() {
        String md = """
                # Crafting Guide
                - Use **3 iron** and *1 redstone* with `smelt`
                ```
                /give @s minecraft:piston
                ```
                """;

        List<RichTextParser.ParsedLine> lines = RichTextParser.parse(md);
        assertTrue(lines.size() >= 3);

        assertEquals(RichTextParser.LineKind.HEADING, lines.get(0).kind());
        assertEquals(1, lines.get(0).headingLevel());

        RichTextParser.ParsedLine bullet = lines.get(1);
        assertEquals(RichTextParser.LineKind.BULLET, bullet.kind());
        assertTrue(bullet.spans().stream().anyMatch(s -> s.kind() == RichTextParser.SpanKind.BOLD && s.text().contains("3 iron")));
        assertTrue(bullet.spans().stream().anyMatch(s -> s.kind() == RichTextParser.SpanKind.ITALIC && s.text().contains("1 redstone")));
        assertTrue(bullet.spans().stream().anyMatch(s -> s.kind() == RichTextParser.SpanKind.CODE && s.text().equals("smelt")));

        RichTextParser.ParsedLine codeLine = lines.get(2);
        assertEquals(RichTextParser.LineKind.CODE_BLOCK, codeLine.kind());
        assertEquals("/give @s minecraft:piston", codeLine.spans().get(0).text());
    }

    @Test
    void expandsEmojiShortcodesAndPreservesUnicodeEmoji() {
        String text = ":check: Ready :fire: \uD83D\uDC8E :unknown_code:";
        String expanded = RichTextParser.expandEmojiShortcodes(text);
        assertTrue(expanded.contains("\u2705"));
        assertTrue(expanded.contains("\uD83D\uDD25"));
        assertTrue(expanded.contains("\uD83D\uDC8E"));
        assertTrue(expanded.contains(":unknown_code:"));
    }

    @Test
    void parsesInlineItemIdsAndRejectsUrlsOrTimestamps() {
        String md = "Craft [item:minecraft:diamond] or minecraft:piston and `ae2:drive` and **minecraft:iron_ingot** at 12:30 (see https://example.com)";
        List<RichTextParser.ParsedLine> lines = RichTextParser.parse(md);
        assertEquals(1, lines.size());

        List<RichTextParser.Span> itemSpans = lines.get(0).spans().stream()
                .filter(s -> s.kind() == RichTextParser.SpanKind.ITEM)
                .toList();

        List<String> itemIds = itemSpans.stream()
                .map(RichTextParser.Span::itemId)
                .toList();

        assertEquals(List.of("minecraft:diamond", "minecraft:piston", "ae2:drive", "minecraft:iron_ingot"), itemIds);

        // Verify original raw text and fallback styles are preserved for unresolved items
        assertEquals("[item:minecraft:diamond]", itemSpans.get(0).text());
        assertEquals(RichTextParser.SpanKind.TEXT, itemSpans.get(0).fallbackKind());

        assertEquals("minecraft:piston", itemSpans.get(1).text());
        assertEquals(RichTextParser.SpanKind.TEXT, itemSpans.get(1).fallbackKind());

        assertEquals("ae2:drive", itemSpans.get(2).text());
        assertEquals(RichTextParser.SpanKind.CODE, itemSpans.get(2).fallbackKind());
        assertTrue(itemSpans.get(2).wasCode());

        assertEquals("minecraft:iron_ingot", itemSpans.get(3).text());
        assertEquals(RichTextParser.SpanKind.BOLD, itemSpans.get(3).fallbackKind());

        assertFalse(RichTextParser.looksLikeItemId("https://example.com"));
        assertFalse(RichTextParser.looksLikeItemId("12:30"));
    }

    @Test
    void parsesExplicitItemInsideBoldAndPreservesOriginalText() {
        String md = "Need **[item:fake:missing_item]** and *[item:minecraft:redstone]*";
        List<RichTextParser.ParsedLine> lines = RichTextParser.parse(md);
        assertEquals(1, lines.size());

        List<RichTextParser.Span> itemSpans = lines.get(0).spans().stream()
                .filter(s -> s.kind() == RichTextParser.SpanKind.ITEM)
                .toList();

        assertEquals(2, itemSpans.size());
        assertEquals("fake:missing_item", itemSpans.get(0).itemId());
        assertEquals("[item:fake:missing_item]", itemSpans.get(0).text());
        assertEquals(RichTextParser.SpanKind.BOLD, itemSpans.get(0).fallbackKind());

        assertEquals("minecraft:redstone", itemSpans.get(1).itemId());
        assertEquals("[item:minecraft:redstone]", itemSpans.get(1).text());
        assertEquals(RichTextParser.SpanKind.ITALIC, itemSpans.get(1).fallbackKind());
    }

    @Test
    void parsesExplicitMobAndEntityTagsAlongsideInlineItems() {
        String md = "Watch out for [mob:minecraft:zombie], **[entity:minecraft:iron_golem]**, *[mob:minecraft:creeper]*, `[entity:minecraft:enderman]`, and loot [item:minecraft:diamond]!";
        List<RichTextParser.ParsedLine> lines = RichTextParser.parse(md);
        assertEquals(1, lines.size());

        List<RichTextParser.Span> entitySpans = lines.get(0).spans().stream()
                .filter(s -> s.kind() == RichTextParser.SpanKind.ENTITY)
                .toList();

        assertEquals(4, entitySpans.size());
        assertEquals("minecraft:zombie", entitySpans.get(0).entityId());
        assertEquals("[mob:minecraft:zombie]", entitySpans.get(0).text());
        assertEquals(RichTextParser.SpanKind.TEXT, entitySpans.get(0).fallbackKind());

        assertEquals("minecraft:iron_golem", entitySpans.get(1).entityId());
        assertEquals("[entity:minecraft:iron_golem]", entitySpans.get(1).text());
        assertEquals(RichTextParser.SpanKind.BOLD, entitySpans.get(1).fallbackKind());

        assertEquals("minecraft:creeper", entitySpans.get(2).entityId());
        assertEquals("[mob:minecraft:creeper]", entitySpans.get(2).text());
        assertEquals(RichTextParser.SpanKind.ITALIC, entitySpans.get(2).fallbackKind());

        assertEquals("minecraft:enderman", entitySpans.get(3).entityId());
        assertEquals("[entity:minecraft:enderman]", entitySpans.get(3).text());
        assertEquals(RichTextParser.SpanKind.CODE, entitySpans.get(3).fallbackKind());

        // Verify inline item icon spans still work alongside mob/entity tags
        List<RichTextParser.Span> itemSpans = lines.get(0).spans().stream()
                .filter(s -> s.kind() == RichTextParser.SpanKind.ITEM)
                .toList();
        assertEquals(1, itemSpans.size());
        assertEquals("minecraft:diamond", itemSpans.get(0).itemId());
        assertEquals("[item:minecraft:diamond]", itemSpans.get(0).text());
    }

    @Test
    void parsesBareBacktickAndBoldMobIdsAndFormatsCleanFallbackNames() {
        String md = "Avoid `minecraft:zombie`, **minecraft:creeper**, and bare minecraft:skeleton while holding minecraft:iron_sword";
        List<RichTextParser.ParsedLine> lines = RichTextParser.parse(md);
        assertEquals(1, lines.size());

        List<RichTextParser.Span> registrySpans = lines.get(0).spans().stream()
                .filter(s -> s.kind() == RichTextParser.SpanKind.ITEM)
                .toList();
        assertEquals(
                List.of("minecraft:zombie", "minecraft:creeper", "minecraft:skeleton", "minecraft:iron_sword"),
                registrySpans.stream().map(RichTextParser.Span::itemId).toList()
        );
        assertEquals(RichTextParser.SpanKind.CODE, registrySpans.get(0).fallbackKind());
        assertEquals(RichTextParser.SpanKind.BOLD, registrySpans.get(1).fallbackKind());
        assertEquals(RichTextParser.SpanKind.TEXT, registrySpans.get(2).fallbackKind());
        assertEquals(RichTextParser.SpanKind.TEXT, registrySpans.get(3).fallbackKind());

        // Clean Title Case fallback for explicit mob/entity tags
        assertEquals("Zombie", RichTextParser.formatEntityFallbackName("minecraft:zombie"));
        assertEquals("Iron Golem", RichTextParser.formatEntityFallbackName("minecraft:iron_golem"));
        assertEquals("Ur Ghast", RichTextParser.formatEntityFallbackName("twilightforest:ur-ghast"));
        assertNull(RichTextParser.formatEntityFallbackName(""));
        assertNull(RichTextParser.formatEntityFallbackName("minecraft:"));

        // Renderer entity resolution: explicit fallback hides raw ID; unresolved bare non-entity returns null
        String explicitResolved = RichChatRenderer.resolveEntityName("minecraft:iron_golem", true);
        assertNotNull(explicitResolved);
        assertFalse(explicitResolved.contains("minecraft:"), "Resolved entity name must hide raw namespace");
        assertFalse(explicitResolved.contains("[mob:"), "Resolved entity name must hide raw tag");
        assertNull(RichChatRenderer.resolveEntityName("fake:nonexistent_thing", false));
    }

    @Test
    void entityShortSummaryHidesRawEntityId() {
        com.justenoughagents.agent.TargetInspector.TargetInfo entityInfo =
                new com.justenoughagents.agent.TargetInspector.TargetInfo(
                        true,
                        "minecraft:zombie",
                        "Zombie",
                        "minecraft",
                        null,
                        java.util.Map.of("health", "20.0 / 20.0"),
                        List.of(),
                        "",
                        net.minecraft.world.item.ItemStack.EMPTY
                );
        String summary = entityInfo.toShortSummary();
        assertTrue(summary.contains("Zombie"));
        assertTrue(summary.contains("20.0 / 20.0"));
        assertFalse(summary.contains("minecraft:zombie"), "Entity short summary must hide raw entity registry ID");
    }
}
