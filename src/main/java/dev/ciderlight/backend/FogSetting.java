package dev.ciderlight.backend;

import org.jspecify.annotations.Nullable;

/**
 * The volumetric fog sliders on the Fog screen (CiderlightFogScreen) of Ciderlight's settings, in percent (100% is
 * the tuned look). They are live: MetalShaders reads the current value every frame into FrameData.fogTuning, and the
 * shaders apply it while the air is marched (atmosphere.metal) and composed (composite.metal), so moving a slider
 * changes the picture immediately without rebuilding any pipeline.
 *
 * <p>Saved to config/ciderlight.properties under its key; -Dciderlight.KEY=<percent> overrides it and greys the
 * slider out. The keys are new, so a config written by an older Ciderlight simply uses the defaults.</p>
 */
public enum FogSetting {
    /** How thick the air is: scales all three mist layers (and, with them, every shadowed light shaft). */
    DENSITY("fogDensity", "ciderlight.option.fog_density", "ciderlight.tooltip.fog_density", 100, 0, 200),
    /** How far the fog and its shafts reach, as a share of the render-distance-limited range. */
    REACH("fogReach", "ciderlight.option.fog_reach", "ciderlight.tooltip.fog_reach", 100, 25, 200),
    /** How brightly the sun and moon scatter in the air; 0% keeps only the sky's ambient fill. */
    SHAFTS("fogShafts", "ciderlight.option.fog_shafts", "ciderlight.tooltip.fog_shafts", 100, 0, 200),
    /** How high the mist climbs: scales the 22/72/210-block falloff of the ground mist, veil and haze layers. */
    HEIGHT("fogHeight", "ciderlight.option.fog_height", "ciderlight.tooltip.fog_height", 100, 25, 200);

    /** The property key, both in ciderlight.properties and as -Dciderlight.KEY. */
    public final String key;
    /** Translation key of the slider's label. */
    public final String labelKey;
    /** Translation key of the slider's tooltip. */
    public final String descriptionKey;
    public final int min;
    public final int max;
    public final int defaultValue;

    /** What this session runs with, in percent. */
    private volatile int running;
    /** Set by -Dciderlight.KEY, which wins over the settings page. */
    private final boolean forced;

    FogSetting(final String key, final String labelKey, final String descriptionKey, final int defaultValue,
               final int min, final int max) {
        this.key = key;
        this.labelKey = labelKey;
        this.descriptionKey = descriptionKey;
        this.min = min;
        this.max = max;
        this.defaultValue = defaultValue;
        Integer forcedValue = parse(System.getProperty("ciderlight." + key));
        this.forced = forcedValue != null;
        this.running = Math.clamp(forcedValue != null ? forcedValue : saved(key, defaultValue), min, max);
    }

    /** What the setting runs with, in percent. */
    public int current() {
        return this.running;
    }

    /** What the shaders use: 1.0 is the tuned look. */
    public float scale() {
        return this.running / 100.0F;
    }

    /** Whether -Dciderlight.KEY sets it, so a choice here changes nothing until that is removed. */
    public boolean forced() {
        return this.forced;
    }

    /**
     * Applies and saves a new value. Live: the next frame already uses it, so there is no staging or Apply button.
     */
    public void choose(final int percent) {
        if (this.forced) {
            return;
        }
        int value = Math.clamp(percent, this.min, this.max);
        if (value != this.running) {
            this.running = value;
            CiderlightConfig.set(this.key, Integer.toString(value));
        }
    }

    private static int saved(final String key, final int defaultValue) {
        String saved = CiderlightConfig.saved(key);
        Integer value = parse(saved);
        return value != null ? value : defaultValue;
    }

    private static @Nullable Integer parse(final @Nullable String text) {
        if (text == null) {
            return null;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
