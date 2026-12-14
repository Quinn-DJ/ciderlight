package dev.ciderlight.backend;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.logging.LogUtils;
import com.mojang.renderpearl.api.textures.GpuTexture;
import dev.cidercore.backend.MetalTexture;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Sub-pixel jitter of the level and first-person hand projections for TAA (MetalFX temporal): every frame samples the
 * world at a slightly different offset within the pixel (Halton 2,3), which the scaler accumulates into a stable,
 * antialiased image.
 *
 * <p>Off unless Temporal AA is on and Ciderlight's shader pipeline is active. The offset of the frame being recorded is
 * kept here (in render-scale pixels) so the scaler is given the same subpixel coordinate the projections were built
 * with. The 2D GUI has its own projection buffer and is never jittered.</p>
 */
public final class ProjectionJitter {
    private static final Logger LOGGER = LogUtils.getLogger();
    /**
     * One full period of the Halton (2,3) sequence, in pixels relative to the pixel centre: it covers the pixel evenly
     * with no repeated offset, which is what makes the accumulation converge.
     */
    private static final int PERIOD = 16;

    /** Jitter of the frame being recorded, and of the previous jittered frame, in render-scale pixels. */
    private static float pixelX;
    private static float pixelY;
    private static float prevPixelX;
    private static float prevPixelY;
    private static float ndcX;
    private static float ndcY;
    private static boolean activeThisFrame;
    /** The world target's render-scale size, from the shader module's last main pass. */
    private static int width;
    private static int height;
    /** The 3D HUD target whose depth buffer marks where the first-person hand was drawn after composite. */
    private static @Nullable RenderTarget handTarget;
    private static int index;
    private static boolean logged;

    private ProjectionJitter() {
    }

    /** Called by the shader module once per main pass, with the render-scale size of the world target. */
    public static void setInputSize(final int w, final int h) {
        width = w;
        height = h;
    }

    public static void setHandTarget(final @Nullable RenderTarget target) {
        handTarget = target;
    }

    /** Native Metal texture handle of the 3D HUD depth buffer when sized to the world target, or 0. */
    public static long handDepthHandle(final int expectedWidth, final int expectedHeight) {
        RenderTarget target = handTarget;
        if (target == null || target.width != expectedWidth || target.height != expectedHeight) {
            return 0L;
        }
        GpuTexture depth = target.getDepthTexture();
        return depth instanceof MetalTexture metal ? metal.handle() : 0L;
    }

    /** The jitter the frame was rendered with, in render-scale pixels (MetalFX's jitterOffsetX/Y). */
    public static float pixelX() {
        return pixelX;
    }

    public static float pixelY() {
        return pixelY;
    }

    /** Frame-to-frame jitter delta (previous minus current, in render-scale pixels) for camera-locked geometry. */
    public static float jitterDeltaX() {
        return prevPixelX - pixelX;
    }

    public static float jitterDeltaY() {
        return prevPixelY - pixelY;
    }

    public static boolean activeThisFrame() {
        return activeThisFrame;
    }

    /** Whether TAA runs: Ciderlight shaders on, Temporal AA enabled, and MetalFX accepted the target formats. */
    public static boolean enabled() {
        return MetalShaders.enabled() && ShaderToggle.TEMPORAL_AA.enabled() && !MetalShaders.taaFailed();
    }

    static void reset() {
        pixelX = 0.0F;
        pixelY = 0.0F;
        prevPixelX = 0.0F;
        prevPixelY = 0.0F;
        ndcX = 0.0F;
        ndcY = 0.0F;
        activeThisFrame = false;
        width = 0;
        height = 0;
        handTarget = null;
    }

    /**
     * The level projection with this frame's subpixel offset, or the projection unchanged (jitter off, or no size
     * known yet). Called once per frame, from GameRenderer.renderLevel.
     */
    public static Matrix4f apply(final Matrix4f projection) {
        if (!enabled() || width <= 0 || height <= 0) {
            activeThisFrame = false;
            pixelX = 0.0F;
            pixelY = 0.0F;
            prevPixelX = 0.0F;
            prevPixelY = 0.0F;
            ndcX = 0.0F;
            ndcY = 0.0F;
            return projection;
        }
        prevPixelX = activeThisFrame ? pixelX : 0.0F;
        prevPixelY = activeThisFrame ? pixelY : 0.0F;
        activeThisFrame = true;
        int n = index++ % PERIOD + 1;
        // [-0.5, 0.5): the pixel is sampled at its centre plus this, and the scaler is told the same value.
        pixelX = radicalInverse(n, 2) - 0.5F;
        pixelY = radicalInverse(n, 3) - 0.5F;
        // Every vertex shader flips clip Y (FLIP_VERTEX_Y / out.position.y = -out.position.y) to keep render targets in
        // GL row order, so pre-flip NDC (+x right, +y up) maps to (+x right, +y down) in the Metal texture itself.
        ndcX = 2.0F * pixelX / width;
        ndcY = 2.0F * pixelY / height;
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

    /** Applies the current frame's subpixel offset to another world-target projection (the first-person hand pass). */
    public static Matrix4f applyCurrent(final Matrix4f projection) {
        return activeThisFrame ? new Matrix4f().translate(ndcX, ndcY, 0.0F).mul(projection) : projection;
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
