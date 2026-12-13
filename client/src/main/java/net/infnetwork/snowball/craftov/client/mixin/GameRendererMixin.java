package net.infnetwork.snowball.craftov.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.infnetwork.snowball.craftov.client.InfClient;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Ease only the world camera's dynamic multiplier, not the hand, base FOV or underwater effect. */
@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
    @ModifyExpressionValue(method = "getFov", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/util/Mth;lerp(FFF)F", ordinal = 0))
    private float infClient$smoothFov(float original) {
        return InfClient.smoothFovModifier(original);
    }
}
