package camera.probe;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Intermediary 1.21.11 names. Both observers return their inputs unchanged. */
@Mixin(targets = "net.minecraft.class_757", remap = false)
abstract class RenderTrace {
    @ModifyExpressionValue(method = "method_3199()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/class_742;method_3118(ZF)F"))
    private float camera$target(float value) {
        camera.record.Samples.write('T', value);
        return value;
    }

    // First getFov in renderLevel is the world projection. Skip the hand and other callers.
    @ModifyExpressionValue(method = "method_3188", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/class_757;method_3196(Lnet/minecraft/class_4184;FZ)F"))
    private float camera$world(float value) {
        camera.record.Samples.write('F', value);
        return value;
    }
}

@Mixin(targets = "net.minecraft.class_634", remap = false)
abstract class AbilityTrace {
    @Inject(method = "method_11154(Lnet/minecraft/class_2696;)V", at = @At("RETURN"))
    private void camera$applied(@Coerce Object packet, CallbackInfo info) throws ReflectiveOperationException {
        camera.record.Samples.write('A', (float) packet.getClass().getMethod("method_11691").invoke(packet));
    }
}
