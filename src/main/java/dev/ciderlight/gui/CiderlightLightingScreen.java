package dev.ciderlight.gui;

import dev.ciderlight.backend.LightSetting;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The Lighting section of Ciderlight's settings (the second level): the brightness and colour sliders (LightSetting),
 * in percent with 100% the tuned look. They are live: MetalShaders reads the current value every frame, so they apply
 * without the Apply button and are saved to config/ciderlight.properties immediately.
 *
 * <p>The sliders are greyed out while the shaders are off (CiderlightSettingsBase.shaderOptions) and when their
 * -Dciderlight.KEY override is set.</p>
 */
public class CiderlightLightingScreen extends CiderlightSettingsBase {
    private static final Component TITLE = Component.translatable("ciderlight.screen.lighting");

    public CiderlightLightingScreen(final Screen lastScreen, final Options options) {
        super(lastScreen, options, TITLE);
    }

    @Override
    protected void addContent() {
        this.shaderOptions.clear();
        this.forcedOptions.clear();
        List<OptionInstance<?>> sliders = new ArrayList<>();
        for (LightSetting setting : LightSetting.values()) {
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
