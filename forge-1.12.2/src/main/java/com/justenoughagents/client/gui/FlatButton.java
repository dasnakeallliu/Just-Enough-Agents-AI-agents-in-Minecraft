package com.justenoughagents.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.renderer.GlStateManager;

/**
 * Clean flat dark-theme button for Minecraft 1.12.2 Forge (pure Java 8), matching 1.20.1 ModernButton.
 * Supports chamfered pill borders, left-aligned sidebar nav items, and the original 8-tooth pixel gear icon.
 */
public class FlatButton extends GuiButton {
    public enum Style {
        NORMAL(0xFF1A2233, 0xFF243047, 0xFF2B3954, 0xFFE2E8F0),
        ACCENT(0xFF4D6BFE, 0xFF607DFF, 0xFF607DFF, 0xFFFFFFFF),
        ACTIVE(0xFF1B2438, 0xFF23304A, 0xFF4D6BFE, 0xFFFFFFFF),
        SUCCESS(0xFF065F46, 0xFF047857, 0xFF10B981, 0xFFFFFFFF),
        DANGER(0xFF7F1D1D, 0xFF991B1B, 0xFFEF4444, 0xFFFFFFFF),
        GHOST(0x00000000, 0xFF171E2E, 0x00000000, 0xFF94A3B8);

        final int bg;
        final int bgHover;
        final int border;
        final int text;

        Style(int bg, int bgHover, int border, int text) {
            this.bg = bg;
            this.bgHover = bgHover;
            this.border = border;
            this.text = text;
        }
    }

    private Style style;
    private boolean leftAlign;
    private boolean gearIcon;

    public FlatButton(int buttonId, int x, int y, int widthIn, int heightIn, String buttonText) {
        this(buttonId, x, y, widthIn, heightIn, buttonText, Style.NORMAL);
    }

    public FlatButton(int buttonId, int x, int y, int widthIn, int heightIn, String buttonText, Style style) {
        super(buttonId, x, y, widthIn, heightIn, buttonText);
        this.style = style == null ? Style.NORMAL : style;
    }

    public static FlatButton gear(int buttonId, int x, int y, int size, boolean selected) {
        FlatButton btn = new FlatButton(buttonId, x, y, size, size, "", selected ? Style.ACCENT : Style.NORMAL);
        btn.gearIcon = true;
        return btn;
    }

    public static FlatButton nav(int buttonId, int x, int y, int w, int h, String label, boolean selected) {
        FlatButton btn = new FlatButton(buttonId, x, y, w, h, label, selected ? Style.ACTIVE : Style.GHOST);
        btn.leftAlign = true;
        return btn;
    }

    public FlatButton setStyle(Style style) {
        this.style = style == null ? Style.NORMAL : style;
        return this;
    }

    @Override
    public void drawButton(Minecraft mc, int mouseX, int mouseY, float partialTicks) {
        if (!this.visible) return;
        FontRenderer font = mc.fontRenderer;
        this.hovered = mouseX >= this.x && mouseY >= this.y
                && mouseX < this.x + this.width && mouseY < this.y + this.height;

        GlStateManager.disableLighting();
        GlStateManager.disableDepth();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(
                GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);

        int bg = !this.enabled ? 0xFF111622 : (this.hovered ? style.bgHover : style.bg);
        int border = !this.enabled ? 0xFF1E2638 : (this.hovered && style == Style.NORMAL ? 0xFF4D6BFE : style.border);
        int txtCol = !this.enabled ? 0xFF64748B : style.text;

        if ((bg >>> 24) != 0) {
            // Subtle chamfered pill fill
            Gui.drawRect(this.x + 1, this.y, this.x + this.width - 1, this.y + this.height, bg);
            Gui.drawRect(this.x, this.y + 1, this.x + this.width, this.y + this.height - 1, bg);
        }

        if ((border >>> 24) != 0) {
            if (style == Style.ACTIVE && leftAlign) {
                // DeepSeek-style cobalt left accent bar on active sidebar nav item
                Gui.drawRect(this.x, this.y + 2, this.x + 2, this.y + this.height - 2, border);
            } else {
                Gui.drawRect(this.x + 1, this.y, this.x + this.width - 1, this.y + 1, border);
                Gui.drawRect(this.x + 1, this.y + this.height - 1, this.x + this.width - 1, this.y + this.height, border);
                Gui.drawRect(this.x, this.y + 1, this.x + 1, this.y + this.height - 1, border);
                Gui.drawRect(this.x + this.width - 1, this.y + 1, this.x + this.width, this.y + this.height - 1, border);
            }
        }

        if (gearIcon) {
            drawGearIcon(this.x + this.width / 2, this.y + this.height / 2, txtCol, bg);
            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
            return;
        }

        String label = this.displayString == null ? "" : this.displayString;
        int maxTextW = Math.max(4, this.width - 8);
        if (font.getStringWidth(label) > maxTextW) {
            label = font.trimStringToWidth(label, Math.max(4, maxTextW - 6)) + "..";
        }
        int ty = this.y + (this.height - font.FONT_HEIGHT) / 2;
        if (leftAlign) {
            font.drawStringWithShadow(label, this.x + 6, ty, txtCol);
        } else {
            int tx = this.x + (this.width - font.getStringWidth(label)) / 2;
            font.drawStringWithShadow(label, tx, ty, txtCol);
        }
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private static void drawGearIcon(int cx, int cy, int fg, int bgFill) {
        int hole = (bgFill >>> 24) > 0 ? bgFill : 0xFF101520;
        // 8 gear teeth (cardinal + diagonal)
        Gui.drawRect(cx - 1, cy - 5, cx + 1, cy + 5, fg);
        Gui.drawRect(cx - 5, cy - 1, cx + 5, cy + 1, fg);
        Gui.drawRect(cx - 4, cy - 4, cx - 2, cy - 2, fg);
        Gui.drawRect(cx + 2, cy - 4, cx + 4, cy - 2, fg);
        Gui.drawRect(cx - 4, cy + 2, cx - 2, cy + 4, fg);
        Gui.drawRect(cx + 2, cy + 2, cx + 4, cy + 4, fg);
        // Gear ring body
        Gui.drawRect(cx - 3, cy - 3, cx + 3, cy + 3, fg);
        // Center hole
        Gui.drawRect(cx - 1, cy - 1, cx + 1, cy + 1, hole);
    }
}
