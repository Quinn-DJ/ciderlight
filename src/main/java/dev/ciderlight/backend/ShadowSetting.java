package dev.ciderlight.backend;

import org.jspecify.annotations.Nullable;

/**
 * Live sliders on the Shadows &amp; AO screen (CiderlightShadowScreen): near shadow reach, penumbra softness, sun/moon
 * orbital tilt, cloud shadow strength and ambient-occlusion strength. Saved to config/ciderlight.properties under each
 * key; -Dciderlight.KEY overrides it and greys the slider out.
 */
public enum ShadowSetting {
    DISTANCE("shadowDistance", "ciderlight.option.shadow_distance", "ciderlight.tooltip.shadow_distance", 112, 64, 224, Unit.BLOCKS),
    SOFTNESS("shadowSoftness", "ciderlight.option.shadow_softness", "ciderlight.tooltip.shadow_softness", 100, 0, 200, Unit.PERCENT),
    SUN_ANGLE("sunPathRotation", "ciderlight.option.sun_angle", "ciderlight.tooltip.sun_angle", 0, -45, 45, Unit.DEGREES),
    CLOUD_SHADOWS("cloudShadows", "ciderlight.option.cloud_shadows", "ciderlight.tooltip.cloud_shadows", 100, 0, 200, Unit.PERCENT),
    AO_STRENGTH("aoStrength", "ciderlight.option.ao_strength", "ciderlight.tooltip.ao_strength", 100, 0, 200, Unit.PERCENT);

    public enum Unit {
        PERCENT,
        BLOCKS,
        DEGREES
    }

    public final String key;
    public final String labelKey;
    public final String descriptionKey;
    public final int defaultValue;
    public final int min;
    public final int max;
    public final Unit unit;

    private volatile int running;
    private final boolean forced;

    ShadowSetting(final String key, final String labelKey, final String descriptionKey, final int defaultValue,
                  final int min, final int max, final Unit unit) {
        this.key = key;
        this.labelKey = labelKey;
        this.descriptionKey = descriptionKey;
        this.defaultValue = defaultValue;
        this.min = min;
        this.max = max;
        this.unit = unit;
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

    public void choose(final int value) {
        if (this.forced) {
            return;
        }
        int clamped = Math.clamp(value, this.min, this.max);
        if (clamped != this.running) {
            this.running = clamped;
            CiderlightConfig.set(this.key, Integer.toString(clamped));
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
            return Math.round(Float.parseFloat(text.trim()));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
