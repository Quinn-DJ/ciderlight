package dev.ciderlight.gui;

import dev.ciderlight.backend.ShaderReload;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Ciderlight's settings menu (the first of the two levels), opened from the Ciderlight button in Video Settings
 * (VideoSettingsScreenMixin) or the K/O key bindings. It lists one entry per section — Shaders, Lighting, Fog — and
 * each opens its own screen (CiderlightShadersScreen, CiderlightLightingScreen, CiderlightFogScreen). The status line
 * and the Apply/Done footer are shared through CiderlightSettingsBase, so a change made one level down is reported
 * here as well.
 *
 * <p>Everything is saved to config/ciderlight.properties. The menu itself has no options of its own; Done (or Esc)
 * applies anything still staged and returns to Video Settings.</p>
 */
public class CiderlightSettingsScreen extends CiderlightSettingsBase {
    private static final Component TITLE = Component.translatable("ciderlight.settings.title");

    /** The section buttons, disabled while a shader reload runs. */
    private final List<Button> categories = new ArrayList<>();

    public CiderlightSettingsScreen(final @Nullable Screen lastScreen, final Options options) {
        super(lastScreen, options, TITLE);
    }

    @Override
    protected void addContent() {
        this.categories.clear();
        this.category("ciderlight.screen.shaders", "ciderlight.screen.shaders.tooltip",
            () -> new CiderlightShadersScreen(this, this.options));
        this.category("ciderlight.screen.lighting", "ciderlight.screen.lighting.tooltip",
            () -> new CiderlightLightingScreen(this, this.options));
        this.category("ciderlight.screen.fog", "ciderlight.screen.fog.tooltip",
            () -> new CiderlightFogScreen(this, this.options));
    }

    private void category(final String labelKey, final String tooltipKey, final Supplier<Screen> screen) {
        Button button = Button.builder(Component.translatable(labelKey), pressed -> {
            if (this.minecraft != null) {
                this.minecraft.setScreenAndShow(screen.get());
            }
        }).tooltip(Tooltip.create(Component.translatable(tooltipKey))).build();
        this.categories.add(button);
        this.list.addBig(button);
    }

    @Override
    protected void updateControls() {
        super.updateControls();
        boolean idle = !ShaderReload.applying();
        for (Button button : this.categories) {
            button.active = idle;
        }
    }
}
