package net.infnetwork.snowball.craftov.client.mixin;

import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read the resource pack's own first-person transform without modifying its baked model. */
@Mixin(ItemStackRenderState.LayerRenderState.class)
public interface HandTransform {
    @Accessor("transform") ItemTransform infClient$transform();
}
