package com.justenoughagents.client.gui;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ChatMarkdownParserTest {

    private static final Set<String> VALID_ITEMS = Set.of(
            "minecraft:piston",
            "minecraft:diamond",
            "minecraft:iron_ingot",
            "ae2:drive"
    );

    private static final Map<String, String> VALID_ENTITIES = Map.of(
            "minecraft:zombie", "Zombie",
            "minecraft:creeper", "Creeper",
            "minecraft:iron_golem", "Iron Golem",
            "minecraft:ender_dragon", "Ender Dragon",
            "minecraft:diamond", "ShouldNotOverrideItem"
    );

    @Test
    void sanitizesEmojisWithoutTofuAndPreservesCjk() {
        String raw = "✅ Done! ⛏️ Mine 💎 and 📦 store it. 🧠 Think! 中文テスト 🥳";
        String clean = ChatMarkdownParser.sanitizeEmojis(raw);
        assertTrue(clean.contains("[OK]"));
        assertTrue(clean.contains("[Mine]"));
        assertTrue(clean.contains("[Gem]"));
        assertTrue(clean.contains("[Box]"));
        assertTrue(clean.contains("[Think]"));
        assertTrue(clean.contains("中文テスト"));
        assertTrue(clean.contains("[*]"));
        // Verify zero supplementary-plane emoji codepoints remain
        assertTrue(clean.codePoints().noneMatch(cp -> cp >= 0x1F000 && cp <= 0x1FAFF));
    }

    @Test
    void parsesHeadingsBulletsBoldItalicCode() {
        String md = """
                # Factory Plan
                - Use **bold text** and *italic hint*
                - Run `setblock ~ ~ ~ stone`
                ```
                /say hello
                ```
                """;
        List<ChatMarkdownParser.ParsedLine> lines = ChatMarkdownParser.parseLines(md, VALID_ITEMS::contains);
        assertEquals(ChatMarkdownParser.LineKind.HEADING_1, lines.get(0).kind());
        assertEquals("Factory Plan", lines.get(0).spans().get(0).text());
        assertTrue(lines.get(0).spans().get(0).bold());

        assertEquals(ChatMarkdownParser.LineKind.BULLET, lines.get(1).kind());
        assertTrue(lines.get(1).spans().stream().anyMatch(s -> s.bold() && s.text().equals("bold text")));
        assertTrue(lines.get(1).spans().stream().anyMatch(s -> s.italic() && s.text().equals("italic hint")));

        assertEquals(ChatMarkdownParser.LineKind.BULLET, lines.get(2).kind());
        assertTrue(lines.get(2).spans().stream().anyMatch(s -> s.code() && s.text().contains("setblock")));

        assertEquals(ChatMarkdownParser.LineKind.CODE_BLOCK, lines.get(3).kind());
        assertTrue(lines.get(3).spans().get(0).code());
    }

    @Test
    void detectsInlineItemIconsHidesRawTagsAndLeavesInvalidTextUntouched() {
        String md = "Craft [item:minecraft:diamond], `ae2:drive`, **minecraft:piston**, and minecraft:iron_ingot. Keep [item:fake:missing], foo:bar, and http://127.0.0.1:25580 untouched.";
        List<ChatMarkdownParser.ParsedLine> lines = ChatMarkdownParser.parseLines(md, VALID_ITEMS::contains);
        assertEquals(1, lines.size());
        List<ChatMarkdownParser.Span> spans = lines.get(0).spans();

        List<ChatMarkdownParser.Span> itemSpans = spans.stream()
                .filter(s -> s.kind() == ChatMarkdownParser.SpanKind.ITEM_ICON)
                .toList();
        assertEquals(4, itemSpans.size());
        assertEquals("minecraft:diamond", itemSpans.get(0).itemId());
        assertEquals("", itemSpans.get(0).text());
        assertEquals("ae2:drive", itemSpans.get(1).itemId());
        assertEquals("", itemSpans.get(1).text());
        assertTrue(itemSpans.get(1).code());
        assertEquals("minecraft:piston", itemSpans.get(2).itemId());
        assertEquals("", itemSpans.get(2).text());
        assertTrue(itemSpans.get(2).bold());
        assertEquals("minecraft:iron_ingot", itemSpans.get(3).itemId());
        assertEquals("", itemSpans.get(3).text());
        assertFalse(itemSpans.get(3).italic());

        String plainCombined = spans.stream()
                .filter(s -> s.kind() == ChatMarkdownParser.SpanKind.TEXT)
                .map(ChatMarkdownParser.Span::text)
                .reduce("", String::concat);
        assertTrue(plainCombined.contains("[item:fake:missing]"));
        assertTrue(plainCombined.contains("foo:bar"));
        assertTrue(plainCombined.contains("http://127.0.0.1:25580"));
        assertFalse(plainCombined.contains("minecraft:diamond"));
        assertFalse(plainCombined.contains("minecraft:iron_ingot"));
    }

    @Test
    void hidesMobAndEntityTagsRendersCleanNamesAndPreservesItemIcons() {
        String md = "Fight [mob:minecraft:zombie], [entity:minecraft:ender_dragon], `minecraft:zombie`, **minecraft:creeper**, and minecraft:iron_golem with [item:minecraft:diamond] or minecraft:diamond. Keep [mob:fake:missing], foo:bar, and http://127.0.0.1:25580 untouched.";
        List<ChatMarkdownParser.ParsedLine> lines = ChatMarkdownParser.parseLines(
                md, VALID_ITEMS::contains, VALID_ENTITIES::get);
        assertEquals(1, lines.size());
        List<ChatMarkdownParser.Span> spans = lines.get(0).spans();

        List<ChatMarkdownParser.Span> entitySpans = spans.stream()
                .filter(s -> s.kind() == ChatMarkdownParser.SpanKind.ENTITY_NAME)
                .toList();
        assertEquals(5, entitySpans.size());
        assertEquals("minecraft:zombie", entitySpans.get(0).itemId());
        assertEquals("Zombie", entitySpans.get(0).text());
        assertFalse(entitySpans.get(0).code());

        assertEquals("minecraft:ender_dragon", entitySpans.get(1).itemId());
        assertEquals("Ender Dragon", entitySpans.get(1).text());

        assertEquals("minecraft:zombie", entitySpans.get(2).itemId());
        assertEquals("Zombie", entitySpans.get(2).text());
        assertFalse(entitySpans.get(2).code());

        assertEquals("minecraft:creeper", entitySpans.get(3).itemId());
        assertEquals("Creeper", entitySpans.get(3).text());
        assertTrue(entitySpans.get(3).bold());

        assertEquals("minecraft:iron_golem", entitySpans.get(4).itemId());
        assertEquals("Iron Golem", entitySpans.get(4).text());

        // Item icons still resolve and take priority over entity resolver for bare IDs
        List<ChatMarkdownParser.Span> itemSpans = spans.stream()
                .filter(s -> s.kind() == ChatMarkdownParser.SpanKind.ITEM_ICON)
                .toList();
        assertEquals(2, itemSpans.size());
        assertEquals("minecraft:diamond", itemSpans.get(0).itemId());
        assertEquals("minecraft:diamond", itemSpans.get(1).itemId());

        String allRenderedText = spans.stream()
                .map(ChatMarkdownParser.Span::text)
                .reduce("", String::concat);
        assertTrue(allRenderedText.contains("Zombie"));
        assertTrue(allRenderedText.contains("Ender Dragon"));
        assertTrue(allRenderedText.contains("Creeper"));
        assertTrue(allRenderedText.contains("Iron Golem"));
        assertTrue(allRenderedText.contains("[mob:fake:missing]"));
        assertTrue(allRenderedText.contains("foo:bar"));
        assertTrue(allRenderedText.contains("http://127.0.0.1:25580"));
        assertFalse(allRenderedText.contains("minecraft:zombie"));
        assertFalse(allRenderedText.contains("minecraft:creeper"));
        assertFalse(allRenderedText.contains("minecraft:iron_golem"));
        assertFalse(allRenderedText.contains("minecraft:ender_dragon"));
        assertFalse(allRenderedText.contains("[mob:minecraft:"));
        assertFalse(allRenderedText.contains("[entity:minecraft:"));
    }

    @Test
    void explicitMobAndEntityTagsFallBackToTitleCaseWithoutRegistryResolver() {
        String md = "Summon [mob:minecraft:iron_golem] and [entity:alexsmobs:grizzly_bear], ignore bare foo:bar.";
        List<ChatMarkdownParser.ParsedLine> lines = ChatMarkdownParser.parseLines(md, VALID_ITEMS::contains);
        assertEquals(1, lines.size());
        List<ChatMarkdownParser.Span> spans = lines.get(0).spans();

        List<ChatMarkdownParser.Span> entitySpans = spans.stream()
                .filter(s -> s.kind() == ChatMarkdownParser.SpanKind.ENTITY_NAME)
                .toList();
        assertEquals(2, entitySpans.size());
        assertEquals("Iron Golem", entitySpans.get(0).text());
        assertEquals("Grizzly Bear", entitySpans.get(1).text());

        String plainCombined = spans.stream()
                .filter(s -> s.kind() == ChatMarkdownParser.SpanKind.TEXT)
                .map(ChatMarkdownParser.Span::text)
                .reduce("", String::concat);
        assertTrue(plainCombined.contains("foo:bar"));
        assertFalse(plainCombined.contains("[mob:"));
        assertFalse(plainCombined.contains("[entity:"));
    }
}
