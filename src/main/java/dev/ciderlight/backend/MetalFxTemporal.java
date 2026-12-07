package dev.ciderlight.backend;

import dev.cidercore.api.MetalDeviceApi;
import dev.cidercore.backend.MetalNative;

/**
 * A MetalFX temporal scaler: it resolves the frame against its own history and stretches the render-scale world over
 * the window target in one pass, which is both the antialiasing and the upscale (-Dciderlight.taa=true).
 *
 * <p>The scaler is rebuilt when the sizes change (window resize, render scale) and reset on the first frame after
 * that, so no history from the old dimensions survives.</p>
 */
final class MetalFxTemporal implements AutoCloseable {
    private final MetalDeviceApi device;
    private final int colorFormat;
    private final int depthFormat;
    private final int reactiveFormat;

    private long scaler;
    private int inWidth;
    private int inHeight;
    private int outWidth;
    private int outHeight;
    /** The next encode must discard history (the scaler was just (re)built). */
    private boolean reset;

    MetalFxTemporal(final MetalDeviceApi device, final int colorFormat, final int depthFormat, final int reactiveFormat) {
        this.device = device;
        this.colorFormat = colorFormat;
        this.depthFormat = depthFormat;
        this.reactiveFormat = reactiveFormat;
    }

    /**
     * The scaler for these sizes, or false when MetalFX will not take them. Motion vectors are rendered with this
     * frame's jitter in them, which the scaler is told to take back out (jitteredMotionVectorsEnabled).
     */
    boolean ensure(final int inW, final int inH, final int outW, final int outH) {
        if (this.scaler != 0L && inW == this.inWidth && inH == this.inHeight && outW == this.outWidth && outH == this.outHeight) {
            return true;
        }
        this.close();
        this.scaler = MetalNative.fxTemporalCreate(
            this.device.context(), inW, inH, outW, outH, this.colorFormat, this.depthFormat, this.colorFormat, true, this.reactiveFormat
        );
        this.inWidth = inW;
        this.inHeight = inH;
        this.outWidth = outW;
        this.outHeight = outH;
        this.reset = this.scaler != 0L;
        return this.scaler != 0L;
    }

    /** Resolves this frame into `output` (color and depth at render scale, motion in pixels, jitter in pixels). */
    void encode(
        final long frame, final long color, final long depth, final long motion, final long output, final long reactive,
        final float jitterX, final float jitterY
    ) {
        MetalNative.fxTemporalEncode(frame, this.scaler, color, depth, motion, output, reactive, jitterX, jitterY, this.reset);
        this.reset = false;
    }

    /** Drops the scaler's history on the next encode (world change, camera cut). */
    void resetHistory() {
        this.reset = true;
    }

    @Override
    public void close() {
        if (this.scaler != 0L) {
            MetalNative.release(this.scaler);
            this.scaler = 0L;
        }
    }
}
