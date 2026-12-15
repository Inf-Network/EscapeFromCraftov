package net.infnetwork.snowball.craftov.client.mixin;

import net.infnetwork.snowball.craftov.client.CrateReveal;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Each new page gets its own screen, even when a numeric window ID is reused. */
@Mixin(AbstractContainerScreen.class)
abstract class CrateScreenMixin implements CrateReveal.Window {
    @Unique private @Nullable CrateReveal infClient$reveal;

    @Override public CrateReveal infClient$reveals(int size, long generation) {
        if (infClient$reveal == null) infClient$reveal = new CrateReveal(size, generation);
        return infClient$reveal;
    }

    // Draw above oversized quality tiles, still inside the slot transform and below tooltips.
    @Inject(method = "renderSlots", at = @At("TAIL"))
    private void infClient$drawReveals(GuiGraphics graphics, int mouseX, int mouseY, CallbackInfo ci) {
        if (infClient$reveal != null) infClient$reveal.draw((AbstractContainerScreen<?>) (Object) this, graphics);
    }

    @Inject(method = "removed", at = @At("HEAD"))
    private void infClient$forgetReveals(CallbackInfo ci) {
        infClient$reveal = null;
    }
}
