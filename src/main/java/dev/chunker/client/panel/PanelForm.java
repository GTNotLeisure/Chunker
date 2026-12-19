package dev.chunker.client.panel;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiTextField;

import org.lwjgl.input.Keyboard;

import dev.chunker.area.Selection;
import dev.chunker.area.Shape;
import dev.chunker.area.Traversal;

public class PanelForm {

    public enum Field {
        DIMENSION,
        X,
        Z,
        RX,
        RZ,
        LIMIT,
        CSV,
        RADIUS
    }

    private final Map<Field, GuiTextField> fields = new EnumMap<>(Field.class);
    private final List<String> shapes = Shape.names();
    private String shape = "square";
    private String pattern = "ring";

    public void place(FontRenderer font, Field field, int x, int y, int width) {
        var editor = new GuiTextField(font, x + 1, y + 1, width - 2, 15);
        editor.setMaxStringLength(field == Field.CSV ? 96 : 20);
        editor.setVisible(false);
        editor.setTextColor(0xE0E0E0);
        editor.setDisabledTextColour(0x707070);
        var previous = fields.put(field, editor);
        if (previous != null) editor.setText(previous.getText());
    }

    public void load(Selection selection) {
        set(Field.DIMENSION, selection.dimension());
        set(Field.X, selection.centerX());
        set(Field.Z, selection.centerZ());
        set(Field.RX, selection.radiusX());
        set(Field.RZ, selection.radiusZ());
        set(Field.LIMIT, selection.limit());
        shape = selection.shape();
        pattern = selection.pattern();
        if (pattern.startsWith("csv:")) {
            fields.get(Field.CSV)
                .setText(pattern.substring(4));
            pattern = "csv";
        }
    }

    public void set(Field key, double value) {
        fields.get(key)
            .setText(value == (long) value ? Long.toString((long) value) : Double.toString(value));
    }

    public GuiTextField field(Field key) {
        return fields.get(key);
    }

    public int integer(Field key) {
        return Integer.parseInt(
            field(key).getText()
                .strip());
    }

    private double number(Field key) {
        return Double.parseDouble(
            field(key).getText()
                .strip());
    }

    public Selection selection() {
        int dimension = integer(Field.DIMENSION), limit = integer(Field.LIMIT);
        if (csv()) return Selection.defaults(dimension)
            .limit(limit)
            .pattern(
                "csv:" + field(Field.CSV).getText()
                    .strip());
        double x = number(Field.RX), z = stretched() ? number(Field.RZ) : x;
        return new Selection(dimension, shape, number(Field.X), number(Field.Z), x, z, pattern, limit).withRadii(x, z);
    }

    public boolean stretched() {
        return Shape.of(shape)
            .usesBothRadii();
    }

    public String shape() {
        return shape;
    }

    public String pattern() {
        return pattern;
    }

    public boolean csv() {
        return "csv".equals(pattern);
    }

    public void cycleShape(boolean reverse) {
        shape = next(shapes, shape, reverse);
    }

    public void cyclePattern(boolean reverse) {
        pattern = next(Traversal.PATTERNS, pattern, reverse);
    }

    private static String next(List<String> values, String value, boolean reverse) {
        return values.get(Math.floorMod(values.indexOf(value) + (reverse ? -1 : 1), values.size()));
    }

    public void hideAll() {
        for (var field : fields.values()) field.setVisible(false);
    }

    public void tick() {
        for (var field : fields.values()) field.updateCursorCounter();
    }

    public void click(int x, int y, int button) {
        for (var field : fields.values()) {
            if (field.getVisible()) field.mouseClicked(x, y, button);
            else field.setFocused(false);
        }
    }

    public boolean key(char character, int code, boolean reverse) {
        var active = fields.values()
            .stream()
            .filter(GuiTextField::getVisible)
            .toList();
        if (active.isEmpty()) return false;
        for (int i = 0; i < active.size(); i++) {
            var field = active.get(i);
            if (!field.isFocused()) continue;
            if (code != Keyboard.KEY_TAB) return field.textboxKeyTyped(character, code);
            field.setFocused(false);
            var next = active.get(Math.floorMod(i + (reverse ? -1 : 1), active.size()));
            next.setFocused(true);
            next.setSelectionPos(0);
            return true;
        }
        if (code != Keyboard.KEY_TAB) return false;
        active.get(0)
            .setFocused(true);
        return true;
    }
}
