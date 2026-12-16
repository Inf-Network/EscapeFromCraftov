package net.infnetwork.snowball.craftov.client.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import net.infnetwork.snowball.craftov.client.InfClient;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Work on the temporary state after vanilla has picked its layers and before submission. */
@Mixin(ItemInHandRenderer.class)
abstract class HandRendererMixin {
    @Shadow @Final private ItemModelResolver itemModelResolver;

    @Inject(method = "renderItem", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/item/ItemStackRenderState;submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"))
    private void infClient$pose(LivingEntity owner, ItemStack stack, ItemDisplayContext context, PoseStack poses,
                                SubmitNodeCollector collector, int light, CallbackInfo ci, @Local ItemStackRenderState state) {
        if (context.firstPerson()) InfClient.applyHand(owner, stack, context, itemModelResolver, state);
    }
}
