package com.justenoughagents.client.gui;

import com.justenoughagents.compat.GregTechMetaItemSupport;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.resources.I18n;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.EntityEntry;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Renders Markdown-formatted, emoji-safe text with inline Minecraft 1.12.2 ItemStack icons
 * (including GregTech MetaItems like gregtech:meta_item_1@127 via GregTechMetaItemSupport.resolveStack).
 * Always restores GlStateManager lighting, depth, blend, and color after every inline icon.
 */
@SideOnly(Side.CLIENT)
public final class RichTextRenderer112 {
    private static final int ICON_ADVANCE = 11; // 9px scaled icon + 2px padding
    private static final int MAX_CACHE_ENTRIES = 256;

    private static final Map<String, ItemStack> ICON_CACHE = new LinkedHashMap<String, ItemStack>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ItemStack> eldest) {
            return size() > MAX_CACHE_ENTRIES;
        }
    };

    private static final Map<String, String> ENTITY_NAME_CACHE = new LinkedHashMap<String, String>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_CACHE_ENTRIES;
        }
    };

    private static final MarkdownRichText.EntityDisplayResolver ENTITY_RESOLVER =
            new MarkdownRichText.EntityDisplayResolver() {
                @Override
                public String resolveEntityDisplayName(String entityId) {
                    return RichTextRenderer112.resolveEntityDisplayName(entityId);
                }
            };

    private RichTextRenderer112() {
    }

    /**
     * Formats Markdown + emojis and wraps into visual lines that fit within maxWidth,
     * measuring resolved item mentions by icon + localized display name width.
     */
    public static List<String> wrapMarkdown(final FontRenderer font, String rawText, int maxWidth) {
        List<String> out = new ArrayList<String>();
        if (font == null || rawText == null || rawText.isEmpty()) return out;
        int safeW = Math.max(24, maxWidth);
        MarkdownRichText.TextWidthMeasurer measurer = new MarkdownRichText.TextWidthMeasurer() {
            @Override
            public int getStringWidth(String text) {
                return font.getStringWidth(text);
            }
        };
        MarkdownRichText.ItemDisplayResolver resolver = new MarkdownRichText.ItemDisplayResolver() {
            @Override
            public String resolveDisplayName(String itemId) {
                return RichTextRenderer112.resolveDisplayName(itemId);
            }
        };
        return MarkdownRichText.wrapDocument(rawText, safeW, ICON_ADVANCE, measurer, resolver, ENTITY_RESOLVER);
    }

    /**
     * Draws a single formatted line with inline ItemStack icons + localized display names
     * for any resolved item IDs (hiding the raw tag / modid:name), and clean localized names
     * for any resolved mob/entity tags or IDs (hiding the raw tag / registry ID). Unresolved
     * mentions are left untouched as original text.
     * Restores GlStateManager lighting, depth, blend, and color cleanly after rendering icons.
     */
    public static void drawRichLine(Minecraft mc, FontRenderer font, String formattedLine, int x, int y, int defaultColor) {
        if (font == null || formattedLine == null || formattedLine.isEmpty()) return;
        List<MarkdownRichText.Segment> segments = MarkdownRichText.tokenizeInlineItems(formattedLine);
        int curX = x;
        String activeFormatting = "";

        for (MarkdownRichText.Segment seg : segments) {
            if (seg.isItemRef()) {
                ItemStack stack = resolveCachedStack(seg.itemId());
                String displayName = safeDisplayName(stack);
                if (stack != null && !stack.isEmpty() && displayName != null) {
                    if (mc != null) {
                        renderInlineItemIcon(mc, stack, curX, y);
                    }
                    curX += ICON_ADVANCE;
                    String toDraw = activeFormatting + displayName;
                    font.drawString(toDraw, curX, y, defaultColor);
                    curX += font.getStringWidth(toDraw);
                    continue;
                }
            }
            String entityDisplay = MarkdownRichText.resolveEntityDisplay(seg, ENTITY_RESOLVER);
            if (entityDisplay != null && !entityDisplay.isEmpty()) {
                String toDraw = activeFormatting + entityDisplay;
                font.drawString(toDraw, curX, y, defaultColor);
                curX += font.getStringWidth(toDraw);
                continue;
            }
            String toDraw = activeFormatting + seg.text();
            font.drawString(toDraw, curX, y, defaultColor);
            curX += font.getStringWidth(toDraw);
            activeFormatting = FontRenderer.getFormatFromString(toDraw);
        }
    }

    private static void renderInlineItemIcon(Minecraft mc, ItemStack stack, int x, int y) {
        GlStateManager.pushMatrix();
        try {
            GlStateManager.enableDepth();
            RenderHelper.enableGUIStandardItemLighting();
            GlStateManager.translate((float) x, (float) (y - 1), 0.0F);
            GlStateManager.scale(0.5625F, 0.5625F, 1.0F); // 16px -> 9px
            mc.getRenderItem().renderItemAndEffectIntoGUI(stack, 0, 0);
        } catch (Throwable ignored) {
            // Never let a buggy modded item renderer break chat/HUD GL state
        } finally {
            RenderHelper.disableStandardItemLighting();
            GlStateManager.disableLighting();
            GlStateManager.disableDepth();
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(
                    GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                    GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
            GlStateManager.popMatrix();
        }
    }

    private static String resolveDisplayName(String itemId) {
        return safeDisplayName(resolveCachedStack(itemId));
    }

    private static String safeDisplayName(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        try {
            String name = stack.getDisplayName();
            if (name != null) {
                String trimmed = name.trim();
                if (!trimmed.isEmpty()) {
                    return trimmed;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static synchronized ItemStack resolveCachedStack(String itemId) {
        if (itemId == null || itemId.isEmpty()) return ItemStack.EMPTY;
        ItemStack cached = ICON_CACHE.get(itemId);
        if (cached != null) return cached;
        ItemStack resolved;
        try {
            resolved = GregTechMetaItemSupport.resolveStack(itemId);
            if (resolved == null) resolved = ItemStack.EMPTY;
        } catch (Throwable ignored) {
            resolved = ItemStack.EMPTY;
        }
        ICON_CACHE.put(itemId, resolved);
        return resolved;
    }

    private static synchronized String resolveCachedEntityEntryName(String entityId) {
        if (entityId == null || entityId.isEmpty() || entityId.indexOf('@') >= 0) {
            return "";
        }
        String cached = ENTITY_NAME_CACHE.get(entityId);
        if (cached != null) {
            return cached;
        }
        String entryName = "";
        try {
            EntityEntry entry = ForgeRegistries.ENTITIES.getValue(new ResourceLocation(entityId));
            if (entry != null) {
                String name = entry.getName();
                entryName = (name != null && !name.trim().isEmpty()) ? name.trim() : "\u0000";
            }
        } catch (Throwable ignored) {
            entryName = "";
        }
        ENTITY_NAME_CACHE.put(entityId, entryName);
        return entryName;
    }

    private static String resolveEntityDisplayName(String entityId) {
        String entryName = resolveCachedEntityEntryName(entityId);
        if (entryName.isEmpty()) {
            return null;
        }
        if ("\u0000".equals(entryName)) {
            String fallback = MarkdownRichText.formatFallbackEntityName(entityId);
            return fallback.isEmpty() ? null : fallback;
        }
        try {
            String langKey = "entity." + entryName + ".name";
            String localized = I18n.format(langKey);
            if (localized != null && !localized.trim().isEmpty() && !localized.equals(langKey)) {
                return localized.trim();
            }
        } catch (Throwable ignored) {
        }
        String fallback = MarkdownRichText.formatFallbackEntityName(entityId);
        return !fallback.isEmpty() ? fallback : entryName;
    }
}
