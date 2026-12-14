package dev.ciderlight.backend;

import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * The near shadow-map resolution on the Shadows &amp; AO screen (CiderlightShadowScreen), or Auto (the quality preset's
 * own size: 2048 on Low, 4096 on High). Applies live by rebuilding the shadow textures on the next frame.
 * Saved to config/ciderlight.properties as "shadowSize"; -Dciderlight.shadowSize overrides it.
 */
public enum ShadowSizeSetting {
    AUTO(0, "ciderlight.shadow_size.auto"),
    S1024(1024, "ciderlight.shadow_size.1024"),
    S2048(2048, "ciderlight.shadow_size.2048"),
    S3072(3072, "ciderlight.shadow_size.3072"),
    S4096(4096, "ciderlight.shadow_size.4096");

    private static final ShadowSizeSetting SAVED = load();
    private static final @Nullable Integer FORCED = parse(System.getProperty("ciderlight.shadowSize"));
    private static volatile ShadowSizeSetting running = SAVED;

    public final int size;
    public final String labelKey;

    ShadowSizeSetting(final int size, final String labelKey) {
        this.size = size;
        this.labelKey = labelKey;
    }

    public static ShadowSizeSetting current() {
        return running;
    }

    public static boolean forced() {
        return FORCED != null;
    }

    /** Resolution in texels for the near shadow map: -D override, player choice, or the quality preset's own. */
    static int effective(final int autoSize) {
        if (FORCED != null) {
            return FORCED;
        }
        return running.size == 0 ? autoSize : running.size;
    }

    public static void choose(final ShadowSizeSetting setting) {
        if (forced() || setting == running) {
            return;
        }
        running = setting;
        CiderlightConfig.set("shadowSize", setting == AUTO ? "auto" : Integer.toString(setting.size));
    }

    private static ShadowSizeSetting load() {
        String saved = CiderlightConfig.saved("shadowSize");
        if (saved == null || saved.trim().toLowerCase(Locale.ROOT).equals("auto")) {
            return AUTO;
        }
        Integer parsed = parse(saved);
        if (parsed != null) {
            for (ShadowSizeSetting setting : values()) {
                if (setting != AUTO && setting.size == parsed) {
                    return setting;
                }
            }
        }
        return AUTO;
    }

    private static @Nullable Integer parse(final @Nullable String text) {
        if (text == null) {
            return null;
        }
        try {
            return Math.clamp(Integer.parseInt(text.trim()), 512, 8192);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
