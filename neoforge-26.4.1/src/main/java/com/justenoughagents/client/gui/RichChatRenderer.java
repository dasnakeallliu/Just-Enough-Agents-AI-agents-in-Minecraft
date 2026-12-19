package com.justenoughagents.client.gui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Renders Markdown-formatted text, Unicode/shortcode emojis, and inline Minecraft {@link ItemStack}
 * icons using verified NeoForge 26.4 {@link GuiGraphicsExtractor} APIs.
 * Shared by both {@link JeaMainScreen} chat bubbles and {@link com.justenoughagents.client.hud.SightHudOverlay}.
 */
public final class RichChatRenderer {
    public static final int ICON_SIZE = 9;
    private static final int ICON_ADVANCE = ICON_SIZE + 2;
    private static final int MAX_CACHE_ENTRIES = 512;

    private static final ConcurrentHashMap<String, ItemStack> ITEM_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, String> ENTITY_NAME_CACHE = new ConcurrentHashMap<>();

    public record VisualSegment(
            String text,
            ItemStack itemStack,
            boolean bold,
            boolean italic,
            boolean code,
            int colorOverride,
            int pixelWidth
    ) {
        public boolean hasIcon() {
            return itemStack != null && !itemStack.isEmpty();
        }
    }

    public record VisualLine(
            MarkdownTextParser.LineKind kind,
            int indentPx,
            List<VisualSegment> segments
    ) {
        public static VisualLine empty() {
            return new VisualLine(MarkdownTextParser.LineKind.NORMAL, 0, List.of());
        }
    }

    private RichChatRenderer() {
    }

    public static boolean isValidItemId(String id) {
        return !resolveItemStack(id).isEmpty();
    }

    public static String resolveItemDisplayName(String id) {
        ItemStack stack = resolveItemStack(id);
        if (stack.isEmpty()) {
            return null;
        }
        try {
            String name = stack.getHoverName().getString();
            if (name != null && !name.isBlank()) {
                return name;
            }
        } catch (Throwable ignored) {
        }
        return id;
    }

    public static ItemStack resolveItemStack(String id) {
        if (id == null || id.isBlank() || !id.contains(":")) {
            return ItemStack.EMPTY;
        }
        ItemStack cached = ITEM_CACHE.get(id);
        if (cached != null) {
            return cached;
        }
        ItemStack resolved = ItemStack.EMPTY;
        try {
            Identifier rl = Identifier.tryParse(id);
            if (rl != null && BuiltInRegistries.ITEM.containsKey(rl)) {
                Item item = BuiltInRegistries.ITEM.getValue(rl);
                if (item != null && item != Items.AIR) {
                    ItemStack stack = new ItemStack(item);
                    if (!stack.isEmpty()) {
                        resolved = stack;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (ITEM_CACHE.size() >= MAX_CACHE_ENTRIES) {
            ITEM_CACHE.clear();
        }
        ITEM_CACHE.put(id, resolved);
        return resolved;
    }

    public static String resolveEntityDisplayName(String id) {
        if (id == null || id.isBlank() || !id.contains(":")) {
            return null;
        }
        String cached = ENTITY_NAME_CACHE.get(id);
        if (cached != null) {
            return cached.isEmpty() ? null : cached;
        }
        String resolved = "";
        try {
            Identifier rl = Identifier.tryParse(id);
            if (rl != null && BuiltInRegistries.ENTITY_TYPE.containsKey(rl)) {
                EntityType<?> entityType = BuiltInRegistries.ENTITY_TYPE.getValue(rl);
                if (entityType != null) {
                    String name = entityType.getDescription().getString();
                    if (name != null && !name.isBlank()) {
                        resolved = name;
                    } else {
                        String fallback = MarkdownTextParser.formatEntityFallbackName(id);
                        resolved = fallback != null ? fallback : "";
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (ENTITY_NAME_CACHE.size() >= MAX_CACHE_ENTRIES) {
            ENTITY_NAME_CACHE.clear();
        }
        ENTITY_NAME_CACHE.put(id, resolved);
        return resolved.isEmpty() ? null : resolved;
    }

    public static List<VisualLine> layout(Font font, String rawText, int maxWidth) {
        List<VisualLine> out = new ArrayList<>();
        if (rawText == null || rawText.isEmpty() || maxWidth <= 12) {
            return out;
        }
        List<MarkdownTextParser.ParsedLine> parsedLines = MarkdownTextParser.parseWithNames(
                rawText,
                RichChatRenderer::resolveItemDisplayName,
                RichChatRenderer::resolveEntityDisplayName
        );
        for (MarkdownTextParser.ParsedLine pl : parsedLines) {
            if (pl.kind() == MarkdownTextParser.LineKind.DIVIDER) {
                out.add(new VisualLine(MarkdownTextParser.LineKind.DIVIDER, 0, List.of()));
                continue;
            }
            if (pl.spans().isEmpty()) {
                out.add(VisualLine.empty());
                continue;
            }

            int indentPx = pl.indentSpaces() * 3 + (pl.kind() == MarkdownTextParser.LineKind.QUOTE ? 6 : 0);
            int lineMaxW = Math.max(24, maxWidth - indentPx);

            List<VisualSegment> currentSegs = new ArrayList<>();
            int cursorW = 0;

            for (MarkdownTextParser.Span span : pl.spans()) {
                if (span.isItem()) {
                    ItemStack stack = resolveItemStack(span.itemId());
                    String label = span.text();
                    if (!stack.isEmpty() && (label == null || label.isBlank() || label.equals(span.itemId()))) {
                        String hoverName = resolveItemDisplayName(span.itemId());
                        if (hoverName != null && !hoverName.isBlank()) {
                            label = hoverName;
                        }
                    }
                    int textW = measureStyled(font, label, span.bold(), span.italic());
                    int totalW = (stack.isEmpty() ? 0 : ICON_ADVANCE) + textW;

                    if (cursorW > 0 && cursorW + totalW > lineMaxW) {
                        out.add(new VisualLine(pl.kind(), indentPx, currentSegs));
                        currentSegs = new ArrayList<>();
                        cursorW = 0;
                    }
                    // If even a single item+label exceeds lineMaxW, trim label to fit cleanly
                    if (totalW > lineMaxW) {
                        int availTextW = Math.max(12, lineMaxW - (stack.isEmpty() ? 0 : ICON_ADVANCE));
                        label = font.plainSubstrByWidth(label, availTextW);
                        textW = measureStyled(font, label, span.bold(), span.italic());
                        totalW = (stack.isEmpty() ? 0 : ICON_ADVANCE) + textW;
                    }
                    currentSegs.add(new VisualSegment(label, stack, span.bold(), span.italic(), span.code(), span.colorOverride(), totalW));
                    cursorW += totalW;
                } else {
                    String remaining = span.text();
                    while (!remaining.isEmpty()) {
                        int avail = lineMaxW - cursorW;
                        int fullW = measureStyled(font, remaining, span.bold(), span.italic());
                        if (fullW <= avail) {
                            currentSegs.add(new VisualSegment(remaining, ItemStack.EMPTY, span.bold(), span.italic(), span.code(), span.colorOverride(), fullW));
                            cursorW += fullW;
                            break;
                        }

                        // Find best wrap point within avail
                        int cut = findWrapCut(font, remaining, avail, span.bold(), span.italic(), cursorW == 0);
                        if (cut <= 0) {
                            // Push current line and retry on a fresh line
                            if (!currentSegs.isEmpty()) {
                                out.add(new VisualLine(pl.kind(), indentPx, currentSegs));
                                currentSegs = new ArrayList<>();
                                cursorW = 0;
                                remaining = remaining.stripLeading();
                                continue;
                            }
                            // Force at least 1 code point on an empty line to guarantee progress
                            cut = Character.charCount(remaining.codePointAt(0));
                        }
                        String piece = remaining.substring(0, cut);
                        int pieceW = measureStyled(font, piece, span.bold(), span.italic());
                        currentSegs.add(new VisualSegment(piece, ItemStack.EMPTY, span.bold(), span.italic(), span.code(), span.colorOverride(), pieceW));
                        out.add(new VisualLine(pl.kind(), indentPx, currentSegs));
                        currentSegs = new ArrayList<>();
                        cursorW = 0;
                        remaining = remaining.substring(cut).stripLeading();
                    }
                }
            }

            if (!currentSegs.isEmpty()) {
                out.add(new VisualLine(pl.kind(), indentPx, currentSegs));
            }
        }
        return out;
    }

    private static int findWrapCut(Font font, String text, int maxW, boolean bold, boolean italic, boolean atLineStart) {
        if (maxW <= 0) return 0;
        int lastSpace = -1;
        int lastFit = 0;
        int i = 0;
        while (i < text.length()) {
            int next = i + Character.charCount(text.codePointAt(i));
            int w = measureStyled(font, text.substring(0, next), bold, italic);
            if (w > maxW) {
                break;
            }
            lastFit = next;
            if (Character.isWhitespace(text.codePointAt(i))) {
                lastSpace = next;
            }
            i = next;
        }
        if (lastSpace > 0) {
            return lastSpace;
        }
        return atLineStart ? lastFit : 0;
    }

    private static int measureStyled(Font font, String text, boolean bold, boolean italic) {
        if (text == null || text.isEmpty()) return 0;
        if (!bold && !italic) {
            return font.width(text);
        }
        return font.width(buildStyledComponent(text, bold, italic));
    }

    private static MutableComponent buildStyledComponent(String text, boolean bold, boolean italic) {
        Style style = Style.EMPTY.withBold(bold).withItalic(italic);
        return Component.literal(text).withStyle(style);
    }

    public static void drawLine(GuiGraphicsExtractor g, Font font, VisualLine line, int x, int y, int maxWidth, int defaultColor) {
        if (line == null) return;
        if (line.kind() == MarkdownTextParser.LineKind.DIVIDER) {
            g.fill(x, y + 4, x + Math.max(20, maxWidth - 4), y + 5, 0xFF334155);
            return;
        }
        if (line.kind() == MarkdownTextParser.LineKind.QUOTE) {
            g.fill(x + 1, y, x + 3, y + 9, 0xFF64748B);
        }
        if (line.kind() == MarkdownTextParser.LineKind.CODE_LINE) {
            g.fill(x - 1, y - 1, x + Math.max(20, maxWidth), y + 9, 0x880B1220);
        }

        int cursorX = x + line.indentPx();
        for (VisualSegment seg : line.segments()) {
            int color = seg.colorOverride() != 0 ? seg.colorOverride() : defaultColor;

            if (seg.code() && line.kind() != MarkdownTextParser.LineKind.CODE_LINE && seg.pixelWidth() > 0) {
                g.fill(cursorX - 1, y - 1, cursorX + seg.pixelWidth() + 1, y + 9, 0x880B1220);
            }

            if (seg.hasIcon()) {
                float scale = ICON_SIZE / 16.0f;
                g.pose().pushMatrix();
                try {
                    g.pose().translate((float) cursorX, (float) (y - 1));
                    g.pose().scale(scale, scale);
                    g.item(seg.itemStack(), 0, 0);
                } finally {
                    g.pose().popMatrix();
                }
                cursorX += ICON_ADVANCE;
            }

            if (seg.text() != null && !seg.text().isEmpty()) {
                if (seg.bold() || seg.italic()) {
                    MutableComponent comp = buildStyledComponent(seg.text(), seg.bold(), seg.italic());
                    g.text(font, comp.getVisualOrderText(), cursorX, y, color, false);
                    cursorX += font.width(comp);
                } else {
                    g.text(font, seg.text(), cursorX, y, color, false);
                    cursorX += font.width(seg.text());
                }
            }
        }
    }
}
