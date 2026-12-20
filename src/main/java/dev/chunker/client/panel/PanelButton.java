package dev.chunker.client.panel;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.entity.RenderItem;
import net.minecraft.item.ItemStack;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

public class PanelButton extends GuiButton {

    public enum Style {
        NORMAL,
        ACTIVE,
        PRIMARY,
        DANGER
    }

    private static final RenderItem ITEM_RENDER = new RenderItem();

    private Style style = Style.NORMAL;
    private boolean tab;
    private ItemStack icon;

    public PanelButton(int id, int x, int y, int width) {
        this(id, x, y, width, 18);
    }

    public PanelButton(int id, int x, int y, int width, int height) {
        super(id, x, y, width, height, "");
        visible = false;
    }

    public PanelButton asTab(ItemStack icon) {
        this.tab = true;
        this.icon = icon;
        return this;
    }

    public void show(String caption, boolean active, Style style) {
        this.style = style;
        displayString = caption;
        enabled = active;
        visible = true;
    }

    @Override
    public void drawButton(Minecraft mc, int mouseX, int mouseY) {
        if (!visible) return;
        field_146123_n = mouseX >= xPosition && mouseY >= yPosition
            && mouseX < xPosition + width
            && mouseY < yPosition + height;
        if (tab) {
            drawTab(mc, field_146123_n);
            return;
        }
        drawVanillaButton(mc, field_146123_n);
    }

    private void drawVanillaButton(Minecraft mc, boolean hovered) {
        boolean selected = style == Style.ACTIVE;
        int state = !enabled && !selected ? 0 : hovered && enabled ? 2 : 1;
        mc.getTextureManager()
            .bindTexture(buttonTextures);
        GL11.glEnable(GL11.GL_BLEND);
        OpenGlHelper.glBlendFunc(770, 771, 1, 0);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        applyTint(selected);

        int v = 46 + state * 20;
        int leftW = width / 2;
        int rightW = width - leftW;
        int topH = height / 2;
        int bottomH = height - topH;

        drawTexturedModalRect(xPosition, yPosition, 0, v, leftW, topH);
        drawTexturedModalRect(xPosition + leftW, yPosition, 200 - rightW, v, rightW, topH);
        drawTexturedModalRect(xPosition, yPosition + topH, 0, v + 20 - bottomH, leftW, bottomH);
        drawTexturedModalRect(xPosition + leftW, yPosition + topH, 200 - rightW, v + 20 - bottomH, rightW, bottomH);

        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        mouseDragged(mc, 0, 0);

        int textColor;
        if (!enabled && !selected) {
            textColor = 0xA0A0A0;
        } else if (hovered && enabled) {
            textColor = 0xFFFFA0;
        } else if (selected) {
            textColor = 0xA8FFB0;
        } else if (style == Style.DANGER) {
            textColor = 0xFFD8D8;
        } else {
            textColor = 0xE0E0E0;
        }

        var font = mc.fontRenderer;
        var text = font.trimStringToWidth(displayString, width - 8);
        drawCenteredString(font, text, xPosition + width / 2, yPosition + (height - 8) / 2, textColor);
    }

    private void applyTint(boolean selected) {
        if (!enabled && !selected) {
            GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            return;
        }
        switch (style) {
            case ACTIVE -> GL11.glColor4f(0.76F, 1.0F, 0.80F, 1.0F);
            case PRIMARY -> GL11.glColor4f(0.74F, 1.0F, 0.78F, 1.0F);
            case DANGER -> GL11.glColor4f(1.0F, 0.76F, 0.76F, 1.0F);
            case NORMAL -> GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    private void drawTab(Minecraft mc, boolean hovered) {
        boolean selected = style == Style.ACTIVE;
        int x = xPosition;
        int y = selected ? yPosition : yPosition + 2;
        int w = width;
        int h = selected ? height + 3 : height - 2;

        // Draw the outer black border with 1-pixel cut top corners.
        drawRect(x + 2, y, x + w - 2, y + 1, 0xFF000000);
        drawRect(x + 1, y + 1, x + 2, y + 2, 0xFF000000);
        drawRect(x + w - 2, y + 1, x + w - 1, y + 2, 0xFF000000);
        drawRect(x, y + 2, x + 1, y + h, 0xFF000000);
        drawRect(x + w - 1, y + 2, x + w, y + h, 0xFF000000);

        int bg = selected ? 0xFFC6C6C6 : (hovered && enabled ? 0xFF9E9E9E : 0xFF8B8B8B);
        int highlight = selected ? 0xFFFFFFFF : 0xFFB0B0B0;
        int shadow = 0xFF555555;

        // Fill the tab interior background.
        drawRect(x + 1, y + 2, x + w - 1, y + h, bg);
        drawRect(x + 2, y + 1, x + w - 2, y + 2, bg);

        // Draw the top and left bevel highlights.
        drawRect(x + 2, y + 1, x + w - 2, y + 3, highlight);
        drawRect(x + 1, y + 2, x + 3, y + h, highlight);

        // Draw the right bevel shadow.
        drawRect(x + w - 3, y + 3, x + w - 1, y + h, shadow);
        drawRect(x + w - 3, y + 2, x + w - 2, y + 3, bg);

        // Extend the active tab downward so it merges seamlessly into the panel's top border.
        if (selected) {
            drawRect(x + 3, y + h - 3, x + w - 3, y + h, bg);
        }

        var font = mc.fontRenderer;
        int iconSpace = icon != null && w >= 60 ? 18 : 0;
        var text = font.trimStringToWidth(displayString, w - 10 - iconSpace);
        int textWidth = font.getStringWidth(text);
        int contentWidth = iconSpace + textWidth;
        int startX = x + (w - contentWidth) / 2;
        int textY = y + (selected ? 7 : 6);

        if (iconSpace > 0) {
            drawIcon(mc, icon, startX, y + (selected ? 3 : 2));
        }

        if (selected) {
            font.drawString(text, startX + iconSpace, textY, 0x404040);
        } else {
            int color = !enabled ? 0xA0A0A0 : hovered ? 0xFFFFA0 : 0xE0E0E0;
            font.drawStringWithShadow(text, startX + iconSpace, textY, color);
        }
    }

    private static void drawIcon(Minecraft mc, ItemStack stack, int x, int y) {
        GL11.glPushMatrix();
        RenderHelper.enableGUIStandardItemLighting();
        GL11.glEnable(GL12.GL_RESCALE_NORMAL);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        ITEM_RENDER.renderItemAndEffectIntoGUI(mc.fontRenderer, mc.getTextureManager(), stack, x, y);
        RenderHelper.disableStandardItemLighting();
        GL11.glDisable(GL12.GL_RESCALE_NORMAL);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glPopMatrix();
    }
}
