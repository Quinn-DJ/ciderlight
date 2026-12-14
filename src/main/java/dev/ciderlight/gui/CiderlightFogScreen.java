package dev.ciderlight.gui;

import com.mojang.serialization.Codec;
import dev.ciderlight.backend.ArmorTrimGlowSetting;
import dev.ciderlight.backend.FogSetting;
import dev.ciderlight.backend.WorldSetting;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The Atmosphere &amp; World section of Ciderlight's settings: volumetric fog sliders (FogSetting) alongside aerial
 * perspective, foliage wind amplitude/speed, material glint, emissive brightness and golden-hour warmth (WorldSetting).
 */
public class CiderlightFogScreen extends CiderlightSettingsBase {
    private static final Component TITLE = Component.translatable("ciderlight.screen.fog");
    private static final Component ARMOR_TRIM_GLOW_TOOLTIP = Component.translatable("ciderlight.tooltip.armor_trim_glow");

    public CiderlightFogScreen(final Screen lastScreen, final Options options) {
        super(lastScreen, options, TITLE);
    }

    @Override
    protected void addContent() {
        this.shaderOptions.clear();
        this.forcedOptions.clear();
        List<OptionInstance<?>> sliders = new ArrayList<>();
        for (FogSetting setting : FogSetting.values()) {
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
        for (WorldSetting setting : WorldSetting.values()) {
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
        OptionInstance<ArmorTrimGlowSetting> armorTrimGlow = new OptionInstance<>(
            "ciderlight.option.armor_trim_glow",
            value -> tooltip(ARMOR_TRIM_GLOW_TOOLTIP, ArmorTrimGlowSetting.forced() ? forcedNote("armorTrimGlow") : null),
            (caption, value) -> Component.translatable(value.labelKey),
            new OptionInstance.Enum<>(List.of(ArmorTrimGlowSetting.values()), Codec.STRING.xmap(ArmorTrimGlowSetting::valueOf, ArmorTrimGlowSetting::name)),
            ArmorTrimGlowSetting.current(),
            value -> {
                ArmorTrimGlowSetting.choose(value);
                this.changed();
            }
        );
        sliders.add(armorTrimGlow);
        this.shaderOptions.add(armorTrimGlow);
        if (ArmorTrimGlowSetting.forced()) {
            this.forcedOptions.add(armorTrimGlow);
        }
        this.list.addSmall(sliders.toArray(new OptionInstance<?>[0]));
    }
}
