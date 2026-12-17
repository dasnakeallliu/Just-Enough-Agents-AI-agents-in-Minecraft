package com.justenoughagents.client.gui;

import com.justenoughagents.compat.GregTech5MetaItemSupport;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.entity.RenderItem;
import net.minecraft.entity.EntityList;
import net.minecraft.item.ItemStack;
import net.minecraft.util.StatCollector;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minecraft 1.7.10 Forge (GL11 + RenderItem) Markdown, Emoji, and Inline Item Logo renderer.
 * Used by both JeaMainScreen chatbox and SightAndCornerHudOverlay response card.
 */
@SideOnly(Side.CLIENT)
public final class RichTextRenderer {
    public static final int ICON_ADVANCE = 11;
    private static final float ICON_SCALE = 0.5625F; // 16 * 0.5625 = 9px tall inside a 10px line
    private static final RenderItem ITEM_RENDERER = new RenderItem();

    private static final Object MISS_SENTINEL = new Object();
    private static final int MAX_CACHE_SIZE = 512;
    private static final Map<String, Object> ITEM_CACHE = new LinkedHashMap<String, Object>(128, 0.75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Object> eldest) {
            return size() > MAX_CACHE_SIZE;
        }
    };
    private static final Map<String, Object> ENTITY_CACHE = new LinkedHashMap<String, Object>(128, 0.75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Object> eldest) {
            return size() > MAX_CACHE_SIZE;
        }
    };

    private static final RichTextFormatter.ItemNameResolver DISPLAY_NAME_RESOLVER =
            new RichTextFormatter.ItemNameResolver() {
                @Override
                public String resolveDisplayName(String itemId) {
                    return resolveDisplayNameCached(itemId);
                }
            };

    private static final RichTextFormatter.EntityNameResolver ENTITY_NAME_RESOLVER =
            new RichTextFormatter.EntityNameResolver() {
                @Override
                public String resolveEntityName(String entityId) {
                    return resolveEntityNameCached(entityId);
                }
            };

    private RichTextRenderer() {
    }

    /**
     * Resolves an item ID (including `modid:item@meta`) to a non-empty 1.7.10 ItemStack, or null.
     */
    public static ItemStack resolveItemStackCached(String itemId) {
        if (itemId == null || itemId.isEmpty()) return null;
        synchronized (ITEM_CACHE) {
            Object cached = ITEM_CACHE.get(itemId);
            if (cached == MISS_SENTINEL) return null;
            if (cached instanceof ItemStack) {
                ItemStack s = (ItemStack) cached;
                return GregTech5MetaItemSupport.isEmpty(s) ? null : s;
            }
        }
        ItemStack resolved = null;
        try {
            ItemStack candidate = GregTech5MetaItemSupport.resolveStack(itemId);
            if (!GregTech5MetaItemSupport.isEmpty(candidate)) {
                resolved = candidate;
            }
        } catch (Throwable ignored) {
        }
        synchronized (ITEM_CACHE) {
            ITEM_CACHE.put(itemId, resolved != null ? resolved : MISS_SENTINEL);
        }
        return resolved;
    }

    /**
     * Returns the localized display name for a resolved non-empty 1.7.10 ItemStack, or null if invalid.
     */
    public static String safeDisplayName(ItemStack stack) {
        if (GregTech5MetaItemSupport.isEmpty(stack)) return null;
        try {
            String name = stack.getDisplayName();
            if (name != null && !name.trim().isEmpty()) {
                return name;
            }
        } catch (Throwable ignored) {
        }
        try {
            String unloc = stack.getUnlocalizedName();
            if (unloc != null && !unloc.trim().isEmpty()) {
                return unloc;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * Resolves an item ID to its localized display name if it maps to a real registered item, or null.
     */
    public static String resolveDisplayNameCached(String itemId) {
        ItemStack stack = resolveItemStackCached(itemId);
        return safeDisplayName(stack);
    }

    /**
     * Resolves a mob/entity ID (e.g. "minecraft:zombie", "TwilightForest.Naga", or "twilightforest:naga")
     * against 1.7.10 {@link EntityList#stringToClassMapping} and localizes it via
     * {@code StatCollector.translateToLocal("entity.<name>.name")}, or returns null if not registered.
     */
    @SuppressWarnings("unchecked")
    public static String resolveEntityNameCached(String entityId) {
        if (entityId == null || entityId.isEmpty()) return null;
        synchronized (ENTITY_CACHE) {
            Object cached = ENTITY_CACHE.get(entityId);
            if (cached == MISS_SENTINEL) return null;
            if (cached instanceof String) return (String) cached;
        }
        String resolved = null;
        try {
            Map<String, Class<?>> mapping = (Map<String, Class<?>>) EntityList.stringToClassMapping;
            if (mapping != null && !mapping.isEmpty()) {
                String regName = RichTextFormatter.matchRegisteredEntityKey(entityId, mapping.keySet());
                if (regName != null) {
                    String langKey = "entity." + regName + ".name";
                    if (StatCollector.canTranslate(langKey)) {
                        String localized = StatCollector.translateToLocal(langKey);
                        if (localized != null && !localized.trim().isEmpty() && !localized.equals(langKey)) {
                            resolved = localized;
                        }
                    }
                    if (resolved == null) {
                        resolved = RichTextFormatter.humanizeEntityKey(regName);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        synchronized (ENTITY_CACHE) {
            ENTITY_CACHE.put(entityId, resolved != null ? resolved : MISS_SENTINEL);
        }
        return resolved;
    }

    /**
     * Converts raw Markdown text into wrapped 1.7.10 formatted lines ready for {@link #drawRichLine}.
     * Line wrapping measures resolved item mentions using {@code ICON_ADVANCE + displayName} width.
     */
    public static List<String> formatAndWrap(final FontRenderer font, String rawText, int maxWidth) {
        List<String> out = new ArrayList<String>();
        if (rawText == null || rawText.isEmpty() || font == null) return out;
        int safeW = Math.max(40, maxWidth);
        RichTextFormatter.TextWidthMeasurer measurer = new RichTextFormatter.TextWidthMeasurer() {
            @Override
            public int measureWidth(String text) {
                return text == null ? 0 : font.getStringWidth(text);
            }
        };
        String[] rawLines = rawText.split("\\r?\\n", -1);
        for (String raw : rawLines) {
            if (raw.trim().isEmpty()) {
                out.add("");
                continue;
            }
            String formatted = RichTextFormatter.formatMarkdownLine(raw);
            List<String> wrapped = RichTextFormatter.wrapFormattedLine(
                    formatted, safeW, ICON_ADVANCE, DISPLAY_NAME_RESOLVER, ENTITY_NAME_RESOLVER, measurer);
            if (wrapped.isEmpty()) {
                out.add("");
            } else {
                out.addAll(wrapped);
            }
        }
        return out;
    }

    /**
     * Draws a single formatted line with inline item icons + localized display names wherever
     * recognized item mentions resolve to a real registered 1.7.10 ItemStack (hiding the raw tag).
     * Unresolved mentions are rendered untouched as original text.
     * Cleanly saves & restores GL11 matrix, lighting, depth, blend, and color state.
     */
    public static void drawRichLine(Minecraft mc, FontRenderer font, String line, int x, int y, int maxWidth, int defaultColor) {
        if (font == null || line == null || line.isEmpty()) return;
        List<RichTextFormatter.Segment> segments = RichTextFormatter.splitIntoSegments(line);
        if (segments.isEmpty()) return;

        int drawX = x;
        int maxRight = x + Math.max(20, maxWidth);
        String activeFormat = "";

        for (RichTextFormatter.Segment seg : segments) {
            if (drawX >= maxRight) break;
            if (seg.isItem()) {
                ItemStack stack = resolveItemStackCached(seg.itemId());
                String displayName = safeDisplayName(stack);
                if (displayName != null) {
                    if (mc != null && drawX + ICON_ADVANCE <= maxRight) {
                        renderInlineItemIcon(mc, font, stack, drawX, y);
                        drawX += ICON_ADVANCE;
                    }
                    String toDraw = activeFormat + displayName;
                    int remaining = maxRight - drawX;
                    if (remaining > 0) {
                        String clipped = font.trimStringToWidth(toDraw, remaining);
                        if (!clipped.isEmpty()) {
                            font.drawString(clipped, drawX, y, defaultColor);
                            drawX += font.getStringWidth(clipped);
                        }
                    }
                    continue;
                }
            }
            if (seg.isEntity()) {
                String entityName = resolveEntityNameCached(seg.entityId());
                if (entityName != null) {
                    String toDraw = activeFormat + entityName;
                    int remaining = maxRight - drawX;
                    if (remaining > 0) {
                        String clipped = font.trimStringToWidth(toDraw, remaining);
                        if (!clipped.isEmpty()) {
                            font.drawString(clipped, drawX, y, defaultColor);
                            drawX += font.getStringWidth(clipped);
                        }
                    }
                    continue;
                }
            }
            String toDraw = activeFormat + seg.text();
            int remaining = maxRight - drawX;
            if (remaining <= 0) break;
            String clipped = font.trimStringToWidth(toDraw, remaining);
            if (!clipped.isEmpty()) {
                font.drawString(clipped, drawX, y, defaultColor);
                drawX += font.getStringWidth(clipped);
            }
            activeFormat = RichTextFormatter.extractTrailingFormatCodes(activeFormat + seg.text());
        }
    }

    private static void renderInlineItemIcon(Minecraft mc, FontRenderer font, ItemStack stack, int x, int y) {
        if (GregTech5MetaItemSupport.isEmpty(stack)) return;
        GL11.glPushMatrix();
        try {
            GL11.glTranslatef((float) x, (float) y - 0.5F, 0.0F);
            GL11.glScalef(ICON_SCALE, ICON_SCALE, 1.0F);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            RenderHelper.enableGUIStandardItemLighting();
            ITEM_RENDERER.renderItemAndEffectIntoGUI(font, mc.getTextureManager(), stack, 0, 0);
        } catch (Throwable ignored) {
        } finally {
            RenderHelper.disableStandardItemLighting();
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            GL11.glPopMatrix();
        }
    }
}
