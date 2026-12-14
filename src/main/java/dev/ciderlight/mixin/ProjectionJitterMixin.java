package dev.ciderlight.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import dev.ciderlight.backend.ProjectionJitter;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * TAA's subpixel jitter: the level projection and the first-person 3D hand projection (both drawn into the world
 * target resolved by MetalFX) are offset by the same fraction of a pixel each frame before upload. The 2D GUI uses its
 * own projection buffer after the resolve and stays untouched.
 */
@Mixin(GameRenderer.class)
public class ProjectionJitterMixin {
    @Shadow
    @Final
    private RenderTarget hud3DTarget;

    @Redirect(
        method = "renderLevel",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"
        )
    )
    private GpuBufferSlice ciderlight$jitterLevelProjection(final ProjectionMatrixBuffer buffer, final Matrix4f projection) {
        ProjectionJitter.setHandTarget(this.hud3DTarget);
        return buffer.getBuffer(ProjectionJitter.apply(projection));
    }

    @Redirect(
        method = "render3dHud",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lnet/minecraft/client/renderer/Projection;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"
        )
    )
    private GpuBufferSlice ciderlight$jitterHandProjection(final ProjectionMatrixBuffer buffer, final Projection projection) {
        if (!ProjectionJitter.activeThisFrame()) {
            return buffer.getBuffer(projection);
        }
        return buffer.getBuffer(ProjectionJitter.applyCurrent(projection.getMatrix(new Matrix4f())));
    }
}
