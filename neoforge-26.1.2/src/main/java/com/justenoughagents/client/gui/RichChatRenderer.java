package com.justenoughagents.client.gui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;

/**
 * Renders Markdown (headings, bold, italic, inline/block code, bullets), Emoji, and inline Minecraft ItemStack icons
 * into both {@link JeaMainScreen} chat bubbles and {@link com.justenoughagents.client.hud.SightHudOverlay} response cards.
 */
public final class RichChatRenderer {
    public static final int ICON_SIZE = 10;
    private static final int ICON_GAP = 2;

    private static final int COL_HEADING = 0xFF93C5FD;
    private static final int COL_BOLD = 0xFFFFFFFF;
    private static final int COL_ITALIC = 0xFFFDE68A;
    private static final int COL_CODE_TEXT = 0xFF7DD3FC;
    private static final int COL_CODE_BG = 0xBB0B1220;
    private static final int COL_ITEM_LABEL = 0xFFBAE6FD;
    private static final int COL_BULLET = 0xFF60A5FA;

    public record DrawSegment(
            int xOffset,
            int width,
            Component text,
            int color,
            boolean codePill,
            ItemStack itemIcon
    ) {
        public boolean isIcon() {
            return itemIcon != null && !itemIcon.isEmpty();
        }
    }

    public record RenderedLine(
            List<DrawSegment> segments,
            boolean codeBlock,
            boolean heading
    ) {
        public static final RenderedLine EMPTY = new RenderedLine(List.of(), false, false);
    }

    private record AtomicToken(
            Component component,
            int width,
            int color,
            boolean codePill,
            ItemStack itemIcon,
            boolean whitespace
    ) {
    }

    private RichChatRenderer() {
    }

    public static ItemStack resolveItemStack(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return ItemStack.EMPTY;
        }
        try {
            Identifier ident = Identifier.tryParse(itemId.trim());
            if (ident == null || !BuiltInRegistries.ITEM.containsKey(ident)) {
                return ItemStack.EMPTY;
            }
            Item item = BuiltInRegistries.ITEM.getValue(ident);
            if (item == null || item == Items.AIR) {
                return ItemStack.EMPTY;
            }
            return new ItemStack(item);
        } catch (Throwable ignored) {
            return ItemStack.EMPTY;
        }
    }

    public static String resolveEntityName(String entityId) {
        return resolveEntityName(entityId, false);
    }

    public static String resolveEntityName(String entityId, boolean fallbackToTitleCase) {
        if (entityId == null || entityId.isBlank()) {
            return null;
        }
        try {
            Identifier ident = Identifier.tryParse(entityId.trim());
            if (ident != null && BuiltInRegistries.ENTITY_TYPE.containsKey(ident)) {
                EntityType<?> entityType = BuiltInRegistries.ENTITY_TYPE.getValue(ident);
                if (entityType != null) {
                    String desc = entityType.getDescription().getString();
                    if (desc != null && !desc.isBlank()) {
                        return desc;
                    }
                }
            }
        } catch (Throwable ignored) {
            if (fallbackToTitleCase) {
                return RichTextParser.formatEntityFallbackName(entityId);
            }
            return null;
        }
        return fallbackToTitleCase ? RichTextParser.formatEntityFallbackName(entityId) : null;
    }

    public static List<RenderedLine> layout(Font font, String markdown, int maxWidth, int defaultColor) {
        List<RenderedLine> out = new ArrayList<>();
        if (markdown == null || markdown.isEmpty()) {
            return out;
        }
        int safeWidth = Math.max(40, maxWidth);
        List<RichTextParser.ParsedLine> parsed = RichTextParser.parse(markdown);

        for (RichTextParser.ParsedLine line : parsed) {
            if (line.spans().isEmpty()) {
                out.add(RenderedLine.EMPTY);
                continue;
            }

            boolean isHeading = line.kind() == RichTextParser.LineKind.HEADING;
            boolean isCodeBlock = line.kind() == RichTextParser.LineKind.CODE_BLOCK;
            boolean isBullet = line.kind() == RichTextParser.LineKind.BULLET;
            int indentPx = isBullet ? Math.min(24, (line.indentSpaces() / 2) * 6) : 0;

            List<AtomicToken> tokens = new ArrayList<>();
            if (isBullet) {
                Component dot = Component.literal("\u2022 ").withStyle(Style.EMPTY.withBold(true));
                tokens.add(new AtomicToken(dot, font.width(dot), COL_BULLET, false, ItemStack.EMPTY, false));
            }

            for (RichTextParser.Span span : line.spans()) {
                if (span.kind() == RichTextParser.SpanKind.ENTITY) {
                    String entityName = resolveEntityName(span.itemId(), true);
                    if (entityName != null && !entityName.isBlank()) {
                        RichTextParser.SpanKind displayKind = resolvedEntityDisplayKind(span.fallbackKind(), isHeading);
                        appendTextTokens(font, entityName, displayKind, isHeading, defaultColor, tokens);
                        continue;
                    }
                    RichTextParser.SpanKind fallbackKind = span.fallbackKind() != null
                            ? span.fallbackKind()
                            : RichTextParser.SpanKind.TEXT;
                    if (isHeading && fallbackKind == RichTextParser.SpanKind.TEXT) {
                        fallbackKind = RichTextParser.SpanKind.BOLD;
                    }
                    appendTextTokens(font, span.text(), fallbackKind, isHeading, defaultColor, tokens);
                } else if (span.kind() == RichTextParser.SpanKind.ITEM) {
                    ItemStack stack = resolveItemStack(span.itemId());
                    if (!stack.isEmpty()) {
                        String label = stack.getHoverName().getString();
                        if (label == null || label.isBlank()) {
                            label = span.itemId();
                        }
                        boolean bold = isHeading || span.fallbackKind() == RichTextParser.SpanKind.BOLD;
                        boolean italic = !bold && span.fallbackKind() == RichTextParser.SpanKind.ITALIC;
                        Style itemStyle = Style.EMPTY.withBold(bold).withItalic(italic);
                        Component labelComp = Component.literal(label).withStyle(itemStyle);
                        int labelW = font.width(labelComp);
                        tokens.add(new AtomicToken(labelComp, ICON_SIZE + ICON_GAP + labelW,
                                isHeading ? COL_HEADING : COL_ITEM_LABEL, false, stack, false));
                        continue;
                    }
                    // Not a registered item — check if it resolves to a registered mob/entity
                    String entityName = resolveEntityName(span.itemId(), false);
                    if (entityName != null && !entityName.isBlank()) {
                        RichTextParser.SpanKind displayKind = resolvedEntityDisplayKind(span.fallbackKind(), isHeading);
                        appendTextTokens(font, entityName, displayKind, isHeading, defaultColor, tokens);
                        continue;
                    }
                    // Not a valid registered item or entity -> leave original text untouched
                    RichTextParser.SpanKind fallbackKind = span.fallbackKind() != null
                            ? span.fallbackKind()
                            : RichTextParser.SpanKind.TEXT;
                    if (isHeading && fallbackKind == RichTextParser.SpanKind.TEXT) {
                        fallbackKind = RichTextParser.SpanKind.BOLD;
                    }
                    appendTextTokens(font, span.text(), fallbackKind, isHeading, defaultColor, tokens);
                } else {
                    appendTextTokens(font, span.text(), span.kind(), isHeading, defaultColor, tokens);
                }
            }

            wrapTokens(font, tokens, safeWidth, indentPx, isBullet ? indentPx + 8 : indentPx, isCodeBlock, isHeading, out);
        }
        return out;
    }

    private static RichTextParser.SpanKind resolvedEntityDisplayKind(RichTextParser.SpanKind fallbackKind, boolean isHeading) {
        RichTextParser.SpanKind displayKind = fallbackKind != null ? fallbackKind : RichTextParser.SpanKind.TEXT;
        if (displayKind == RichTextParser.SpanKind.CODE) {
            displayKind = RichTextParser.SpanKind.TEXT;
        }
        if (isHeading && displayKind == RichTextParser.SpanKind.TEXT) {
            displayKind = RichTextParser.SpanKind.BOLD;
        }
        return displayKind;
    }

    private static void appendTextTokens(
            Font font,
            String text,
            RichTextParser.SpanKind kind,
            boolean isHeading,
            int defaultColor,
            List<AtomicToken> out
    ) {
        if (text == null || text.isEmpty()) {
            return;
        }
        Style style = switch (kind) {
            case BOLD -> Style.EMPTY.withBold(true);
            case ITALIC -> Style.EMPTY.withItalic(true);
            default -> isHeading ? Style.EMPTY.withBold(true) : Style.EMPTY;
        };
        int color = switch (kind) {
            case BOLD -> isHeading ? COL_HEADING : COL_BOLD;
            case ITALIC -> isHeading ? COL_HEADING : COL_ITALIC;
            case CODE -> COL_CODE_TEXT;
            default -> isHeading ? COL_HEADING : defaultColor;
        };
        boolean codePill = kind == RichTextParser.SpanKind.CODE;

        // Split into words and spaces while preserving CJK / long-token wrapping
        int i = 0;
        int len = text.length();
        while (i < len) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                int j = i + 1;
                while (j < len && Character.isWhitespace(text.charAt(j))) {
                    j++;
                }
                String ws = text.substring(i, j);
                Component comp = Component.literal(ws).withStyle(style);
                out.add(new AtomicToken(comp, font.width(comp), color, codePill, ItemStack.EMPTY, true));
                i = j;
            } else if (isCjkOrEmoji(c)) {
                int cp = text.codePointAt(i);
                int charCount = Character.charCount(cp);
                String ch = text.substring(i, i + charCount);
                Component comp = Component.literal(ch).withStyle(style);
                out.add(new AtomicToken(comp, font.width(comp), color, codePill, ItemStack.EMPTY, false));
                i += charCount;
            } else {
                int j = i + 1;
                while (j < len && !Character.isWhitespace(text.charAt(j)) && !isCjkOrEmoji(text.charAt(j))) {
                    j++;
                }
                String word = text.substring(i, j);
                Component comp = Component.literal(word).withStyle(style);
                int w = font.width(comp) + (codePill ? 2 : 0);
                out.add(new AtomicToken(comp, w, color, codePill, ItemStack.EMPTY, false));
                i = j;
            }
        }
    }

    private static boolean isCjkOrEmoji(char c) {
        return c >= 0x2E80 || Character.isHighSurrogate(c);
    }

    private static void wrapTokens(
            Font font,
            List<AtomicToken> tokens,
            int maxWidth,
            int firstIndent,
            int wrapIndent,
            boolean codeBlock,
            boolean heading,
            List<RenderedLine> out
    ) {
        List<DrawSegment> current = new ArrayList<>();
        int cursorX = firstIndent;

        for (AtomicToken tok : tokens) {
            if (tok.whitespace && current.isEmpty()) {
                continue;
            }
            // If a single non-icon word exceeds maxWidth on its own, hard-split it by character width
            if (!tok.itemIcon.isEmpty()) {
                if (!current.isEmpty() && cursorX + tok.width > maxWidth) {
                    out.add(new RenderedLine(current, codeBlock, heading));
                    current = new ArrayList<>();
                    cursorX = wrapIndent;
                }
                current.add(new DrawSegment(cursorX, tok.width, tok.component, tok.color, false, tok.itemIcon));
                cursorX += tok.width;
                continue;
            }

            if (cursorX + tok.width > maxWidth) {
                if (!current.isEmpty()) {
                    out.add(new RenderedLine(current, codeBlock, heading));
                    current = new ArrayList<>();
                    cursorX = wrapIndent;
                    if (tok.whitespace) {
                        continue;
                    }
                }
                // Still too wide for one line? Split string across lines
                if (cursorX + tok.width > maxWidth) {
                    String raw = tok.component.getString();
                    Style st = tok.component.getStyle();
                    int pos = 0;
                    while (pos < raw.length()) {
                        int avail = Math.max(16, maxWidth - cursorX);
                        String slice = font.plainSubstrByWidth(raw.substring(pos), avail);
                        if (slice.isEmpty()) {
                            int cp = raw.codePointAt(pos);
                            slice = raw.substring(pos, pos + Character.charCount(cp));
                        }
                        Component piece = Component.literal(slice).withStyle(st);
                        int pw = font.width(piece) + (tok.codePill ? 2 : 0);
                        current.add(new DrawSegment(cursorX, pw, piece, tok.color, tok.codePill, ItemStack.EMPTY));
                        pos += slice.length();
                        if (pos < raw.length()) {
                            out.add(new RenderedLine(current, codeBlock, heading));
                            current = new ArrayList<>();
                            cursorX = wrapIndent;
                        } else {
                            cursorX += pw;
                        }
                    }
                    continue;
                }
            }

            current.add(new DrawSegment(cursorX, tok.width, tok.component, tok.color, tok.codePill, ItemStack.EMPTY));
            cursorX += tok.width;
        }

        if (!current.isEmpty()) {
            out.add(new RenderedLine(current, codeBlock, heading));
        }
    }

    public static void renderLine(GuiGraphicsExtractor g, Font font, RenderedLine line, int x, int y, int maxWidth) {
        if (line == null) {
            return;
        }
        if (line.codeBlock()) {
            g.fill(x - 2, y - 1, x + maxWidth, y + 10, COL_CODE_BG);
        }
        for (DrawSegment seg : line.segments()) {
            int sx = x + seg.xOffset();
            if (seg.isIcon()) {
                float scale = ICON_SIZE / 16.0f;
                g.pose().pushMatrix();
                try {
                    g.pose().translate((float) sx, (float) (y - 1));
                    g.pose().scale(scale, scale);
                    g.item(seg.itemIcon(), 0, 0);
                } finally {
                    g.pose().popMatrix();
                }
                g.text(font, seg.text(), sx + ICON_SIZE + ICON_GAP, y, seg.color(), line.heading());
            } else {
                if (seg.codePill() && !line.codeBlock()) {
                    g.fill(sx - 1, y - 1, sx + seg.width() - 1, y + 9, COL_CODE_BG);
                }
                g.text(font, seg.text(), sx, y, seg.color(), line.heading());
            }
        }
    }
}
