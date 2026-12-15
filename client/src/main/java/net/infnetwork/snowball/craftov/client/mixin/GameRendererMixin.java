package net.infnetwork.snowball.craftov.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.infnetwork.snowball.craftov.client.InfClient;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Ease only the world camera's dynamic multiplier, not the hand, base FOV or underwater effect. */
@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
    // Observe the post-accessibility target before vanilla applies its tick filter. Leave the
    // original value intact so the native camera is always ready on an immediate handoff.
    @ModifyExpressionValue(method = "tickFov", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/AbstractClientPlayer;getFieldOfViewModifier(ZF)F"))
    private float infClient$sampleFov(float target) {
        InfClient.sampleFovModifier(target);
        return target;
    }

    @ModifyExpressionValue(method = "getFov", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/util/Mth;lerp(FFF)F", ordinal = 0))
    private float infClient$smoothFov(float original) {
        return InfClient.smoothFovModifier(original);
    }
}
