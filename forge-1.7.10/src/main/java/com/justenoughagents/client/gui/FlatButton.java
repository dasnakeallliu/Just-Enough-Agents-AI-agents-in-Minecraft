package com.justenoughagents.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiButton;
import org.lwjgl.opengl.GL11;

/**
 * Clean flat dark-theme button for Minecraft 1.7.10 Forge (pure Java 8 + GL11).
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

    @Override
    public void drawButton(Minecraft mc, int mouseX, int mouseY) {
        if (!this.visible) return;
        FontRenderer font = mc.fontRenderer;
        this.field_146123_n = mouseX >= this.xPosition && mouseY >= this.yPosition
                && mouseX < this.xPosition + this.width && mouseY < this.yPosition + this.height;

        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);

        int bg = !this.enabled ? 0xFF111622 : (this.field_146123_n ? style.bgHover : style.bg);
        int border = !this.enabled ? 0xFF1E2638 : (this.field_146123_n && style == Style.NORMAL ? 0xFF4D6BFE : style.border);
        int txtCol = !this.enabled ? 0xFF64748B : style.text;

        int x = this.xPosition;
        int y = this.yPosition;
        if ((bg >>> 24) != 0) {
            Gui.drawRect(x + 1, y, x + this.width - 1, y + this.height, bg);
            Gui.drawRect(x, y + 1, x + this.width, y + this.height - 1, bg);
        }

        if ((border >>> 24) != 0) {
            if (style == Style.ACTIVE && leftAlign) {
                Gui.drawRect(x, y + 2, x + 2, y + this.height - 2, border);
            } else {
                Gui.drawRect(x + 1, y, x + this.width - 1, y + 1, border);
                Gui.drawRect(x + 1, y + this.height - 1, x + this.width - 1, y + this.height, border);
                Gui.drawRect(x, y + 1, x + 1, y + this.height - 1, border);
                Gui.drawRect(x + this.width - 1, y + 1, x + this.width, y + this.height - 1, border);
            }
        }

        if (gearIcon) {
            drawGearIcon(x + this.width / 2, y + this.height / 2, txtCol, bg);
            GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            return;
        }

        String label = this.displayString == null ? "" : this.displayString;
        int maxTextW = Math.max(4, this.width - 8);
        if (font.getStringWidth(label) > maxTextW) {
            label = font.trimStringToWidth(label, Math.max(4, maxTextW - 6)) + "..";
        }
        int ty = y + (this.height - font.FONT_HEIGHT) / 2;
        if (leftAlign) {
            font.drawStringWithShadow(label, x + 6, ty, txtCol);
        } else {
            int tx = x + (this.width - font.getStringWidth(label)) / 2;
            font.drawStringWithShadow(label, tx, ty, txtCol);
        }
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private static void drawGearIcon(int cx, int cy, int fg, int bgFill) {
        int hole = (bgFill >>> 24) > 0 ? bgFill : 0xFF101520;
        Gui.drawRect(cx - 1, cy - 5, cx + 1, cy + 5, fg);
        Gui.drawRect(cx - 5, cy - 1, cx + 5, cy + 1, fg);
        Gui.drawRect(cx - 4, cy - 4, cx - 2, cy - 2, fg);
        Gui.drawRect(cx + 2, cy - 4, cx + 4, cy - 2, fg);
        Gui.drawRect(cx - 4, cy + 2, cx - 2, cy + 4, fg);
        Gui.drawRect(cx + 2, cy + 2, cx + 4, cy + 4, fg);
        Gui.drawRect(cx - 3, cy - 3, cx + 3, cy + 3, fg);
        Gui.drawRect(cx - 1, cy - 1, cx + 1, cy + 1, hole);
    }
}
