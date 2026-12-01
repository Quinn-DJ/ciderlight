package dev.ciderlight.gui;

import com.mojang.serialization.Codec;
import dev.ciderlight.backend.RenderScaleSetting;
import dev.ciderlight.backend.ShaderQuality;
import dev.ciderlight.backend.ShaderReload;
import dev.ciderlight.backend.ShaderSetting;
import dev.ciderlight.backend.ShaderToggle;
import java.util.List;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * The Shaders section of Ciderlight's settings (the second level): the shaders on/off switch, their quality, the
 * effects that can be turned off one by one (ShaderToggle) and the world's render scale. The switch and the quality are
 * separate, so turning the shaders off keeps the Low/High choice (and the toggle keybind, CiderlightKeybinds, relies
 * on that). Everything here is saved to config/ciderlight.properties.
 *
 * <p>With hot apply (ShaderReload) the shader switch, the quality and the compiled effects (Waving Plants, Water
 * Reflections, Water Waves) are staged until the Apply button commits them and reloads the pipelines. The status line
 * and footer come from CiderlightSettingsBase.</p>
 */
public class CiderlightShadersScreen extends CiderlightSettingsBase {
    private static final Component TITLE = Component.translatable("ciderlight.screen.shaders");
    private static final Component SHADERS_TOOLTIP = Component.translatable("ciderlight.tooltip.shaders");
    private static final Component QUALITY_TOOLTIP = Component.translatable("ciderlight.tooltip.quality");
    private static final Component RENDER_SCALE_TOOLTIP = Component.translatable("ciderlight.tooltip.render_scale");

    private @Nullable OptionInstance<ShaderSetting> shadersOption;
    private @Nullable OptionInstance<ShaderQuality> qualityOption;

    public CiderlightShadersScreen(final Screen lastScreen, final Options options) {
        super(lastScreen, options, TITLE);
    }

    @Override
    protected void addContent() {
        this.shaderOptions.clear();
        this.forcedOptions.clear();
        OptionInstance<ShaderSetting> shaders = new OptionInstance<>(
            "ciderlight.option.shaders",
            value -> tooltip(SHADERS_TOOLTIP, shadersNote(value)),
            (caption, value) -> Component.translatable(value.labelKey),
            new OptionInstance.Enum<>(List.of(ShaderSetting.values()), Codec.STRING.xmap(ShaderSetting::valueOf, ShaderSetting::name)),
            ShaderSetting.current(),
            value -> {
                ShaderSetting.choose(value);
                this.changed();
            }
        );
        this.shadersOption = shaders;
        this.list.addBig(shaders);

        OptionInstance<ShaderQuality> quality = new OptionInstance<>(
            "ciderlight.option.quality",
            value -> tooltip(QUALITY_TOOLTIP, qualityNote(value)),
            (caption, value) -> Component.translatable(value.labelKey),
            new OptionInstance.Enum<>(List.of(ShaderQuality.values()), Codec.STRING.xmap(ShaderQuality::valueOf, ShaderQuality::name)),
            ShaderQuality.current(),
            value -> {
                ShaderQuality.choose(value);
                this.changed();
            }
        );
        this.qualityOption = quality;
        this.list.addBig(quality);

        for (ShaderToggle toggle : ShaderToggle.values()) {
            Component description = Component.translatable(toggle.descriptionKey);
            OptionInstance<Boolean> option = OptionInstance.createBoolean(
                toggle.labelKey, value -> tooltip(description, toggleNote(toggle, value)), toggle.current(), value -> {
                    toggle.choose(value);
                    this.changed();
                }
            );
            this.shaderOptions.add(option);
            if (toggle.forced()) {
                this.forcedOptions.add(option);
            }
        }
        OptionInstance<RenderScaleSetting> renderScale = new OptionInstance<>(
            "ciderlight.option.render_scale",
            value -> tooltip(RENDER_SCALE_TOOLTIP, RenderScaleSetting.forced() ? forcedNote("renderScale") : null),
            (caption, value) -> Component.translatable(value.labelKey),
            new OptionInstance.Enum<>(List.of(RenderScaleSetting.values()), Codec.STRING.xmap(RenderScaleSetting::valueOf, RenderScaleSetting::name)),
            RenderScaleSetting.current(),
            RenderScaleSetting::choose
        );
        this.shaderOptions.add(renderScale);
        if (RenderScaleSetting.forced()) {
            this.forcedOptions.add(renderScale);
        }
        this.list.addSmall(this.shaderOptions.toArray(new OptionInstance<?>[0]));
    }

    @Override
    protected void updateControls() {
        super.updateControls();
        boolean on = ShaderSetting.current() == ShaderSetting.ON;
        boolean idle = !ShaderReload.applying();
        if (this.shadersOption != null) {
            AbstractWidget widget = this.list.findOption(this.shadersOption);
            if (widget != null) {
                widget.active = !ShaderSetting.forced() && idle;
            }
        }
        if (this.qualityOption != null) {
            AbstractWidget widget = this.list.findOption(this.qualityOption);
            if (widget != null) {
                widget.active = on && idle && !ShaderQuality.forced();
            }
        }
    }

    private @Nullable Component shadersNote(final ShaderSetting value) {
        if (ShaderSetting.forced()) {
            return forcedNote("shaders");
        }
        return applyNote(value != ShaderSetting.running());
    }

    private @Nullable Component qualityNote(final ShaderQuality value) {
        if (ShaderQuality.forced()) {
            return forcedNote("quality");
        }
        return applyNote(value != ShaderQuality.running());
    }

    private @Nullable Component toggleNote(final ShaderToggle toggle, final boolean value) {
        if (toggle.forced()) {
            return forcedNote(toggle.key);
        }
        if (toggle.live) {
            return null;
        }
        return applyNote(value != toggle.enabled());
    }

}
