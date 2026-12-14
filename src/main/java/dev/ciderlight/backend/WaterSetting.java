package dev.ciderlight.backend;

import org.jspecify.annotations.Nullable;

/**
 * Live water sliders on the Water screen (CiderlightWaterScreen), in percent (100% is the tuned look). Saved to
 * config/ciderlight.properties under each key; -Dciderlight.KEY overrides it and greys the slider out.
 */
public enum WaterSetting {
    CLARITY("waterClarity", "ciderlight.option.water_clarity", "ciderlight.tooltip.water_clarity", 100, 25, 200),
    REFLECTION("waterReflectionStrength", "ciderlight.option.water_reflection_strength", "ciderlight.tooltip.water_reflection_strength", 100, 0, 200),
    WAVE_STRENGTH("waveStrength", "ciderlight.option.wave_strength", "ciderlight.tooltip.wave_strength", 100, 0, 200),
    WAVE_SPEED("waveSpeed", "ciderlight.option.wave_speed", "ciderlight.tooltip.wave_speed", 100, 0, 200),
    CAUSTICS("waterCaustics", "ciderlight.option.water_caustics", "ciderlight.tooltip.water_caustics", 100, 0, 200),
    FOAM("waterFoam", "ciderlight.option.water_foam", "ciderlight.tooltip.water_foam", 100, 0, 200),
    UNDERWATER_FOG("underwaterFog", "ciderlight.option.underwater_fog", "ciderlight.tooltip.underwater_fog", 100, 25, 200);

    public final String key;
    public final String labelKey;
    public final String descriptionKey;
    public final int defaultValue;
    public final int min;
    public final int max;

    private volatile int running;
    private final boolean forced;

    WaterSetting(final String key, final String labelKey, final String descriptionKey, final int defaultValue,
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
