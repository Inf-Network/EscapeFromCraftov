package net.infnetwork.snowball.craftov.client.mixin;

import net.minecraft.client.renderer.item.ItemStackRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Inspect only layers populated for the current draw call. */
@Mixin(ItemStackRenderState.class)
public interface HandLayers {
    @Accessor("activeLayerCount") int infClient$count();
    @Accessor("layers") ItemStackRenderState.LayerRenderState[] infClient$layers();
}
