package com.justenoughagents.client.gui;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MarkdownParserTest {

    private static final Set<String> VALID_ITEMS = Set.of(
            "minecraft:piston",
            "minecraft:diamond",
            "ae2:drive"
    );

    private static final Map<String, String> ITEM_DISPLAY_NAMES = Map.of(
            "minecraft:piston", "Piston",
            "minecraft:diamond", "Diamond",
            "ae2:drive", "ME Drive"
    );

    private static final Map<String, String> ENTITY_DISPLAY_NAMES = Map.of(
            "minecraft:zombie", "Zombie",
            "minecraft:creeper", "Creeper",
            "minecraft:wither_skeleton", "Wither Skeleton",
            "twilightforest:naga", "Naga"
    );

    @Test
    void parsesHeadingsBulletsBoldItalicCodeAndItemIcons() {
        String md = """
                # Crafting Guide
                - Use **Iron** and *Redstone* for [item:minecraft:diamond]
                - Craft `minecraft:piston` or ae2:drive with `ae2:drive` and `foo_bar`
                """;
        List<MarkdownParser.ParsedLine> lines = MarkdownParser.parse(md.trim(), VALID_ITEMS::contains);
        assertEquals(3, lines.size());

        assertEquals(MarkdownParser.LineKind.HEADING, lines.get(0).kind());
        assertEquals(1, lines.get(0).headingLevel());
        assertEquals("Crafting Guide", lines.get(0).tokens().get(0).text());

        assertEquals(MarkdownParser.LineKind.BULLET, lines.get(1).kind());
        assertTrue(lines.get(1).tokens().stream().anyMatch(t -> t.kind() == MarkdownParser.TokenKind.BOLD && "Iron".equals(t.text())));
        assertTrue(lines.get(1).tokens().stream().anyMatch(t -> t.kind() == MarkdownParser.TokenKind.ITALIC && "Redstone".equals(t.text())));
        assertTrue(lines.get(1).tokens().stream().anyMatch(t -> t.kind() == MarkdownParser.TokenKind.ITEM_ICON && "minecraft:diamond".equals(t.itemId())));

        assertEquals(MarkdownParser.LineKind.BULLET, lines.get(2).kind());
        assertTrue(lines.get(2).tokens().stream().anyMatch(t -> t.kind() == MarkdownParser.TokenKind.ITEM_ICON && "minecraft:piston".equals(t.itemId())));
        assertTrue(lines.get(2).tokens().stream().anyMatch(t -> t.kind() == MarkdownParser.TokenKind.ITEM_ICON && "ae2:drive".equals(t.itemId())));
        assertTrue(lines.get(2).tokens().stream().anyMatch(t -> t.kind() == MarkdownParser.TokenKind.CODE && "foo_bar".equals(t.text())));
    }

    @Test
    void ignoresUrlsAndUnknownItemIds() {
        String md = "Visit https://example.com or craft fake:unknown_item and minecraft:piston";
        List<MarkdownParser.ParsedLine> lines = MarkdownParser.parse(md, VALID_ITEMS::contains);
        assertEquals(1, lines.size());
        List<MarkdownParser.Token> tokens = lines.get(0).tokens();
        long itemIcons = tokens.stream().filter(t -> t.kind() == MarkdownParser.TokenKind.ITEM_ICON).count();
        assertEquals(1, itemIcons);
        assertEquals("minecraft:piston", tokens.stream().filter(t -> t.kind() == MarkdownParser.TokenKind.ITEM_ICON).findFirst().orElseThrow().itemId());
    }

    @Test
    void normalizesEmojisWithoutNonBmpTofu() {
        String normalized = MarkdownParser.normalizeEmojis("✅ Done! 🔥 Hot tip 💡 and 🚀 + 🦖");
        assertTrue(normalized.contains("✔"));
        assertTrue(normalized.contains("[Fire]"));
        assertTrue(normalized.contains("[Tip]"));
        assertTrue(normalized.contains("[Go]"));
        assertTrue(normalized.codePoints().noneMatch(cp -> cp >= 0x1F000));
    }

    @Test
    void replacesValidItemMentionsWithLocalizedDisplayNameAndHidesRawTags() {
        String md = "Use [item:minecraft:diamond], `minecraft:piston`, **ae2:drive**, and minecraft:piston.";
        List<MarkdownParser.ParsedLine> lines = MarkdownParser.parse(md, ITEM_DISPLAY_NAMES::get);
        assertEquals(1, lines.size());
        List<MarkdownParser.Token> tokens = lines.get(0).tokens();

        List<MarkdownParser.Token> iconTokens = tokens.stream()
                .filter(t -> t.kind() == MarkdownParser.TokenKind.ITEM_ICON)
                .toList();
        assertEquals(4, iconTokens.size());

        assertEquals("minecraft:diamond", iconTokens.get(0).itemId());
        assertEquals("Diamond", iconTokens.get(0).text());
        assertEquals("minecraft:piston", iconTokens.get(1).itemId());
        assertEquals("Piston", iconTokens.get(1).text());
        assertEquals("ae2:drive", iconTokens.get(2).itemId());
        assertEquals("ME Drive", iconTokens.get(2).text());
        assertEquals("minecraft:piston", iconTokens.get(3).itemId());
        assertEquals("Piston", iconTokens.get(3).text());

        // Raw tags must not leak into any rendered token text
        for (MarkdownParser.Token tok : tokens) {
            assertFalse(tok.text().contains("[item:"), "Raw [item: tag leaked: " + tok.text());
            assertFalse(tok.text().contains("minecraft:diamond"), "Raw item id leaked: " + tok.text());
            assertFalse(tok.text().contains("minecraft:piston"), "Raw item id leaked: " + tok.text());
            assertFalse(tok.text().contains("ae2:drive"), "Raw item id leaked: " + tok.text());
        }
        // Trailing period after bare item id is preserved as text
        assertEquals(".", tokens.get(tokens.size() - 1).text());
    }

    @Test
    void leavesUnresolvedItemMentionsUntouched() {
        String md = "Keep [item:fake:nope], `fake:code_item`, **fake:bold_item**, and fake:bare_item untouched";
        List<MarkdownParser.ParsedLine> lines = MarkdownParser.parse(md, ITEM_DISPLAY_NAMES::get);
        assertEquals(1, lines.size());
        List<MarkdownParser.Token> tokens = lines.get(0).tokens();

        assertTrue(tokens.stream().noneMatch(t -> t.kind() == MarkdownParser.TokenKind.ITEM_ICON));
        assertTrue(tokens.stream().anyMatch(t -> t.kind() == MarkdownParser.TokenKind.TEXT && "[item:fake:nope]".equals(t.text())));
        assertTrue(tokens.stream().anyMatch(t -> t.kind() == MarkdownParser.TokenKind.CODE && "fake:code_item".equals(t.text())));
        assertTrue(tokens.stream().anyMatch(t -> t.kind() == MarkdownParser.TokenKind.BOLD && "fake:bold_item".equals(t.text())));
        assertTrue(tokens.stream().anyMatch(t -> t.kind() == MarkdownParser.TokenKind.TEXT && "fake:bare_item".equals(t.text())));
    }

    @Test
    void replacesMobAndEntityMentionsWithCleanLocalizedNameAndHidesRawTags() {
        String md = "Fight [mob:minecraft:zombie], [entity:minecraft:wither_skeleton], `minecraft:zombie`, **minecraft:creeper**, and twilightforest:naga with [item:minecraft:diamond].";
        List<MarkdownParser.ParsedLine> lines = MarkdownParser.parse(md, ITEM_DISPLAY_NAMES::get, ENTITY_DISPLAY_NAMES::get);
        assertEquals(1, lines.size());
        List<MarkdownParser.Token> tokens = lines.get(0).tokens();

        // Only the real item produces an ITEM_ICON
        List<MarkdownParser.Token> iconTokens = tokens.stream()
                .filter(t -> t.kind() == MarkdownParser.TokenKind.ITEM_ICON)
                .toList();
        assertEquals(1, iconTokens.size());
        assertEquals("minecraft:diamond", iconTokens.get(0).itemId());
        assertEquals("Diamond", iconTokens.get(0).text());

        // Reconstruct rendered text
        StringBuilder rendered = new StringBuilder();
        for (MarkdownParser.Token tok : tokens) {
            rendered.append(tok.text());
            assertFalse(tok.text().contains("[mob:"), "Raw [mob: tag leaked: " + tok.text());
            assertFalse(tok.text().contains("[entity:"), "Raw [entity: tag leaked: " + tok.text());
            assertFalse(tok.text().contains("minecraft:zombie"), "Raw entity id leaked: " + tok.text());
            assertFalse(tok.text().contains("minecraft:wither_skeleton"), "Raw entity id leaked: " + tok.text());
            assertFalse(tok.text().contains("minecraft:creeper"), "Raw entity id leaked: " + tok.text());
            assertFalse(tok.text().contains("twilightforest:naga"), "Raw entity id leaked: " + tok.text());
        }
        assertEquals("Fight Zombie, Wither Skeleton, Zombie, Creeper, and Naga with Diamond.", rendered.toString());
        assertTrue(tokens.stream().anyMatch(t -> t.kind() == MarkdownParser.TokenKind.BOLD && "Creeper".equals(t.text())));
        assertTrue(tokens.stream().noneMatch(t -> t.kind() == MarkdownParser.TokenKind.CODE));
    }

    @Test
    void fallsBackToTitleCaseForExplicitMobAndEntityTagsWithoutRegistry() {
        String md = "Watch out for [mob:minecraft:elder_guardian] and [entity:custommod:shadow_wolf] or `[mob:minecraft:ender_dragon]`";
        List<MarkdownParser.ParsedLine> lines = MarkdownParser.parse(md, ITEM_DISPLAY_NAMES::get);
        assertEquals(1, lines.size());
        String rendered = lines.get(0).tokens().stream().map(MarkdownParser.Token::text).reduce("", String::concat);
        assertEquals("Watch out for Elder Guardian and Shadow Wolf or Ender Dragon", rendered);
        assertTrue(lines.get(0).tokens().stream().noneMatch(t -> t.kind() == MarkdownParser.TokenKind.ITEM_ICON));
    }

    @Test
    void prefersItemIconOverEntityForBareIdAndLeavesUnresolvedStringsUntouched() {
        Map<String, String> items = Map.of("minecraft:armor_stand", "Armor Stand", "minecraft:diamond", "Diamond");
        Map<String, String> entities = Map.of("minecraft:armor_stand", "Armor Stand", "minecraft:zombie", "Zombie");
        String md = "Place minecraft:armor_stand near [entity:minecraft:armor_stand], minecraft:zombie, and fake:not_a_mob";
        List<MarkdownParser.ParsedLine> lines = MarkdownParser.parse(md, items::get, entities::get);
        assertEquals(1, lines.size());
        List<MarkdownParser.Token> tokens = lines.get(0).tokens();

        List<MarkdownParser.Token> icons = tokens.stream().filter(t -> t.kind() == MarkdownParser.TokenKind.ITEM_ICON).toList();
        assertEquals(1, icons.size());
        assertEquals("minecraft:armor_stand", icons.get(0).itemId());

        String rendered = tokens.stream().map(MarkdownParser.Token::text).reduce("", String::concat);
        assertEquals("Place Armor Stand near Armor Stand, Zombie, and fake:not_a_mob", rendered);
    }
}
