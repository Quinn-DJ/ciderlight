package dev.ciderlight.backend;

import org.jspecify.annotations.Nullable;

/**
 * Live atmosphere, foliage and material sliders on the Atmosphere &amp; World screen (CiderlightFogScreen), in percent
 * (100% is the tuned look). Saved to config/ciderlight.properties under each key; -Dciderlight.KEY overrides it and
 * greys the slider out.
 */
public enum WorldSetting {
    AERIAL_PERSPECTIVE("aerialPerspective", "ciderlight.option.aerial_perspective", "ciderlight.tooltip.aerial_perspective", 100, 0, 200),
    WAVING_STRENGTH("wavingStrength", "ciderlight.option.waving_strength", "ciderlight.tooltip.waving_strength", 100, 0, 200),
    WAVING_SPEED("wavingSpeed", "ciderlight.option.waving_speed", "ciderlight.tooltip.waving_speed", 100, 0, 200),
    MATERIAL_GLINT("materialGlint", "ciderlight.option.material_glint", "ciderlight.tooltip.material_glint", 100, 0, 200),
    EMISSIVE_STRENGTH("emissiveStrength", "ciderlight.option.emissive_strength", "ciderlight.tooltip.emissive_strength", 100, 0, 200),
    GOLDEN_HOUR("goldenHour", "ciderlight.option.golden_hour", "ciderlight.tooltip.golden_hour", 100, 0, 200);

    public final String key;
    public final String labelKey;
    public final String descriptionKey;
    public final int defaultValue;
    public final int min;
    public final int max;

    private volatile int running;
    private final boolean forced;

    WorldSetting(final String key, final String labelKey, final String descriptionKey, final int defaultValue,
                 final int min, final int max) {
        this.key = key;
        this.labelKey = labelKey;
        this.descriptionKey = descriptionKey;
        this.defaultValue = defaultValue;
        this.min = min;
        this.max = max;
        Integer forcedValue = parse(System.getProperty("ciderlight." + key));
        this.forced = forcedValue != null;
        this.running = Math.clamp(forcedValue != null ? forcedValue : saved(key, defaultValue), min, max);
    }

    public int current() {
        return this.running;
    }

    public float scale() {
        return this.running / 100.0F;
    }

    public boolean forced() {
        return this.forced;
    }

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
        Integer value = parse(CiderlightConfig.saved(key));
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
