package dev.chunker.client.panel;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.resources.I18n;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;

import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import dev.chunker.area.Selection;
import dev.chunker.client.ChunkerGuiFactory;
import dev.chunker.client.ClientTerrain;
import dev.chunker.client.panel.PanelButton.Style;
import dev.chunker.client.panel.PanelForm.Field;
import dev.chunker.config.Settings.Mode;
import dev.chunker.network.PanelProtocol.Action;
import dev.chunker.network.PanelProtocol.Job;
import dev.chunker.task.GenerationTask.State;

public class PanelScreen extends GuiScreen {

    private enum Button {
        GENERATION,
        TERRAIN,
        SETTINGS,
        DONE,
        HERE,
        SHAPE,
        PATTERN,
        START,
        PAUSE,
        CANCEL,
        LIMIT,
        CONFIRM,
        BACK,
        RECEIVE,
        PREVIEW,
        REAL,
        OFF,
        RADIUS
    }

    private static final int TEXT = 0x404040;
    private static final int MUTED = 0x555555;
    private static final int ACCENT = 0x55FF55;
    private static final int WARNING = 0x9E2B25;
    private static final int CARD_TEXT = 0xFFFFFF;
    private static final int CARD_MUTED = 0xCCCCCC;
    private static final int CARD_WARNING = 0xFFFF55;
    private static final int HEIGHT = 224;
    private static final int PANEL_TOP = 20;
    private static final int PAD_X = 10;

    private static final ItemStack ICON_GENERATION = new ItemStack(Blocks.grass);
    private static final ItemStack ICON_TERRAIN = new ItemStack(Items.filled_map);

    private final Map<Button, PanelButton> controls = new EnumMap<>(Button.class);
    private final PanelForm form = new PanelForm();
    private final PanelSession session = new PanelSession();
    private final ClientTerrain terrain;
    private final EntityPlayer player;
    private boolean terrainPage;
    private int left;
    private int top;
    private int span;
    private int target;
    private UUID displayed;
    private int displayedLimit;
    private boolean validDimension;
    private long upperBound;
    private int radius;

    public PanelScreen(ClientTerrain terrain, EntityPlayer player) {
        this.terrain = terrain;
        this.player = player;
        this.target = player.dimension;
        this.terrainPage = !terrain.available();
    }

    @Override
    public void initGui() {
        Keyboard.enableRepeatEvents(true);
        span = Math.min(396, width - 28);
        left = (width - span) / 2;
        top = (height - HEIGHT) / 2;
        int half = (span - 4) / 2;
        int third = (span - 8) / 3;
        int center = (span - 116) / 2;
        int tabWidth = Math.min(136, (span + PAD_X * 2 - 2) / 2);
        boolean first = controls.isEmpty();
        buttonList.clear();
        tab(Button.GENERATION, -PAD_X, 0, tabWidth, ICON_GENERATION);
        tab(Button.TERRAIN, -PAD_X + tabWidth + 2, 0, tabWidth, ICON_TERRAIN);
        button(Button.SETTINGS, span - 118, 25, 68, 18);
        button(Button.DONE, span - 46, 25, 46, 18);
        input(Field.DIMENSION, 0, 61, 50);
        input(Field.X, 54, 61, center);
        input(Field.Z, 58 + center, 61, center);
        button(Button.HERE, span - 54, 60, 54, 18);
        input(Field.RX, 0, 91, (half - 4) / 2);
        input(Field.RZ, (half - 4) / 2 + 4, 91, (half - 4) / 2);
        input(Field.LIMIT, half + 4, 91, span - half - 58);
        button(Button.LIMIT, span - 50, 90, 50, 18);
        input(Field.CSV, 0, 113, half);
        button(Button.SHAPE, 0, 112, half, 18);
        button(Button.PATTERN, half + 4, 112, span - half - 4, 18);
        button(Button.START, 0, 178, third, 20);
        button(Button.PAUSE, third + 4, 178, third, 20);
        button(Button.CANCEL, third * 2 + 8, 178, span - third * 2 - 8, 20);
        button(Button.CONFIRM, 0, 178, half, 20);
        button(Button.BACK, half + 4, 178, span - half - 4, 20);
        button(Button.RECEIVE, span - 110, 66, 104, 18);
        button(Button.PREVIEW, 0, 119, third, 18);
        button(Button.REAL, third + 4, 119, third, 18);
        button(Button.OFF, third * 2 + 8, 119, span - third * 2 - 8, 18);
        input(Field.RADIUS, span - 112, 143, 58);
        button(Button.RADIUS, span - 50, 142, 50, 18);
        if (first) form.load(
            Selection.defaults(target)
                .center(Math.floor(player.posX), Math.floor(player.posZ)));
        updateSelection();
    }

    private void button(Button key, int x, int y, int width, int height) {
        var control = new PanelButton(key.ordinal(), left + x, top + y, width, height);
        controls.put(key, control);
        buttonList.add(control);
    }

    private void tab(Button key, int x, int y, int width, ItemStack icon) {
        var control = new PanelButton(key.ordinal(), left + x, top + y, width, PANEL_TOP).asTab(icon);
        controls.put(key, control);
        buttonList.add(control);
    }

    private void input(Field key, int x, int y, int width) {
        form.place(fontRendererObj, key, left + x, top + y, width);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    @Override
    public void onGuiClosed() {
        Keyboard.enableRepeatEvents(false);
        if (session.prompt() != null && mc.thePlayer == player && terrain.available()) session.dismiss(target);
    }

    @Override
    public void updateScreen() {
        if (mc.thePlayer != player) {
            mc.displayGuiScreen(null);
            return;
        }
        form.tick();
        if (!session.tick(target, terrain.available())) return;
        var view = session.view();
        if (!view.operator()) terrainPage = true;
        if (radius != view.radius()) {
            radius = view.radius();
            form.set(Field.RADIUS, radius);
        }
        Job job = session.job(target);
        if (job == null) {
            displayed = null;
        } else if (!job.id()
            .equals(displayed)) {
                form.load(job.selection());
                displayed = job.id();
                displayedLimit = job.selection()
                    .limit();
                updateSelection();
            } else if (displayedLimit != job.selection()
                .limit()
                && !form.field(Field.LIMIT)
                    .isFocused()) {
                        displayedLimit = job.selection()
                            .limit();
                        form.set(Field.LIMIT, displayedLimit);
                        updateSelection();
                    }
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        drawWindowFrame(left - PAD_X, top + PANEL_TOP, span + PAD_X * 2, HEIGHT - PANEL_TOP);
        drawItemIcon(terrainPage ? ICON_TERRAIN : ICON_GENERATION, left, top + 26);
        text(20, 30, "Chunker", TEXT);
        drawGroove(0, 46, span);
        drawGroove(0, 202, span);
        form.hideAll();
        for (var button : controls.values()) button.visible = false;
        boolean free = session.prompt() == null && !session.waiting();
        show(Button.SETTINGS, tr("settings"), free, Style.NORMAL);
        show(Button.DONE, I18n.format("gui.done"), true, Style.NORMAL);
        show(
            Button.GENERATION,
            tr("generation"),
            free && session.operator(),
            terrainPage ? Style.NORMAL : Style.ACTIVE);
        show(Button.TERRAIN, tr("terrain"), free, terrainPage ? Style.ACTIVE : Style.NORMAL);
        if (terrainPage) drawTerrain(free);
        else drawGeneration(free);
        if (session.prompt() != null) {
            if (terrainPage) {
                drawInsetBox(0, 160, span, 16);
                cardLine(164, tr("confirm." + key(session.prompt())), CARD_WARNING);
            }
            show(Button.CONFIRM, tr("confirm"), true, Style.DANGER);
            show(Button.BACK, tr("back"), true, Style.NORMAL);
        }
        drawFooter();
        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    private void drawGeneration(boolean free) {
        var job = session.job(target);
        boolean current = session.current(target) && validDimension;
        boolean edit = free && current && job == null;
        boolean changing = free && current && job != null;
        boolean area = edit && !form.csv();
        editor(Field.DIMENSION, tr("dimension"), free && session.operator());
        editor(Field.X, tr("center", "X"), area);
        editor(Field.Z, tr("center", "Z"), area);
        show(Button.HERE, tr("here"), area, Style.NORMAL);
        editor(Field.RX, tr("radius", "X"), area);
        editor(Field.RZ, tr("radius", "Z"), area && form.stretched());
        editor(Field.LIMIT, tr("limit"), edit || changing);
        show(Button.LIMIT, tr("apply"), changing, Style.NORMAL);
        if (form.csv()) editor(Field.CSV, "", edit);
        else show(Button.SHAPE, tr("shape", option("shape", form.shape())), edit, Style.NORMAL);
        show(Button.PATTERN, tr("pattern", option("pattern", form.pattern())), edit, Style.NORMAL);

        drawInsetBox(0, 134, span, 40);
        if (!current) {
            cardLine(141, tr(validDimension ? "waiting" : "invalid"), CARD_MUTED);
        } else if (job == null) {
            if (upperBound < 0 && !form.csv()) cardLine(141, tr("invalid"), CARD_WARNING);
            else if (form.csv()) cardLine(141, tr("idle"), CARD_MUTED);
            else cardLine(141, tr("estimate", upperBound), ACCENT);
        } else {
            double fraction = job.total() == 0 ? 0 : (double) job.next() / job.total();
            var state = I18n.format("chunker.state." + key(job.state()));
            cardText(6, 139, state + "   " + decimal(100 * fraction) + "%", ACCENT);
            String eta = job.eta() < 0 || job.state() != State.RUNNING ? "-" : Long.toString(job.eta());
            cardRight(139, tr("speed", decimal(job.state() == State.RUNNING ? job.rate() : 0), eta), CARD_TEXT);
            drawExperienceBar(6, 151, span - 12, fraction);
        }
        if (session.prompt() != null) {
            cardLine(160, tr("confirm." + key(session.prompt())), CARD_WARNING);
            return;
        }
        if (job != null) cardLine(160, tr("progress", job.next(), job.total(), job.completed()), CARD_MUTED);
        else cardLine(158, tr(form.csv() ? "csv" : "write"), CARD_WARNING);
        show(Button.START, tr("start"), edit && upperBound >= 0, Style.PRIMARY);
        show(Button.PAUSE, tr(job != null && job.state() == State.PAUSED ? "resume" : "pause"), changing, Style.NORMAL);
        show(Button.CANCEL, tr("cancel"), changing, Style.DANGER);
    }

    private void drawTerrain(boolean free) {
        var view = session.view();
        boolean edit = free && session.operator();
        boolean receiving = terrain.receiving();
        text(0, 51, tr("personal"), TEXT);
        drawInsetBox(0, 62, span, 36);
        cardText(
            6,
            68,
            tr(terrain.attached() ? "ready" : "missing", terrain.rendererName()),
            terrain.attached() ? ACCENT : CARD_WARNING);
        show(
            Button.RECEIVE,
            tr(receiving ? "receiving" : "disabled"),
            free && terrain.available(),
            receiving ? Style.ACTIVE : Style.NORMAL);
        cardLine(85, tr("delivery", terrain.delivered(), decimal(terrain.rate()), terrain.pending()), CARD_MUTED);
        drawGroove(0, 102, span);
        text(0, 108, tr("server"), TEXT);
        if (view == null) {
            drawInsetBox(0, 120, span, 28);
            cardLine(130, tr(terrain.available() ? "waiting" : "unavailable"), CARD_MUTED);
            return;
        }
        if (view.operator()) right(108, decimal(view.mspt()) + " MSPT", MUTED);
        else right(108, tr("readonly"), MUTED);
        for (var mode : Mode.values()) {
            boolean selected = view.mode() == mode;
            show(Button.valueOf(mode.name()), tr(key(mode)), edit && !selected, selected ? Style.ACTIVE : Style.NORMAL);
        }
        text(0, 147, tr("distance", radius), TEXT);
        if (view.operator()) {
            editor(Field.RADIUS, "", edit);
            show(Button.RADIUS, tr("apply"), edit, Style.NORMAL);
        }
        if (session.prompt() == null) {
            drawInsetBox(0, 164, span, 34);
            cardLine(170, tr("mode." + key(view.mode())), view.mode() == Mode.REAL ? CARD_WARNING : CARD_MUTED);
            if (view.operator()) cardLine(184, tr("counts", view.previews(), view.generated()), CARD_TEXT);
        }
    }

    private void drawFooter() {
        String notice = session.notice();
        if (!terrain.available()) line(208, tr("unavailable"), WARNING);
        else if (notice != null) line(208, tr(notice.toLowerCase(Locale.ROOT)), WARNING);
        else if (session.view() == null || session.waiting()) line(208, tr("waiting"), MUTED);
        else if (terrainPage && !terrain.attached()) line(208, tr("needRenderer"), WARNING);
        else if (terrainPage) line(208, tr("preference"), MUTED);
        else line(208, tr("units"), MUTED);
    }

    private void drawWindowFrame(int x, int y, int w, int h) {
        // Draw the outer black border with 1-pixel cut corners.
        drawRect(x + 2, y, x + w - 2, y + 1, 0xFF000000);
        drawRect(x + 2, y + h - 1, x + w - 2, y + h, 0xFF000000);
        drawRect(x, y + 2, x + 1, y + h - 2, 0xFF000000);
        drawRect(x + w - 1, y + 2, x + w, y + h - 2, 0xFF000000);
        drawRect(x + 1, y + 1, x + 2, y + 2, 0xFF000000);
        drawRect(x + w - 2, y + 1, x + w - 1, y + 2, 0xFF000000);
        drawRect(x + 1, y + h - 2, x + 2, y + h - 1, 0xFF000000);
        drawRect(x + w - 2, y + h - 2, x + w - 1, y + h - 1, 0xFF000000);

        // Fill the classic Minecraft #C6C6C6 container background.
        drawRect(x + 1, y + 2, x + w - 1, y + h - 2, 0xFFC6C6C6);
        drawRect(x + 2, y + 1, x + w - 2, y + h - 1, 0xFFC6C6C6);

        // Draw the 2-pixel white bevel highlights along the top and left edges.
        drawRect(x + 2, y + 1, x + w - 2, y + 3, 0xFFFFFFFF);
        drawRect(x + 1, y + 2, x + 3, y + h - 2, 0xFFFFFFFF);

        // Draw the 2-pixel dark gray bevel shadows along the bottom and right edges.
        drawRect(x + 2, y + h - 3, x + w - 2, y + h - 1, 0xFF555555);
        drawRect(x + w - 3, y + 2, x + w - 1, y + h - 2, 0xFF555555);

        // Fill the neutral miter pixels at the top-right and bottom-left inner corners.
        drawRect(x + w - 3, y + 2, x + w - 2, y + 3, 0xFFC6C6C6);
        drawRect(x + 2, y + h - 3, x + 3, y + h - 2, 0xFFC6C6C6);
    }

    private void drawInsetBox(int x, int y, int w, int h) {
        int x1 = left + x;
        int y1 = top + y;
        int x2 = x1 + w;
        int y2 = y1 + h;
        drawRect(x1, y1, x2 - 1, y1 + 1, 0xFF373737);
        drawRect(x1, y1, x1 + 1, y2 - 1, 0xFF373737);
        drawRect(x1 + 1, y2 - 1, x2, y2, 0xFFFFFFFF);
        drawRect(x2 - 1, y1 + 1, x2, y2, 0xFFFFFFFF);
        drawRect(x2 - 1, y1, x2, y1 + 1, 0xFF8B8B8B);
        drawRect(x1, y2 - 1, x1 + 1, y2, 0xFF8B8B8B);
        drawRect(x1 + 1, y1 + 1, x2 - 1, y2 - 1, 0xFF242424);
    }

    private void drawGroove(int x, int y, int w) {
        drawRect(left + x, top + y, left + x + w, top + y + 1, 0xFF555555);
        drawRect(left + x, top + y + 1, left + x + w, top + y + 2, 0xFFFFFFFF);
    }

    private void drawExperienceBar(int x, int y, int w, double fraction) {
        double clamped = Math.max(0.0, Math.min(1.0, fraction));
        int px = left + x;
        int py = top + y;
        mc.getTextureManager()
            .bindTexture(Gui.icons);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        drawBarStrip(px, py, w, 64);
        int filled = (int) Math.round(w * clamped);
        if (filled > 0) {
            drawBarStrip(px, py, filled, 69);
        }
    }

    private void drawBarStrip(int x, int y, int width, int v) {
        if (width <= 0) return;
        if (width <= 182) {
            drawTexturedModalRect(x, y, 0, v, width, 5);
            return;
        }
        drawTexturedModalRect(x, y, 0, v, 2, 5);
        int remaining = width - 4;
        int cursor = x + 2;
        while (remaining > 0) {
            int chunk = Math.min(178, remaining);
            drawTexturedModalRect(cursor, y, 2, v, chunk, 5);
            cursor += chunk;
            remaining -= chunk;
        }
        drawTexturedModalRect(x + width - 2, y, 180, v, 2, 5);
    }

    private void drawItemIcon(ItemStack stack, int x, int y) {
        GL11.glPushMatrix();
        RenderHelper.enableGUIStandardItemLighting();
        GL11.glEnable(GL12.GL_RESCALE_NORMAL);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        itemRender.renderItemAndEffectIntoGUI(fontRendererObj, mc.getTextureManager(), stack, x, y);
        RenderHelper.disableStandardItemLighting();
        GL11.glDisable(GL12.GL_RESCALE_NORMAL);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glPopMatrix();
    }

    private void editor(Field key, String label, boolean enabled) {
        var editor = form.field(key);
        if (!enabled) editor.setFocused(false);
        editor.setEnabled(enabled);
        editor.setVisible(true);
        if (!label.isEmpty()) {
            fontRendererObj.drawString(label, editor.xPosition - 1, editor.yPosition - 11, TEXT);
        }
        editor.drawTextBox();
        int x1 = editor.xPosition - 1;
        int y1 = editor.yPosition - 1;
        int x2 = editor.xPosition + editor.width + 1;
        int y2 = editor.yPosition + editor.height + 1;
        drawRect(x1, y1, x2 - 1, y1 + 1, 0xFF373737);
        drawRect(x1, y1, x1 + 1, y2 - 1, 0xFF373737);
        drawRect(x1 + 1, y2 - 1, x2, y2, 0xFFFFFFFF);
        drawRect(x2 - 1, y1 + 1, x2, y2, 0xFFFFFFFF);
        drawRect(x2 - 1, y1, x2, y1 + 1, 0xFF8B8B8B);
        drawRect(x1, y2 - 1, x1 + 1, y2, 0xFF8B8B8B);
        editor.setVisible(enabled);
    }

    private void show(Button key, String text, boolean enabled, Style style) {
        controls.get(key)
            .show(text, enabled, style);
    }

    private void line(int y, String line, int color) {
        text(0, y, fontRendererObj.trimStringToWidth(line, span), color);
    }

    private void right(int y, String line, int color) {
        text(span - fontRendererObj.getStringWidth(line), y, line, color);
    }

    private void text(int x, int y, String line, int color) {
        fontRendererObj.drawString(line, left + x, top + y, color);
    }

    private void cardLine(int y, String line, int color) {
        cardText(6, y, fontRendererObj.trimStringToWidth(line, span - 12), color);
    }

    private void cardRight(int y, String line, int color) {
        cardText(span - 6 - fontRendererObj.getStringWidth(line), y, line, color);
    }

    private void cardText(int x, int y, String line, int color) {
        fontRendererObj.drawStringWithShadow(line, left + x, top + y, color);
    }

    private static String key(Enum<?> value) {
        return value.name()
            .toLowerCase(Locale.ROOT);
    }

    private static String decimal(double number) {
        return String.format(Locale.ROOT, "%.1f", number);
    }

    private static String option(String group, String value) {
        String key = "chunker.panel." + group + "." + value;
        String label = I18n.format(key);
        return label.equals(key) ? value : label;
    }

    private static String tr(String name, Object... args) {
        return I18n.format("chunker.panel." + name, args);
    }

    @Override
    protected void mouseClicked(int x, int y, int button) {
        form.click(x, y, button);
        super.mouseClicked(x, y, button);
    }

    @Override
    protected void keyTyped(char character, int code) {
        if (code == Keyboard.KEY_ESCAPE && session.prompt() != null) {
            session.dismiss(target);
            return;
        }
        if (!form.key(character, code, isShiftKeyDown())) super.keyTyped(character, code);
        updateSelection();
    }

    private void updateSelection() {
        upperBound = -1;
        validDimension = false;
        try {
            target = form.integer(Field.DIMENSION);
            validDimension = true;
            if (!form.stretched()) form.field(Field.RZ)
                .setText(
                    form.field(Field.RX)
                        .getText());
            upperBound = form.selection()
                .footprint()
                .size();
        } catch (IllegalArgumentException incomplete) {
            // Incomplete or invalid numbers are expected while the user is typing; keep the Start button disabled.
        }
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (!(button instanceof PanelButton) || !button.enabled || !button.visible) return;
        var key = Button.values()[button.id];
        try {
            switch (key) {
                case GENERATION, TERRAIN -> terrainPage = key == Button.TERRAIN;
                case SETTINGS -> mc.displayGuiScreen(new ChunkerGuiFactory.Screen(this));
                case DONE -> mc.displayGuiScreen(null);
                case HERE -> {
                    target = player.dimension;
                    form.set(Field.DIMENSION, target);
                    form.set(Field.X, Math.floor(player.posX));
                    form.set(Field.Z, Math.floor(player.posZ));
                }
                case SHAPE -> form.cycleShape(isShiftKeyDown());
                case PATTERN -> form.cyclePattern(isShiftKeyDown());
                case BACK -> session.dismiss(target);
                case RECEIVE -> terrain.receive(!terrain.receiving());
                case START -> session.action(Action.START, target, 0, form.selection());
                case LIMIT -> session.action(Action.LIMIT, target, form.integer(Field.LIMIT), null);
                case RADIUS -> session.action(Action.RADIUS, target, form.integer(Field.RADIUS), null);
                case PAUSE -> {
                    var job = session.job(target);
                    if (job != null)
                        session.action(job.state() == State.PAUSED ? Action.RESUME : Action.PAUSE, target, 0, null);
                }
                case CANCEL, CONFIRM -> session.action(Action.valueOf(key.name()), target, 0, null);
                case PREVIEW, REAL, OFF -> {
                    var view = session.view();
                    if (session.operator() && !view.mode()
                        .name()
                        .equals(key.name())) session.action(Action.valueOf(key.name()), target, 0, null);
                }
            }
            updateSelection();
        } catch (IllegalArgumentException invalid) {
            session.notice("invalid");
        }
    }
}
