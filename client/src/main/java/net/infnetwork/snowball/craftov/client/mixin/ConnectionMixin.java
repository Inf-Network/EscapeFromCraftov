package net.infnetwork.snowball.craftov.client.mixin;

import net.infnetwork.snowball.craftov.client.DirectLogin;
import net.minecraft.network.ClientboundPacketListener;
import net.minecraft.network.Connection;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.handshake.ClientIntent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A transfer is not a direct connection to the address the player selected. */
@Mixin(Connection.class)
abstract class ConnectionMixin implements DirectLogin {
    @Unique private volatile boolean infClient$direct;

    @Inject(method = "initiateServerboundConnection", at = @At("HEAD"))
    private void infClient$captureIntent(String host, int port, ProtocolInfo<?> outbound, ProtocolInfo<?> inbound,
                                         ClientboundPacketListener listener, ClientIntent intent, CallbackInfo ci) {
        infClient$direct = intent == ClientIntent.LOGIN;
    }

    @Override
    public boolean infClient$directLogin() {
        return infClient$direct;
    }
}
