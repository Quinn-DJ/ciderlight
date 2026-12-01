package dev.ciderlight.gui;

import dev.ciderlight.backend.ShaderReload;
import dev.ciderlight.backend.ShaderSetting;
import dev.ciderlight.backend.ShaderToggle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.jspecify.annotations.Nullable;

/**
 * Shared frame of Ciderlight's two-level settings: the status line above the options, the Apply/Done footer and the
 * hot-apply rules. CiderlightSettingsScreen (the menu) and its section screens (Shaders, Lighting, Fog) extend it, so a
 * change made on any level applies and reports the same way.
 *
 * <p>With hot apply (ShaderReload) the shader switch, the quality and the compiled effects (Waving Plants, Water
 * Reflections, Water Waves) are staged until the Apply button commits them and reloads the pipelines; a line above the
 * options says what is staged and the button shows the progress while the world is hidden. Done (or Esc) applies
 * staged changes first instead of dropping them. Without hot apply (-Dciderlight.hotReload=false) those options keep
 * the old restart-to-apply behaviour, their tooltips say so and the Apply button is not there.</p>
 */
abstract class CiderlightSettingsBase extends OptionsSubScreen {
    private static final Component APPLY = Component.translatable("ciderlight.note.apply").withStyle(ChatFormatting.YELLOW);
    private static final Component RESTART = Component.translatable("ciderlight.note.restart").withStyle(ChatFormatting.RED);

    /** Options that only mean something with shaders on: greyed out while Shaders is Off. */
    protected final List<OptionInstance<?>> shaderOptions = new ArrayList<>();
    /** Options set by a -Dciderlight.* override: always greyed out. */
    protected final Set<OptionInstance<?>> forcedOptions = new HashSet<>();

    private @Nullable StringWidget status;
    private @Nullable Button applyButton;
    private @Nullable Button doneButton;
    /** Whether the last Apply attempt failed, until the player changes something else. */
    private boolean lastApplyFailed;

    protected CiderlightSettingsBase(final Screen lastScreen, final Options options, final Component title) {
        super(lastScreen, options, title);
    }

    /**
     * Adds the shared status line, then this screen's own options. Subclasses add options in {@link #addContent()}.
     */
    @Override
    protected final void addOptions() {
        this.status = new StringWidget(Component.empty(), this.font);
        this.list.addBig(this.status);
        this.addContent();
        this.refreshStatus();
    }

    /** Adds this screen's options, below the shared status line. */
    protected abstract void addContent();

    /**
     * Enables/disables this screen's widgets from the current shader and reload state. The base greys out everything
     * in {@link #shaderOptions} while the shaders are off; screens with their own switches override and extend this.
     */
    protected void updateControls() {
        boolean on = ShaderSetting.current() == ShaderSetting.ON;
        boolean idle = !ShaderReload.applying();
        for (OptionInstance<?> option : this.shaderOptions) {
            AbstractWidget widget = this.list.findOption(option);
            if (widget != null) {
                widget.active = on && idle && !this.forcedOptions.contains(option);
            }
        }
    }

    /** Records a change made on this screen and refreshes the status line. */
    protected final void changed() {
        this.lastApplyFailed = false;
        this.refreshStatus();
    }

    /** Rebuilds the status line and the widget states after a change or while a reload runs. */
    private void refreshStatus() {
        boolean applying = ShaderReload.applying();
        if (this.applyButton != null) {
            this.applyButton.active = ShaderReload.HOT_ENABLED && !applying && ShaderReload.pendingChanges();
            this.applyButton.setMessage(applying ? Component.translatable("ciderlight.button.applying")
                : Component.translatable("ciderlight.button.apply"));
        }
        if (this.doneButton != null) {
            this.doneButton.active = !applying;
        }
        this.updateControls();
        if (this.status != null) {
            this.status.setMessage(this.statusMessage());
        }
    }

    @Override
    protected void addFooter() {
        if (!ShaderReload.HOT_ENABLED) {
            super.addFooter();
            return;
        }
        this.applyButton = Button.builder(Component.translatable("ciderlight.button.apply"), button -> this.apply(null)).width(100).build();
        this.doneButton = Button.builder(CommonComponents.GUI_DONE, button -> this.onClose()).width(100).build();
        LinearLayout row = LinearLayout.horizontal().spacing(8);
        row.addChild(this.applyButton);
        row.addChild(this.doneButton);
        this.layout.addToFooter(row);
        this.refreshStatus();
    }

    /** Applies staged changes, then closes the screen; from Done/Esc, or null after a plain Apply. */
    private void apply(final @Nullable Runnable after) {
        if (ShaderReload.applying()) {
            return;
        }
        this.lastApplyFailed = false;
        ShaderReload.apply(() -> {
            this.refreshStatus();
            if (after != null) {
                after.run();
            }
        }, throwable -> {
            this.lastApplyFailed = true;
            this.refreshStatus();
        });
        this.refreshStatus();
    }

    @Override
    public void onClose() {
        if (ShaderReload.applying()) {
            return; // a reload is in flight: leaving now would drop the player mid-apply
        }
        if (ShaderReload.HOT_ENABLED && ShaderReload.pendingChanges()) {
            this.apply(this::closeToLast);
        } else {
            super.onClose();
        }
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return !ShaderReload.applying();
    }

    @Override
    public void tick() {
        if (ShaderReload.applying()) {
            this.refreshStatus();
        }
    }

    private void closeToLast() {
        super.onClose();
    }

    private Component statusMessage() {
        if (ShaderReload.applying()) {
            int compiled = Math.min(ShaderReload.compiled(), ShaderReload.total());
            int total = ShaderReload.total();
            MutableComponent progress;
            if (total <= 0) {
                progress = Component.translatable("ciderlight.status.applying.generic");
            } else if (ShaderReload.slow()) {
                progress = Component.translatable("ciderlight.status.applying.slow", compiled, total);
            } else {
                progress = Component.translatable("ciderlight.status.applying", compiled, total);
            }
            return progress.withStyle(ChatFormatting.WHITE);
        }
        if (this.lastApplyFailed) {
            return Component.translatable("ciderlight.status.failed").withStyle(ChatFormatting.RED);
        }
        if (ShaderReload.HOT_ENABLED) {
            if (ShaderReload.pendingChanges()) {
                return Component.translatable("ciderlight.status.staged").withStyle(ChatFormatting.YELLOW);
            }
            return Component.translatable("ciderlight.status.applied").withStyle(ChatFormatting.GREEN);
        }
        if (ShaderSetting.restartRequired() || ShaderToggle.anyRestartRequired()) {
            return Component.translatable("ciderlight.status.restart").withStyle(ChatFormatting.RED);
        }
        return Component.translatable("ciderlight.status.matching").withStyle(ChatFormatting.GREEN);
    }

    /** The note under a slider whose option is set by its -D override, or null. */
    protected static Component forcedNote(final String key) {
        return Component.translatable("ciderlight.note.forced", "ciderlight." + key).withStyle(ChatFormatting.YELLOW);
    }

    /** The description, under a note (how a change applies, or the override that fixes it) if there is one. */
    protected static Tooltip tooltip(final Component description, final @Nullable Component note) {
        List<Component> lines = new ArrayList<>();
        if (note != null) {
            lines.add(note);
            lines.add(CommonComponents.EMPTY);
        }
        lines.add(description);
        return Tooltip.create(CommonComponents.joinLines(lines));
    }

    /** The "how this applies" note for a staged setting, or null when it is already running. */
    protected static @Nullable Component applyNote(final boolean changed) {
        if (!changed) {
            return null;
        }
        return ShaderReload.HOT_ENABLED ? APPLY : RESTART;
    }
}
