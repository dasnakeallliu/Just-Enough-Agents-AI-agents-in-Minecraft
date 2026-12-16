package com.justenoughagents.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.network.chat.Component;

/**
 * Sleek flat modern button styled after modern AI harnesses (DeepSeek dark slate + cobalt accents),
 * replacing chunky vanilla stone buttons in Just Enough Agents screens.
 */
public class ModernButton extends AbstractButton {
    public enum Style {
        PRIMARY(0xFF4D6BFE, 0xFF607DFF, 0xFF3A52CC, 0xFF607DFF, 0xFFFFFFFF),
        SECONDARY(0xFF1C2333, 0xFF263047, 0xFF141925, 0xFF334155, 0xFFE2E8F0),
        NAV_INACTIVE(0x00000000, 0xFF171E2E, 0x00000000, 0x00000000, 0xFF94A3B8),
        NAV_ACTIVE(0xFF1B2438, 0xFF1B2438, 0xFF1B2438, 0xFF4D6BFE, 0xFFFFFFFF),
        CHIP(0xFF161D2C, 0xFF212C42, 0xFF121826, 0xFF2D3A54, 0xFFCBD5E1),
        SUCCESS(0xFF065F46, 0xFF047857, 0xFF064E3B, 0xFF10B981, 0xFFFFFFFF),
        DANGER(0xFF7F1D1D, 0xFF991B1B, 0xFF5C1515, 0xFFEF4444, 0xFFFFFFFF);

        final int bg;
        final int bgHover;
        final int bgDisabled;
        final int border;
        final int textColor;

        Style(int bg, int bgHover, int bgDisabled, int border, int textColor) {
            this.bg = bg;
            this.bgHover = bgHover;
            this.bgDisabled = bgDisabled;
            this.border = border;
            this.textColor = textColor;
        }
    }

    private final Style style;
    private final Runnable onPressAction;
    private final boolean leftAlign;
    private final boolean gearIcon;

    public ModernButton(int x, int y, int width, int height, Component message, Style style, boolean leftAlign, Runnable onPressAction) {
        this(x, y, width, height, message, style, leftAlign, false, onPressAction);
    }

    public ModernButton(int x, int y, int width, int height, Component message, Style style, boolean leftAlign, boolean gearIcon, Runnable onPressAction) {
        super(x, y, width, height, message);
        this.style = style;
        this.leftAlign = leftAlign;
        this.gearIcon = gearIcon;
        this.onPressAction = onPressAction;
    }

    public static ModernButton of(int x, int y, int w, int h, String label, Style style, Runnable onPress) {
        return new ModernButton(x, y, w, h, Component.literal(label), style, false, false, onPress);
    }

    public static ModernButton nav(int x, int y, int w, int h, String label, boolean selected, Runnable onPress) {
        return new ModernButton(x, y, w, h, Component.literal(label), selected ? Style.NAV_ACTIVE : Style.NAV_INACTIVE, true, false, onPress);
    }

    public static ModernButton gear(int x, int y, int size, boolean selected, Runnable onPress) {
        return new ModernButton(x, y, size, size, Component.literal("Settings"), selected ? Style.PRIMARY : Style.CHIP, false, true, onPress);
    }

    @Override
    public void onPress(InputWithModifiers input) {
        if (onPressAction != null) {
            onPressAction.run();
        }
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        int h = getHeight();

        boolean hovered = this.isHoveredOrFocused() && this.active;
        int fill = !this.active ? style.bgDisabled : (hovered ? style.bgHover : style.bg);

        if ((fill >>> 24) > 0) {
            // Subtle chamfered corner look (inset 1px on corners for a pill/rounded feel)
            g.fill(x + 1, y, x + w - 1, y + h, fill);
            g.fill(x, y + 1, x + w, y + h - 1, fill);
        }

        int borderColor = hovered && style == Style.CHIP ? 0xFF4D6BFE : style.border;
        if ((borderColor >>> 24) > 0) {
            if (style == Style.NAV_ACTIVE) {
                // DeepSeek-style cobalt left accent bar on active sidebar nav item
                g.fill(x, y + 2, x + 2, y + h - 2, borderColor);
            } else {
                g.fill(x + 1, y, x + w - 1, y + 1, borderColor);
                g.fill(x + 1, y + h - 1, x + w - 1, y + h, borderColor);
                g.fill(x, y + 1, x + 1, y + h - 1, borderColor);
                g.fill(x + w - 1, y + 1, x + w, y + h - 1, borderColor);
            }
        }

        if (gearIcon) {
            drawGearIcon(g, x + w / 2, y + h / 2, this.active ? style.textColor : 0xFF64748B, fill);
            return;
        }

        Font font = Minecraft.getInstance().font;
        String text = font.plainSubstrByWidth(getMessage().getString(), w - 10);
        int textColor = this.active ? style.textColor : 0xFF64748B;
        if (style == Style.NAV_ACTIVE) {
            textColor = 0xFFFFFFFF;
        }
        int textY = y + (h - 8) / 2;
        if (leftAlign) {
            g.text(font, text, x + 8, textY, textColor, false);
        } else {
            int textW = font.width(text);
            g.text(font, text, x + (w - textW) / 2, textY, textColor, false);
        }
    }

    private static void drawGearIcon(GuiGraphicsExtractor g, int cx, int cy, int fg, int bgFill) {
        int hole = (bgFill >>> 24) > 0 ? bgFill : 0xFF101520;
        // 8 gear teeth (cardinal + diagonal)
        g.fill(cx - 1, cy - 5, cx + 1, cy + 5, fg);
        g.fill(cx - 5, cy - 1, cx + 5, cy + 1, fg);
        g.fill(cx - 4, cy - 4, cx - 2, cy - 2, fg);
        g.fill(cx + 2, cy - 4, cx + 4, cy - 2, fg);
        g.fill(cx - 4, cy + 2, cx - 2, cy + 4, fg);
        g.fill(cx + 2, cy + 2, cx + 4, cy + 4, fg);
        // Gear ring body
        g.fill(cx - 3, cy - 3, cx + 3, cy + 3, fg);
        // Center hole
        g.fill(cx - 1, cy - 1, cx + 1, cy + 1, hole);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        this.defaultButtonNarrationText(output);
    }
}
