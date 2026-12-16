package camera.probe;

import camera.record.FocusFrame;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Intermediary 1.21.11. RenderTrace already writes F for the first (world) projection. */
@Mixin(targets = "net.minecraft.class_757", remap = false)
abstract class FocusTrace {
    @Inject(method = "method_3188", at = @At("RETURN"))
    private void focus$end(CallbackInfo ci) { FocusFrame.end(); }
}

@Mixin(targets = "net.minecraft.class_759", remap = false)
abstract class MainHandTrace {
    // renderArmWithItem is the first-person path. Hand identity survives left-handed settings.
    @Inject(method = "method_3228", at = @At("HEAD"))
    private void focus$hand(@Coerce Object player, float partial, float pitch, @Coerce Object hand,
                            float swing, @Coerce Object stack, float equip, @Coerce Object pose,
                            @Coerce Object collector, int light, CallbackInfo ci) {
        FocusFrame.main = ((Enum<?>) hand).name().equals("MAIN_HAND");
    }

    @Inject(method = "method_3228", at = @At("RETURN"))
    private void focus$leave(CallbackInfo ci) { FocusFrame.main = false; }
}

@Mixin(targets = "net.minecraft.class_10444$class_10446", remap = false)
abstract class LayerTrace {
    // LayerRenderState.submit runs inside ItemStackRenderState.submit, after any renderItem edits.
    @Inject(method = "method_65614", at = @At("HEAD"))
    private void focus$layer(CallbackInfo ci) { FocusFrame.enterLayer(); }

    @Inject(method = "method_65614", at = @At("RETURN"))
    private void focus$leave(CallbackInfo ci) { FocusFrame.base = false; }
}

@Mixin(targets = "net.minecraft.class_804", remap = false)
abstract class AppliedTransformTrace {
    // ItemTransform.apply has three Pose.translate calls: identity, model translation, centering.
    // Read the actual signed argument, even if the client restores the transform after submit.
    @ModifyArg(method = "method_23075", index = 0, at = @At(value = "INVOKE", ordinal = 1,
            target = "Lnet/minecraft/class_4587$class_4665;method_67796(FFF)Lorg/joml/Matrix4f;"))
    private float focus$translate(float x) {
        FocusFrame.translation(x);
        return x;
    }
}
