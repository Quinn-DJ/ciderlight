package dev.ciderlight.backend;

import java.util.Locale;
import java.util.Set;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.equipment.trim.ArmorTrim;
import net.minecraft.world.item.equipment.trim.TrimMaterial;
import net.minecraft.world.item.equipment.trim.TrimMaterials;
import org.jspecify.annotations.Nullable;

/**
 * Emissive armour trim mode on the Atmosphere &amp; World screen (CiderlightFogScreen): routes glowing trims through
 * Minecraft's entity_translucent_emissive pipeline (marked with ENTITY_GLOW_ALPHA like enderman/spider eyes, so they
 * stay full-bright in shadows and darkness without lighting up the surroundings).
 *
 * <p>Saved to config/ciderlight.properties as "armorTrimGlow"; -Dciderlight.armorTrimGlow overrides it.</p>
 */
public enum ArmorTrimGlowSetting {
    OFF("off", "ciderlight.armor_trim_glow.off"),
    SELECT("select", "ciderlight.armor_trim_glow.select"),
    ALL("all", "ciderlight.armor_trim_glow.all");

    /** Gem, energy, crystal and gold trim materials that glow in SELECT mode (iron, copper and netherite stay matte). */
    private static final Set<ResourceKey<TrimMaterial>> GLOWING_MATERIALS = Set.of(
        TrimMaterials.REDSTONE,
        TrimMaterials.AMETHYST,
        TrimMaterials.DIAMOND,
        TrimMaterials.EMERALD,
        TrimMaterials.GOLD,
        TrimMaterials.LAPIS,
        TrimMaterials.QUARTZ,
        TrimMaterials.RESIN
    );

    private static final @Nullable ArmorTrimGlowSetting FORCED = parse(System.getProperty("ciderlight.armorTrimGlow"));
    private static volatile ArmorTrimGlowSetting running = FORCED != null ? FORCED : load();

    public final String value;
    public final String labelKey;

    ArmorTrimGlowSetting(final String value, final String labelKey) {
        this.value = value;
        this.labelKey = labelKey;
    }

    public static ArmorTrimGlowSetting current() {
        return running;
    }

    public static boolean forced() {
        return FORCED != null;
    }

    public static void choose(final ArmorTrimGlowSetting setting) {
        if (forced() || setting == running) {
            return;
        }
        running = setting;
        CiderlightConfig.set("armorTrimGlow", setting.value);
    }

    /** Whether this trim should render with the self-emissive layer when shaders are active. */
    public static boolean shouldGlow(final ArmorTrim trim) {
        ArmorTrimGlowSetting mode = running;
        if (mode == OFF || !MetalShaders.enabled()) {
            return false;
        }
        if (mode == ALL) {
            return true;
        }
        return trim.material().unwrapKey().map(GLOWING_MATERIALS::contains).orElse(false);
    }

    private static ArmorTrimGlowSetting load() {
        ArmorTrimGlowSetting parsed = parse(CiderlightConfig.saved("armorTrimGlow"));
        return parsed != null ? parsed : SELECT;
    }

    private static @Nullable ArmorTrimGlowSetting parse(final @Nullable String text) {
        if (text == null) {
            return null;
        }
        String clean = text.trim().toLowerCase(Locale.ROOT);
        for (ArmorTrimGlowSetting setting : values()) {
            if (setting.value.equals(clean)) {
                return setting;
            }
        }
        return null;
    }
}
