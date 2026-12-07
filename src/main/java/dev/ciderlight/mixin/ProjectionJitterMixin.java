package dev.ciderlight.mixin;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import dev.ciderlight.backend.ProjectionJitter;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * TAA's subpixel jitter: the level projection is offset by a fraction of a pixel each frame before it is uploaded
 * (ProjectionJitter, -Dciderlight.taa=true). The HUD's projection uses another buffer and stays untouched.
 */
@Mixin(GameRenderer.class)
public class ProjectionJitterMixin {
    @Redirect(
        method = "renderLevel",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"
        )
    )
    private GpuBufferSlice ciderlight$jitterLevelProjection(final ProjectionMatrixBuffer buffer, final Matrix4f projection) {
        return buffer.getBuffer(ProjectionJitter.apply(projection));
    }
}
