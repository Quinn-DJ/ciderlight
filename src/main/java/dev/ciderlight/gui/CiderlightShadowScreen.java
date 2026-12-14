package dev.ciderlight.gui;

import com.mojang.serialization.Codec;
import dev.ciderlight.backend.ShadowSetting;
import dev.ciderlight.backend.ShadowSizeSetting;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The Shadows &amp; AO section of Ciderlight's settings: live shadow resolution, shadow distance, penumbra softness,
 * sun/moon orbital tilt, cloud shadows and ambient-occlusion strength.
 */
public class CiderlightShadowScreen extends CiderlightSettingsBase {
    private static final Component TITLE = Component.translatable("ciderlight.screen.shadows");
    private static final Component SHADOW_SIZE_TOOLTIP = Component.translatable("ciderlight.tooltip.shadow_size");

    public CiderlightShadowScreen(final Screen lastScreen, final Options options) {
        super(lastScreen, options, TITLE);
    }

    @Override
    protected void addContent() {
        this.shaderOptions.clear();
        this.forcedOptions.clear();
        List<OptionInstance<?>> controls = new ArrayList<>();

        OptionInstance<ShadowSizeSetting> shadowSize = new OptionInstance<>(
            "ciderlight.option.shadow_size",
            value -> tooltip(SHADOW_SIZE_TOOLTIP, ShadowSizeSetting.forced() ? forcedNote("shadowSize") : null),
            (caption, value) -> Component.translatable(value.labelKey),
            new OptionInstance.Enum<>(List.of(ShadowSizeSetting.values()), Codec.STRING.xmap(ShadowSizeSetting::valueOf, ShadowSizeSetting::name)),
            ShadowSizeSetting.current(),
            value -> {
                ShadowSizeSetting.choose(value);
                this.changed();
            }
        );
        controls.add(shadowSize);
        this.shaderOptions.add(shadowSize);
        if (ShadowSizeSetting.forced()) {
            this.forcedOptions.add(shadowSize);
        }

        for (ShadowSetting setting : ShadowSetting.values()) {
            OptionInstance<Integer> slider = new OptionInstance<>(
                setting.labelKey,
                value -> tooltip(Component.translatable(setting.descriptionKey), setting.forced() ? forcedNote(setting.key) : null),
                (caption, value) -> switch (setting.unit) {
                    case BLOCKS -> Component.translatable("ciderlight.option.slider_blocks", caption, value);
                    case DEGREES -> value > 0
                        ? Component.translatable("ciderlight.option.slider_signed_degrees", caption, value)
                        : Component.translatable("ciderlight.option.slider_degrees", caption, value);
                    case PERCENT -> Component.translatable("ciderlight.option.slider_value", caption, value);
                },
                new OptionInstance.IntRange(setting.min, setting.max, true),
                setting.current(),
                value -> {
                    setting.choose(value);
                    this.changed();
                }
            );
            controls.add(slider);
            this.shaderOptions.add(slider);
            if (setting.forced()) {
                this.forcedOptions.add(slider);
            }
        }
        this.list.addSmall(controls.toArray(new OptionInstance<?>[0]));
    }
}
