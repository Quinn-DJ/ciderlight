package dev.ciderlight.gui;

import dev.ciderlight.backend.WaterSetting;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The Water section of Ciderlight's settings: live sliders for water clarity, reflection strength, wave amplitude and
 * speed, underwater caustics, shoreline foam and underwater fog density.
 */
public class CiderlightWaterScreen extends CiderlightSettingsBase {
    private static final Component TITLE = Component.translatable("ciderlight.screen.water");

    public CiderlightWaterScreen(final Screen lastScreen, final Options options) {
        super(lastScreen, options, TITLE);
    }

    @Override
    protected void addContent() {
        this.shaderOptions.clear();
        this.forcedOptions.clear();
        List<OptionInstance<?>> sliders = new ArrayList<>();
        for (WaterSetting setting : WaterSetting.values()) {
            OptionInstance<Integer> slider = new OptionInstance<>(
                setting.labelKey,
                value -> tooltip(Component.translatable(setting.descriptionKey), setting.forced() ? forcedNote(setting.key) : null),
                (caption, value) -> Component.translatable("ciderlight.option.slider_value", caption, value),
                new OptionInstance.IntRange(setting.min, setting.max, true),
                setting.current(),
                value -> {
                    setting.choose(value);
                    this.changed();
                }
            );
            sliders.add(slider);
            this.shaderOptions.add(slider);
            if (setting.forced()) {
                this.forcedOptions.add(slider);
            }
        }
        this.list.addSmall(sliders.toArray(new OptionInstance<?>[0]));
    }
}
