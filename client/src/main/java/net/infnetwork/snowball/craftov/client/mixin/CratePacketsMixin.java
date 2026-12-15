package net.infnetwork.snowball.craftov.client.mixin;

import net.infnetwork.snowball.craftov.client.CrateReveal;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Only observe authoritative changes after vanilla has applied them on the client thread. */
@Mixin(ClientPacketListener.class)
abstract class CratePacketsMixin {
    @Inject(method = "handleContainerSetSlot", at = @At("TAIL"))
    private void infClient$slot(ClientboundContainerSetSlotPacket packet, CallbackInfo ci) {
        var page = CrateReveal.current((ClientPacketListener) (Object) this, packet.getContainerId());
        if (page != null) page.receive(packet.getSlot(), packet.getItem(), System.nanoTime());
    }

    @Inject(method = "handleContainerContent", at = @At("TAIL"))
    private void infClient$contents(ClientboundContainerSetContentPacket packet, CallbackInfo ci) {
        var page = CrateReveal.current((ClientPacketListener) (Object) this, packet.containerId());
        if (page == null) return;
        long now = System.nanoTime();
        for (int i = 0; i < packet.items().size(); i++) page.receive(i, packet.items().get(i), now);
    }
}
