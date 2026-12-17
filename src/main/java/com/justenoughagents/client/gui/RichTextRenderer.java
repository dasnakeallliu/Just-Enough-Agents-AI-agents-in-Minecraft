package com.justenoughagents.client.gui;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client-side rich Markdown + Emoji + Inline ItemStack Icon layout & renderer
 * shared by JeaMainScreen chat bubbles and SightHudOverlay response cards.
 */
public final class RichTextRenderer {
    public static final int ICON_SIZE = 10;
    public static final int ICON_ADVANCE = 12;

    private static final int COL_HEADING_1 = 0xFF60A5FA;
    private static final int COL_HEADING_2 = 0xFF93C5FD;
    private static final int COL_HEADING_3 = 0xFFBFDBFE;
    private static final int COL_BULLET_DOT = 0xFF60A5FA;
    private static final int COL_CODE_BG = 0xCC0B1220;
    private static final int COL_CODE_TEXT = 0xFF7DD3FC;
    private static final int COL_ITEM_TEXT = 0xFF93C5FD;
    private static final int COL_ITALIC_HIGHLIGHT = 0xFFE2E8F0;
    private static final int COL_THINKING = 0xFF94A3B8;

    private static final Map<String, ItemStack> ITEM_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Optional<EntityType<?>>> ENTITY_CACHE = new ConcurrentHashMap<>();

    public record RenderRun(
            boolean isItemIcon,
            ItemStack iconStack,
            String text,
            boolean bold,
            boolean italic,
            boolean code,
            int width
    ) {
    }

    public record WrappedLine(
            ChatMarkdownParser.LineKind kind,
            int indentPx,
            boolean firstLineOfBullet,
            List<RenderRun> runs
    ) {
    }

    private RichTextRenderer() {
    }

    public static boolean isRegisteredItem(String itemId) {
        return !resolveItemStack(itemId).isEmpty();
    }

    public static ItemStack resolveItemStack(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return ItemStack.EMPTY;
        }
        ItemStack cached = ITEM_CACHE.get(itemId);
        if (cached != null) {
            return cached;
        }
        try {
            ResourceLocation rl = ResourceLocation.tryParse(itemId);
            if (rl == null || !ForgeRegistries.ITEMS.containsKey(rl)) {
                if (ITEM_CACHE.size() < 2048) {
                    ITEM_CACHE.put(itemId, ItemStack.EMPTY);
                }
                return ItemStack.EMPTY;
            }
            Item item = ForgeRegistries.ITEMS.getValue(rl);
            if (item == null || item == Items.AIR) {
                if (ITEM_CACHE.size() < 2048) {
                    ITEM_CACHE.put(itemId, ItemStack.EMPTY);
                }
                return ItemStack.EMPTY;
            }
            ItemStack stack = new ItemStack(item);
            if (ITEM_CACHE.size() < 2048) {
                ITEM_CACHE.put(itemId, stack);
            }
            return stack;
        } catch (Throwable ignored) {
            return ItemStack.EMPTY;
        }
    }

    public static String resolveEntityName(String entityId) {
        if (entityId == null || entityId.isBlank()) {
            return null;
        }
        Optional<EntityType<?>> cached = ENTITY_CACHE.get(entityId);
        EntityType<?> entityType;
        if (cached != null) {
            entityType = cached.orElse(null);
        } else {
            entityType = null;
            try {
                ResourceLocation rl = ResourceLocation.tryParse(entityId);
                if (rl != null && ForgeRegistries.ENTITY_TYPES.containsKey(rl)) {
                    entityType = ForgeRegistries.ENTITY_TYPES.getValue(rl);
                }
                if (ENTITY_CACHE.size() < 2048) {
                    ENTITY_CACHE.put(entityId, Optional.ofNullable(entityType));
                }
            } catch (Throwable ignored) {
                return null;
            }
        }
        if (entityType == null) {
            return null;
        }
        try {
            String displayName = entityType.getDescription().getString();
            return (displayName == null || displayName.isBlank())
                    ? ChatMarkdownParser.formatEntityFallbackName(entityId)
                    : displayName;
        } catch (Throwable ignored) {
            return ChatMarkdownParser.formatEntityFallbackName(entityId);
        }
    }

    public static List<WrappedLine> layout(Font font, String rawMarkdown, int maxWidth, boolean isThinking) {
        List<WrappedLine> out = new ArrayList<>();
        if (font == null || rawMarkdown == null || rawMarkdown.isEmpty() || maxWidth <= 16) {
            return out;
        }

        List<ChatMarkdownParser.ParsedLine> parsedLines = ChatMarkdownParser.parseLines(
                rawMarkdown, RichTextRenderer::isRegisteredItem, RichTextRenderer::resolveEntityName, isThinking);

        for (ChatMarkdownParser.ParsedLine pl : parsedLines) {
            if (pl.spans().isEmpty()) {
                out.add(new WrappedLine(pl.kind(), 0, false, List.of()));
                continue;
            }

            int baseIndentPx = switch (pl.kind()) {
                case BULLET -> 8 + pl.indent() * 8;
                case CODE_BLOCK -> 6;
                default -> 0;
            };
            int availableW = Math.max(24, maxWidth - baseIndentPx);

            List<RenderRun> currentRuns = new ArrayList<>();
            int cursorW = 0;
            boolean firstLine = true;

            for (ChatMarkdownParser.Span span : pl.spans()) {
                if (span.kind() == ChatMarkdownParser.SpanKind.ITEM_ICON) {
                    ItemStack stack = resolveItemStack(span.itemId());
                    if (!stack.isEmpty()) {
                        String label = stack.getHoverName().getString();
                        int textW = styledWidth(font, label, span.bold(), span.italic());
                        int tokenW = ICON_ADVANCE + textW;

                        if (cursorW > 0 && cursorW + tokenW > availableW) {
                            out.add(new WrappedLine(pl.kind(), baseIndentPx, firstLine && pl.kind() == ChatMarkdownParser.LineKind.BULLET, currentRuns));
                            currentRuns = new ArrayList<>();
                            cursorW = 0;
                            firstLine = false;
                        }
                        currentRuns.add(new RenderRun(true, stack, label, span.bold(), span.italic(), span.code(), tokenW));
                        cursorW += tokenW;
                        continue;
                    }
                    String fallbackLabel = (span.text() == null || span.text().isEmpty()) ? span.itemId() : span.text();
                    int textW = styledWidth(font, fallbackLabel, span.bold(), span.italic());
                    if (cursorW > 0 && cursorW + textW > availableW) {
                        out.add(new WrappedLine(pl.kind(), baseIndentPx, firstLine && pl.kind() == ChatMarkdownParser.LineKind.BULLET, currentRuns));
                        currentRuns = new ArrayList<>();
                        cursorW = 0;
                        firstLine = false;
                    }
                    currentRuns.add(new RenderRun(false, ItemStack.EMPTY, fallbackLabel, span.bold(), span.italic(), span.code(), textW));
                    cursorW += textW;
                    continue;
                }

                // Word-wrap text and entity-name spans cleanly (measuring display name width)
                String remaining;
                boolean renderCode;
                if (span.kind() == ChatMarkdownParser.SpanKind.ENTITY_NAME) {
                    String resolved = (span.text() != null && !span.text().isEmpty())
                            ? span.text()
                            : resolveEntityName(span.itemId());
                    remaining = (resolved != null && !resolved.isEmpty())
                            ? resolved
                            : ChatMarkdownParser.formatEntityFallbackName(span.itemId());
                    renderCode = false;
                } else {
                    remaining = span.text();
                    renderCode = span.code();
                }
                while (!remaining.isEmpty()) {
                    int spaceLeft = Math.max(8, availableW - cursorW);
                    int fullW = styledWidth(font, remaining, span.bold(), span.italic());
                    if (fullW <= spaceLeft) {
                        currentRuns.add(new RenderRun(false, ItemStack.EMPTY, remaining, span.bold(), span.italic(), renderCode, fullW));
                        cursorW += fullW;
                        break;
                    }

                    // Find best split index that fits in spaceLeft
                    int splitIdx = findSplitIndex(font, remaining, spaceLeft, span.bold(), span.italic());
                    if (splitIdx <= 0) {
                        if (cursorW > 0) {
                            // Flush current line and retry on a fresh line
                            out.add(new WrappedLine(pl.kind(), baseIndentPx, firstLine && pl.kind() == ChatMarkdownParser.LineKind.BULLET, currentRuns));
                            currentRuns = new ArrayList<>();
                            cursorW = 0;
                            firstLine = false;
                            continue;
                        }
                        // Force at least 1 char on an empty line to avoid infinite loop
                        splitIdx = 1;
                    }

                    String piece = remaining.substring(0, splitIdx);
                    int pieceW = styledWidth(font, piece, span.bold(), span.italic());
                    currentRuns.add(new RenderRun(false, ItemStack.EMPTY, piece, span.bold(), span.italic(), renderCode, pieceW));

                    out.add(new WrappedLine(pl.kind(), baseIndentPx, firstLine && pl.kind() == ChatMarkdownParser.LineKind.BULLET, currentRuns));
                    currentRuns = new ArrayList<>();
                    cursorW = 0;
                    firstLine = false;

                    remaining = remaining.substring(splitIdx);
                    if (remaining.startsWith(" ")) {
                        remaining = remaining.substring(1);
                    }
                }
            }

            if (!currentRuns.isEmpty()) {
                out.add(new WrappedLine(pl.kind(), baseIndentPx, firstLine && pl.kind() == ChatMarkdownParser.LineKind.BULLET, currentRuns));
            }
        }
        return out;
    }

    public static void renderLine(GuiGraphics g, Font font, WrappedLine line, int x, int y, int baseColor) {
        if (line == null) return;

        if (line.kind() == ChatMarkdownParser.LineKind.CODE_BLOCK && !line.runs().isEmpty()) {
            int totalW = 0;
            for (RenderRun r : line.runs()) totalW += r.width();
            g.fill(x + line.indentPx() - 2, y - 1, x + line.indentPx() + totalW + 3, y + 9, COL_CODE_BG);
        }

        if (line.firstLineOfBullet()) {
            g.drawString(font, "\u2022", x + Math.max(0, line.indentPx() - 7), y, COL_BULLET_DOT, false);
        }

        int cursorX = x + line.indentPx();
        int lineDefaultColor = switch (line.kind()) {
            case HEADING_1 -> COL_HEADING_1;
            case HEADING_2 -> COL_HEADING_2;
            case HEADING_3 -> COL_HEADING_3;
            case CODE_BLOCK -> COL_CODE_TEXT;
            case THINKING -> COL_THINKING;
            default -> baseColor;
        };

        for (RenderRun run : line.runs()) {
            if (run.isItemIcon() && !run.iconStack().isEmpty()) {
                // Render 16x16 Minecraft ItemStack scaled cleanly to 10x10 inline
                g.pose().pushPose();
                g.pose().translate(cursorX, y - 1, 0);
                g.pose().scale(0.625f, 0.625f, 1.0f);
                g.renderItem(run.iconStack(), 0, 0);
                g.pose().popPose();

                int textX = cursorX + ICON_ADVANCE;
                int labelColor = line.kind() == ChatMarkdownParser.LineKind.THINKING
                        ? COL_THINKING
                        : COL_ITEM_TEXT;
                g.drawString(font, buildStyledComponent(run.text(), run.bold(), run.italic()), textX, y, labelColor, false);
                cursorX += run.width();
            } else {
                int color = lineDefaultColor;
                if (run.code() && line.kind() != ChatMarkdownParser.LineKind.THINKING) {
                    color = COL_CODE_TEXT;
                    if (line.kind() != ChatMarkdownParser.LineKind.CODE_BLOCK) {
                        g.fill(cursorX - 1, y - 1, cursorX + run.width() + 1, y + 9, COL_CODE_BG);
                    }
                } else if (run.italic() && line.kind() == ChatMarkdownParser.LineKind.NORMAL) {
                    color = COL_ITALIC_HIGHLIGHT;
                }
                boolean shadow = line.kind() == ChatMarkdownParser.LineKind.HEADING_1 || line.kind() == ChatMarkdownParser.LineKind.HEADING_2;
                g.drawString(font, buildStyledComponent(run.text(), run.bold(), run.italic()), cursorX, y, color, shadow);
                cursorX += run.width();
            }
        }
    }

    private static MutableComponent buildStyledComponent(String text, boolean bold, boolean italic) {
        MutableComponent c = Component.literal(text);
        if (bold) c = c.withStyle(ChatFormatting.BOLD);
        if (italic) c = c.withStyle(ChatFormatting.ITALIC);
        return c;
    }

    private static int styledWidth(Font font, String text, boolean bold, boolean italic) {
        if (text == null || text.isEmpty()) return 0;
        if (!bold && !italic) {
            return font.width(text);
        }
        return font.width(buildStyledComponent(text, bold, italic));
    }

    private static int findSplitIndex(Font font, String text, int maxWidth, boolean bold, boolean italic) {
        int lo = 0;
        int hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (styledWidth(font, text.substring(0, mid), bold, italic) <= maxWidth) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        if (lo <= 0) {
            return 0;
        }
        if (lo < text.length()) {
            int lastSpace = text.lastIndexOf(' ', lo);
            if (lastSpace > 0) {
                return lastSpace;
            }
        }
        return lo;
    }
}
