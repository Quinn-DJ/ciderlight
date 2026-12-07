package dev.ciderlight.backend;

import com.mojang.logging.LogUtils;
import org.joml.Matrix4f;
import org.slf4j.Logger;

/**
 * Sub-pixel jitter of the level projection for TAA (MetalFX temporal): every frame samples the world at a slightly
 * different offset within the pixel (Halton 2,3), which the scaler accumulates into a higher-resolution image.
 *
 * <p>Off unless -Dciderlight.taa=true. The offset of the frame being recorded is kept here (in render-scale pixels)
 * so the scaler is given the same subpixel coordinate the projection was built with. The HUD has its own projection
 * buffer and is never jittered.</p>
 */
public final class ProjectionJitter {
    private static final Logger LOGGER = LogUtils.getLogger();
    /**
     * One full period of the Halton (2,3) sequence, in pixels relative to the pixel centre: it covers the pixel evenly
     * with no repeated offset, which is what makes the accumulation converge.
     */
    private static final int PERIOD = 16;

    /** Jitter of the frame being recorded, in render-scale pixels. */
    private static float pixelX;
    private static float pixelY;
    /** The world target's render-scale size, from the shader module's last main pass. */
    private static int width;
    private static int height;
    private static int index;
    private static boolean logged;

    private ProjectionJitter() {
    }

    /** Called by the shader module once per main pass, with the render-scale size of the world target. */
    public static void setInputSize(final int w, final int h) {
        width = w;
        height = h;
    }

    /** The jitter the frame was rendered with, in render-scale pixels (MetalFX's jitterOffsetX/Y). */
    public static float pixelX() {
        return pixelX;
    }

    public static float pixelY() {
        return pixelY;
    }

    /** Whether TAA runs: the Temporal AA setting (ShaderToggle), which -Dciderlight.taa overrides. */
    public static boolean enabled() {
        return ShaderToggle.TEMPORAL_AA.enabled();
    }

    /**
     * The level projection with this frame's subpixel offset, or the projection unchanged (jitter off, or no size
     * known yet). Called once per frame, from GameRenderer.renderLevel.
     */
    public static Matrix4f apply(final Matrix4f projection) {
        if (!enabled() || width <= 0 || height <= 0) {
            return projection;
        }
        int n = index++ % PERIOD + 1;
        // [-0.5, 0.5): the pixel is sampled at its centre plus this, and the scaler is told the same value.
        pixelX = radicalInverse(n, 2) - 0.5F;
        pixelY = radicalInverse(n, 3) - 0.5F;
        // NDC units: x grows right in both spaces, y grows up in NDC and down in pixels.
        float ndcX = 2.0F * pixelX / width;
        float ndcY = -2.0F * pixelY / height;
        if (!logged) {
            logged = true;
            LOGGER.info(
                "TAA: jitter enabled, {}/{} of a pixel per frame (Halton 2,3, period {}), first offset ({}, {}) px",
                pixelX, pixelY, PERIOD, pixelX, pixelY
            );
        }
        // Premultiplying by a clip-space translation adds (ndcX, ndcY) * w to the clip position, so the shift survives
        // the perspective divide; changing the projection's own translation entries would not (it would scale with z).
        return new Matrix4f().translate(ndcX, ndcY, 0.0F).mul(projection);
    }

    private static float radicalInverse(int i, final int base) {
        float f = 1.0F;
        float r = 0.0F;
        while (i > 0) {
            f /= base;
            r += f * (i % base);
            i /= base;
        }
        return r;
    }
}
