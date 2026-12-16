package com.justenoughagents.client.gui;

import com.mojang.blaze3d.matrix.MatrixStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.AbstractGui;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.widget.button.Button;
import net.minecraft.util.text.ITextComponent;

public class ModernButton extends Button {
    public enum Style {
        PRIMARY,
        SECONDARY,
        GHOST,
        SUCCESS,
        DANGER
    }

    private Style style;
    private boolean selected;

    public ModernButton(int x, int y, int width, int height, ITextComponent message, IPressable onPress, Style style) {
        super(x, y, width, height, message, onPress);
        this.style = style == null ? Style.SECONDARY : style;
        this.selected = false;
    }

    public ModernButton setSelected(boolean selected) {
        this.selected = selected;
        return this;
    }

    public ModernButton setStyle(Style style) {
        this.style = style;
        return this;
    }

    @Override
    public void renderButton(MatrixStack ms, int mouseX, int mouseY, float partialTicks) {
        int bg;
        int border;
        int textColor;

        if (!this.active) {
            bg = 0xAA171C28;
            border = 0xFF283146;
            textColor = 0xFF6B778F;
        } else if (style == Style.PRIMARY || selected) {
            bg = this.isHovered() ? 0xFF5D7DF9 : 0xFF4D6BFE;
            border = 0xFF7B95FF;
            textColor = 0xFFFFFFFF;
        } else if (style == Style.SUCCESS) {
            bg = this.isHovered() ? 0xFF1D9464 : 0xFF157A52;
            border = 0xFF34D399;
            textColor = 0xFFFFFFFF;
        } else if (style == Style.DANGER) {
            bg = this.isHovered() ? 0xFFB83344 : 0xFF8F2433;
            border = 0xFFF87171;
            textColor = 0xFFFFFFFF;
        } else if (style == Style.GHOST) {
            bg = this.isHovered() ? 0x443B4868 : 0x00000000;
            border = this.isHovered() ? 0x664A5B82 : 0x00000000;
            textColor = this.isHovered() ? 0xFFFFFFFF : 0xFFB9C4DC;
        } else {
            bg = this.isHovered() ? 0xFF232B3E : 0xFF181E2C;
            border = this.isHovered() ? 0xFF4F6490 : 0xFF2B354B;
            textColor = 0xFFE6ECF7;
        }

        int x2 = this.x + this.width;
        int y2 = this.y + this.height;
        AbstractGui.fill(ms, this.x, this.y, x2, y2, bg);
        if ((border >>> 24) > 0) {
            AbstractGui.fill(ms, this.x, this.y, x2, this.y + 1, border);
            AbstractGui.fill(ms, this.x, y2 - 1, x2, y2, border);
            AbstractGui.fill(ms, this.x, this.y, this.x + 1, y2, border);
            AbstractGui.fill(ms, x2 - 1, this.y, x2, y2, border);
        }

        FontRenderer font = Minecraft.getInstance().font;
        String label = this.getMessage().getString();
        int maxW = Math.max(8, this.width - 6);
        if (font.width(label) > maxW) {
            label = font.plainSubstrByWidth(label, Math.max(4, maxW - 6)) + "..";
        }
        int tx = this.x + (this.width - font.width(label)) / 2;
        int ty = this.y + (this.height - 8) / 2;
        font.draw(ms, label, tx, ty, textColor);
    }
}
