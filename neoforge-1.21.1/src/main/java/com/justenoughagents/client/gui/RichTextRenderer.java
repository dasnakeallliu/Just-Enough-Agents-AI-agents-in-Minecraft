package com.justenoughagents.client.gui;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Renders parsed Markdown + normalized Emojis + inline Minecraft ItemStack icons
 * into both JeaMainScreen chat bubbles and the SightHudOverlay response card.
 */
public final class RichTextRenderer {
    public static final int ICON_ADVANCE_PX = 12;
    private static final float ICON_SCALE = 0.625f; // 16 * 0.625 = 10px icon inside 11-12px line

    private static final int COL_HEADING = 0xFF93C5FD;
    private static final int COL_BOLD = 0xFFFFFFFF;
    private static final int COL_ITALIC = 0xFFFDE68A;
    private static final int COL_CODE_TEXT = 0xFF7DD3FC;
    private static final int COL_CODE_BG = 0xFF0F172A;
    private static final int COL_ITEM_TEXT = 0xFFA7F3D0;
    private static final int COL_QUOTE = 0xFF94A3B8;

    private static final String NO_ENTITY = "";
    private static final Map<String, ItemStack> ITEM_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, String> ENTITY_NAME_CACHE = new ConcurrentHashMap<>();

    private RichTextRenderer() {
    }

    public sealed interface Segment permits TextSegment, IconSegment {
        int widthPx();
    }

    public record TextSegment(Component component, int color, boolean codeBg, int widthPx) implements Segment {
    }

    public record IconSegment(ItemStack stack, int widthPx) implements Segment {
    }

    public record WrappedRichLine(MarkdownParser.LineKind kind, int indentPx, List<Segment> segments) {
    }

    public static boolean isValidItemId(String id) {
        return !resolveItemStack(id).isEmpty();
    }

    public static String resolveItemDisplayName(String id) {
        ItemStack stack = resolveItemStack(id);
        if (stack.isEmpty()) {
            return null;
        }
        String hoverName = stack.getHoverName().getString();
        return (hoverName == null || hoverName.isBlank()) ? id : hoverName;
    }

    public static String resolveEntityDisplayName(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        String cached = ENTITY_NAME_CACHE.computeIfAbsent(id, key -> {
            try {
                ResourceLocation rl = ResourceLocation.tryParse(key);
                if (rl == null) {
                    return NO_ENTITY;
                }
                return BuiltInRegistries.ENTITY_TYPE.getOptional(rl)
                        .map(entityType -> {
                            String name = entityType.getDescription().getString();
                            return (name != null && !name.isBlank()) ? name : NO_ENTITY;
                        })
                        .orElse(NO_ENTITY);
            } catch (Throwable ignored) {
                return NO_ENTITY;
            }
        });
        return cached.isEmpty() ? null : cached;
    }

    public static ItemStack resolveItemStack(String id) {
        if (id == null || id.isBlank()) {
            return ItemStack.EMPTY;
        }
        return ITEM_CACHE.computeIfAbsent(id, key -> {
            try {
                ResourceLocation rl = ResourceLocation.tryParse(key);
                if (rl == null || !BuiltInRegistries.ITEM.containsKey(rl)) {
                    return ItemStack.EMPTY;
                }
                Item item = BuiltInRegistries.ITEM.get(rl);
                if (item == Items.AIR) {
                    return ItemStack.EMPTY;
                }
                return new ItemStack(item);
            } catch (Throwable ignored) {
                return ItemStack.EMPTY;
            }
        });
    }

    /**
     * Parses Markdown/emojis/item IDs and word-wraps them to fit within {@code maxWidthPx},
     * accounting for inline ItemStack icon widths.
     */
    public static List<WrappedRichLine> layout(Font font, String rawText, int maxWidthPx, int baseColor) {
        List<WrappedRichLine> out = new ArrayList<>();
        if (rawText == null || rawText.isEmpty()) {
            return out;
        }
        int safeWidth = Math.max(40, maxWidthPx);
        List<MarkdownParser.ParsedLine> parsedLines = MarkdownParser.parse(
                rawText,
                RichTextRenderer::resolveItemDisplayName,
                RichTextRenderer::resolveEntityDisplayName
        );

        for (MarkdownParser.ParsedLine pl : parsedLines) {
            if (pl.tokens().isEmpty()) {
                out.add(new WrappedRichLine(pl.kind(), 0, List.of()));
                continue;
            }
            int indentPx = Math.min(24, pl.indentSpaces() * 3);
            int lineMaxW = Math.max(32, safeWidth - indentPx);

            List<Segment> currentLine = new ArrayList<>();
            int curW = 0;

            for (MarkdownParser.Token tok : pl.tokens()) {
                if (tok.kind() == MarkdownParser.TokenKind.ITEM_ICON) {
                    ItemStack stack = resolveItemStack(tok.itemId());
                    if (stack.isEmpty()) {
                        Component fallbackComp = Component.literal(tok.text()).withStyle(styleFor(pl.kind(), MarkdownParser.TokenKind.TEXT));
                        int fw = font.width(fallbackComp);
                        if (curW > 0 && curW + fw > lineMaxW) {
                            out.add(new WrappedRichLine(pl.kind(), indentPx, currentLine));
                            currentLine = new ArrayList<>();
                            curW = 0;
                        }
                        currentLine.add(new TextSegment(fallbackComp, colorFor(pl.kind(), MarkdownParser.TokenKind.TEXT, baseColor), false, fw));
                        curW += fw;
                        continue;
                    }
                    String hoverName = stack.getHoverName().getString();
                    String label = (hoverName != null && !hoverName.isBlank()) ? hoverName : tok.text();
                    Component labelComp = Component.literal(label).withStyle(Style.EMPTY.withBold(pl.kind() == MarkdownParser.LineKind.HEADING));
                    int labelW = font.width(labelComp);
                    int pairW = ICON_ADVANCE_PX + labelW;

                    if (curW > 0 && curW + pairW > lineMaxW) {
                        out.add(new WrappedRichLine(pl.kind(), indentPx, currentLine));
                        currentLine = new ArrayList<>();
                        curW = 0;
                    }
                    currentLine.add(new IconSegment(stack, ICON_ADVANCE_PX));
                    curW += ICON_ADVANCE_PX;
                    int itemColor = pl.kind() == MarkdownParser.LineKind.HEADING ? COL_HEADING : COL_ITEM_TEXT;
                    currentLine.add(new TextSegment(labelComp, itemColor, false, labelW));
                    curW += labelW;
                    continue;
                }

                Style style = styleFor(pl.kind(), tok.kind());
                int color = colorFor(pl.kind(), tok.kind(), baseColor);
                boolean codeBg = tok.kind() == MarkdownParser.TokenKind.CODE || pl.kind() == MarkdownParser.LineKind.CODE_BLOCK;

                // Split token text into words (preserving spaces) for clean wrapping
                List<String> pieces = splitWordsPreservingSpaces(tok.text());
                for (String piece : pieces) {
                    if (piece.isEmpty()) continue;
                    Component comp = Component.literal(piece).withStyle(style);
                    int pw = font.width(comp);

                    if (pw > lineMaxW) {
                        // Break long unbreakable word/code chunk by character width
                        String rem = piece;
                        while (!rem.isEmpty()) {
                            int avail = Math.max(16, lineMaxW - curW);
                            String chunk = font.plainSubstrByWidth(rem, avail);
                            if (chunk.isEmpty()) {
                                if (curW > 0) {
                                    out.add(new WrappedRichLine(pl.kind(), indentPx, currentLine));
                                    currentLine = new ArrayList<>();
                                    curW = 0;
                                    continue;
                                }
                                chunk = rem.substring(0, 1);
                            }
                            Component c = Component.literal(chunk).withStyle(style);
                            int cw = font.width(c);
                            currentLine.add(new TextSegment(c, color, codeBg, cw));
                            curW += cw;
                            rem = rem.substring(chunk.length());
                            if (!rem.isEmpty()) {
                                out.add(new WrappedRichLine(pl.kind(), indentPx, currentLine));
                                currentLine = new ArrayList<>();
                                curW = 0;
                            }
                        }
                        continue;
                    }

                    if (curW > 0 && curW + pw > lineMaxW) {
                        out.add(new WrappedRichLine(pl.kind(), indentPx, currentLine));
                        currentLine = new ArrayList<>();
                        curW = 0;
                        String trimmedStart = piece.stripLeading();
                        if (trimmedStart.isEmpty()) continue;
                        comp = Component.literal(trimmedStart).withStyle(style);
                        pw = font.width(comp);
                    }
                    currentLine.add(new TextSegment(comp, color, codeBg, pw));
                    curW += pw;
                }
            }

            if (!currentLine.isEmpty()) {
                out.add(new WrappedRichLine(pl.kind(), indentPx, currentLine));
            }
        }
        return out;
    }

    /**
     * Draws a single wrapped rich line at (x, y) including inline ItemStack icons.
     */
    public static void drawLine(GuiGraphics g, Font font, WrappedRichLine line, int x, int y) {
        if (line == null || line.segments().isEmpty()) {
            return;
        }
        int cursorX = x + line.indentPx();
        if (line.kind() == MarkdownParser.LineKind.QUOTE) {
            g.fill(x + 2, y, x + 4, y + 10, 0xFF475569);
        }
        for (Segment seg : line.segments()) {
            if (seg instanceof IconSegment iconSeg) {
                g.pose().pushPose();
                g.pose().translate(cursorX, y - 0.5f, 0);
                g.pose().scale(ICON_SCALE, ICON_SCALE, 1.0f);
                g.renderItem(iconSeg.stack(), 0, 0);
                g.pose().popPose();
                cursorX += iconSeg.widthPx();
            } else if (seg instanceof TextSegment textSeg) {
                if (textSeg.codeBg()) {
                    g.fill(cursorX - 1, y - 1, cursorX + textSeg.widthPx() + 1, y + 9, COL_CODE_BG);
                }
                boolean shadow = line.kind() == MarkdownParser.LineKind.HEADING;
                g.drawString(font, textSeg.component(), cursorX, y, textSeg.color(), shadow);
                cursorX += textSeg.widthPx();
            }
        }
    }

    private static Style styleFor(MarkdownParser.LineKind lineKind, MarkdownParser.TokenKind tokenKind) {
        if (lineKind == MarkdownParser.LineKind.HEADING) {
            return Style.EMPTY.withBold(true);
        }
        return switch (tokenKind) {
            case BOLD -> Style.EMPTY.withBold(true);
            case ITALIC -> Style.EMPTY.withItalic(true);
            case CODE -> Style.EMPTY;
            default -> lineKind == MarkdownParser.LineKind.QUOTE
                    ? Style.EMPTY.applyFormat(ChatFormatting.ITALIC)
                    : Style.EMPTY;
        };
    }

    private static int colorFor(MarkdownParser.LineKind lineKind, MarkdownParser.TokenKind tokenKind, int baseColor) {
        if (lineKind == MarkdownParser.LineKind.HEADING) {
            return COL_HEADING;
        }
        if (lineKind == MarkdownParser.LineKind.CODE_BLOCK || tokenKind == MarkdownParser.TokenKind.CODE) {
            return COL_CODE_TEXT;
        }
        return switch (tokenKind) {
            case BOLD -> COL_BOLD;
            case ITALIC -> COL_ITALIC;
            default -> lineKind == MarkdownParser.LineKind.QUOTE ? COL_QUOTE : baseColor;
        };
    }

    private static List<String> splitWordsPreservingSpaces(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        int start = 0;
        boolean inSpace = Character.isWhitespace(text.charAt(0));
        for (int i = 1; i < text.length(); i++) {
            boolean sp = Character.isWhitespace(text.charAt(i));
            if (sp != inSpace) {
                out.add(text.substring(start, i));
                start = i;
                inSpace = sp;
            }
        }
        out.add(text.substring(start));
        return out;
    }
}
