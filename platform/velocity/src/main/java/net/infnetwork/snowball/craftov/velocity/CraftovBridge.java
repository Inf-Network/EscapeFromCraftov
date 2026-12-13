package net.infnetwork.snowball.craftov.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import net.infnetwork.snowball.craftov.core.network.IdentityWire;
import net.luckperms.api.LuckPermsProvider;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/** Serve the current player's cached proxy identity only to the configured Craftov backend. */
public final class CraftovBridge {
    private final MinecraftChannelIdentifier channel = MinecraftChannelIdentifier.from(IdentityWire.CHANNEL);
    private final MinecraftChannelIdentifier chatInput = MinecraftChannelIdentifier.from("trchat:server");
    private final MinecraftChannelIdentifier chatOutput = MinecraftChannelIdentifier.from("trchat:proxy");
    private final MinecraftChannelIdentifier meta = MinecraftChannelIdentifier.from("meta:bridge");
    private final ProxyServer proxy;
    private final IdentityWire wire;
    private final String backend;

    @Inject public CraftovBridge(ProxyServer proxy) throws IOException {
        this.proxy = proxy;
        this.backend = System.getenv().getOrDefault("CRAFTOV_BRIDGE_BACKEND", "craftov-test");
        String path = System.getenv("CRAFTOV_BRIDGE_FILE");
        wire = path == null ? null : new IdentityWire(Path.of(path), backend);
    }

    @Subscribe public void initialize(ProxyInitializeEvent event) {
        if (wire == null) {
            System.getLogger("Craftov").log(System.Logger.Level.WARNING, "No CRAFTOV_BRIDGE_FILE, skipping proxy identities");
            return;
        }
        proxy.getChannelRegistrar().register(channel, chatInput, chatOutput, meta);
    }

    @Subscribe(order = PostOrder.FIRST)
    public void handle(PluginMessageEvent event) {
        if (wire == null) return;
        // Meta and TrChat own their backend messages. Only reject client-originated messages on
        // their internal channels, leaving unrelated backends and their plugins untouched.
        if (event.getSource() instanceof Player && event.getTarget() instanceof ServerConnection target
                && target.getServerInfo().getName().equals(backend)
                && (meta.equals(event.getIdentifier()) || chatInput.equals(event.getIdentifier())
                || chatOutput.equals(event.getIdentifier()))) {
            event.setResult(PluginMessageEvent.ForwardResult.handled());
            return;
        }
        if (!channel.equals(event.getIdentifier())) return;
        event.setResult(PluginMessageEvent.ForwardResult.handled());
        if (!(event.getSource() instanceof ServerConnection source)
                || !backend.equals(source.getServerInfo().getName())) return;
        var player = source.getPlayer();
        if (player.getCurrentServer().orElse(null) != source || event.getTarget() != player) return;
        wire.readRequest(event.getData()).filter(query -> query.player().equals(player.getUniqueId())).ifPresent(query -> {
            var user = LuckPermsProvider.get().getUserManager().getUser(query.player());
            if (user == null) return;
            String prefix = Objects.toString(user.getCachedData().getMetaData().getPrefix(), "");
            int flags = player.hasPermission("trchat.muted") ? IdentityWire.MUTED : 0;
            for (var channel : IdentityWire.Channel.values()) {
                if (player.hasPermission(channel.permission)) flags |= channel.bit();
            }
            var snapshot = new IdentityWire.Identity(user.getPrimaryGroup(), prefix, player.hasPermission("craftov.admin"), flags);
            source.sendPluginMessage(channel, wire.reply(query, snapshot));
        });
    }
}
