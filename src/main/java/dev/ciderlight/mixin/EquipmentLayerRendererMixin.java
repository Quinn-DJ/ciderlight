package dev.ciderlight.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.ciderlight.backend.ArmorTrimGlowSetting;
import java.util.function.Function;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.pipeline.variant.EntityRenderPipelineVariant;
import net.minecraft.client.renderer.rendertype.LayeringTransform;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Util;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.equipment.EquipmentAsset;
import net.minecraft.world.item.equipment.trim.ArmorTrim;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Routes glowing armour trims through Minecraft's entity_translucent_emissive pipeline with the same
 * VIEW_OFFSET_Z_LAYERING as vanilla trims (preventing z-fighting with the armour base). MetalShaders already marks
 * entity_translucent_emissive draws with ENTITY_GLOW_ALPHA (like enderman/spider eyes), so glowing trims stay bright
 * in shadows and darkness without illuminating the surroundings.
 */
@Mixin(EquipmentLayerRenderer.class)
public class EquipmentLayerRendererMixin {
    @Unique
    private static final Function<Identifier, RenderType> CIDERLIGHT$EMISSIVE_ARMOR_TRIM = Util.memoize(texture -> {
        RenderSetup setup = RenderSetup.nonOitBuilder(
            RenderPipelines.entity(new RenderPipelines.EntityParameters(EntityRenderPipelineVariant.TRANSLUCENT_EMISSIVE, null))
        )
            .withTexture("Sampler0", texture)
            .useLightmap()
            .useOverlay()
            .setLayeringTransform(LayeringTransform.VIEW_OFFSET_Z_LAYERING)
            .affectsCrumbling()
            .createRenderSetup();
        return RenderTypeInvoker.ciderlight$create("ciderlight_emissive_armor_trim", setup);
    });

    @Unique
    private @Nullable ArmorTrim ciderlight$currentTrim;

    @Inject(
        method = "renderLayers(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/world/item/ItemStack;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;II)I",
        at = @At("HEAD")
    )
    private <S> void ciderlight$captureTrim(
        final EquipmentClientInfo.LayerType layerType, final ResourceKey<EquipmentAsset> assetKey, final Model<? super S> model,
        final S state, final ItemStack itemStack, final PoseStack poseStack, final SubmitNodeCollector collector,
        final int packedLight, final @Nullable Identifier textureOverride, final int outlineColor, final int order,
        final CallbackInfoReturnable<Integer> cir
    ) {
        this.ciderlight$currentTrim = itemStack.get(DataComponents.TRIM);
    }

    @Inject(
        method = "renderLayers(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/world/item/ItemStack;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;II)I",
        at = @At("RETURN")
    )
    private <S> void ciderlight$clearTrim(
        final EquipmentClientInfo.LayerType layerType, final ResourceKey<EquipmentAsset> assetKey, final Model<? super S> model,
        final S state, final ItemStack itemStack, final PoseStack poseStack, final SubmitNodeCollector collector,
        final int packedLight, final @Nullable Identifier textureOverride, final int outlineColor, final int order,
        final CallbackInfoReturnable<Integer> cir
    ) {
        this.ciderlight$currentTrim = null;
    }

    @Redirect(
        method = "renderLayers(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/world/item/ItemStack;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;II)I",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/rendertype/RenderTypes;armorTrim(Lnet/minecraft/resources/Identifier;Z)Lnet/minecraft/client/renderer/rendertype/RenderType;"
        )
    )
    private RenderType ciderlight$emissiveArmorTrim(final Identifier texture, final boolean decal) {
        ArmorTrim trim = this.ciderlight$currentTrim;
        if (trim != null && ArmorTrimGlowSetting.shouldGlow(trim)) {
            return CIDERLIGHT$EMISSIVE_ARMOR_TRIM.apply(texture);
        }
        return RenderTypes.armorTrim(texture, decal);
    }
}
