package dev.chunker.client;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;

import com.gtnewhorizon.gtnhlib.config.ConfigurationManager;
import com.gtnewhorizon.gtnhlib.config.SimpleGuiFactory;

import cpw.mods.fml.client.config.DummyConfigElement;
import cpw.mods.fml.client.config.DummyConfigElement.DummyCategoryElement;
import cpw.mods.fml.client.config.GuiConfig;
import cpw.mods.fml.client.config.IConfigElement;
import dev.chunker.Chunker;
import dev.chunker.client.panel.PanelController;
import dev.chunker.config.ChunkerConfig;

public class ChunkerGuiFactory implements SimpleGuiFactory {

    @Override
    public Class<? extends GuiScreen> mainConfigGuiClass() {
        return Screen.class;
    }

    public static class Screen extends GuiConfig {

        private final Map<String, Map<String, String>> edits;

        public Screen(GuiScreen parent) {
            this(parent, new HashMap<>());
        }

        private Screen(GuiScreen parent, Map<String, Map<String, String>> edits) {
            super(parent, elements(edits), Chunker.ID, false, false, I18n.format("chunker.config.title"));
            this.edits = edits;
        }

        @SuppressWarnings("rawtypes")
        private static List<IConfigElement> elements(Map<String, Map<String, String>> edits) {
            // Forge replaces Property instances on reload, so copy the config metadata before the integrated server can
            // trigger a reload.
            synchronized (ChunkerConfig.class) {
                ChunkerConfig.load(Chunker.instance.configFile());
                List<IConfigElement> elements = new ArrayList<>();
                for (IConfigElement<?> category : ConfigurationManager.getConfigElements(ChunkerConfig.class, true)) {
                    String group = category.getName();
                    List<IConfigElement> fields = new ArrayList<>();
                    for (IConfigElement<?> field : category.getChildElements()) {
                        String key = field.getName();
                        fields.add(
                            new DraftField(
                                field,
                                value -> edits.computeIfAbsent(group, ignored -> new HashMap<>())
                                    .put(key, value)));
                    }
                    elements.add(new DummyCategoryElement<>(group, category.getLanguageKey(), fields));
                }
                return elements;
            }
        }

        @Override
        protected void actionPerformed(GuiButton button) {
            super.actionPerformed(button);
            if (button.id == 2000 && !edits.isEmpty()) {
                ChunkerConfig.save(Chunker.instance.configFile(), edits);
                PanelController.settingsSaved();
            }
        }
    }

    private static class DraftField extends DummyConfigElement<Object> {

        private final Consumer<String> edit;
        private final String prefix;

        private DraftField(IConfigElement<?> field, Consumer<String> edit) {
            super(
                field.getName(),
                field.getDefault(),
                field.getType(),
                field.getLanguageKey(),
                field.getValidValues(),
                field.getValidationPattern(),
                field.getMinValue(),
                field.getMaxValue());
            this.edit = edit;
            value = field.get();
            if (validValues != null && validValues.length > 0) {
                // Forge treats each cycle button entry as a localization key, so prefix values with the field's
                // language key.
                prefix = langKey + ".";
                validValues = Arrays.stream(validValues)
                    .map(id -> prefix + id)
                    .toArray(String[]::new);
                value = prefix + value;
                defaultValue = prefix + defaultValue;
            } else {
                prefix = "";
            }
        }

        @Override
        public void set(Object value) {
            this.value = value;
            edit.accept(
                value.toString()
                    .substring(prefix.length()));
        }

        @Override
        public void setToDefault() {
            set(defaultValue);
        }
    }
}
