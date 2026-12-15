package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.network.IdentityWire;
import net.infnetwork.snowball.craftov.core.network.IdentityWire.Identity;
import net.infnetwork.snowball.craftov.core.network.IdentityWire.Request;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/** With the identity bridge enabled, posting and privileged actions require a fresh signed reply. */
final class NetworkIdentity {
    private static final String UNCONFIRMED = "群组身份尚未确认或已过期，暂时无法发言，请稍后重试。";
    private final @Nullable IdentityWire wire;
    private final LongSupplier nanoTime;
    private final Map<Player, Pending> pending = new IdentityHashMap<>();
    private final Map<Player, Snapshot> cache = new IdentityHashMap<>();
    private record Pending(Request request, long start) {}
    private static final long MAX_AGE = java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
    private record Snapshot(Identity identity, long start) {}

    NetworkIdentity(Map<String, String> environment) throws IOException {
        this(environment, System::nanoTime);
    }

    NetworkIdentity(Map<String, String> environment, LongSupplier nanoTime) throws IOException {
        this.nanoTime = nanoTime;
        String path = environment.get("CRAFTOV_BRIDGE_FILE");
        wire = path == null ? null : new IdentityWire(Path.of(path), environment.getOrDefault("CRAFTOV_BRIDGE_BACKEND", "craftov-test"));
    }

    void refresh(Player player) {
        if (wire == null || !player.isOnline()) return;
        Request query = new Request(player.getUuid(), UUID.randomUUID());
        pending.put(player, new Pending(query, nanoTime.getAsLong()));
        player.sendPluginMessage(IdentityWire.CHANNEL, wire.request(query));
    }

    boolean accept(Player player, byte[] packet) {
        Pending expected = pending.get(player);
        if (wire == null || expected == null || nanoTime.getAsLong() - expected.start >= MAX_AGE) return false;
        Identity identity = wire.readReply(packet, expected.request).orElse(null);
        if (identity == null) return false;
        pending.remove(player);
        cache.put(player, new Snapshot(identity, expected.start));
        return true;
    }

    void quit(Player player) {
        pending.remove(player);
        cache.remove(player);
    }

    private @Nullable Identity current(Player player) {
        Snapshot record = cache.get(player);
        return record == null || nanoTime.getAsLong() - record.start >= MAX_AGE ? null : record.identity;
    }

    boolean trusted(Player player) { return current(player) != null; }

    boolean allowed(Player player, IdentityWire.Channel channel) {
        var identity = current(player);
        return identity != null && identity.allows(channel);
    }

    @Nullable String chatRefusal(Player player) {
        // The mute bit is part of the identity even when cross-server channels are disabled.
        if (wire == null) return null;
        var identity = current(player);
        if (identity == null) return UNCONFIRMED;
        return identity.muted() ? "当前无法发言。" : null;
    }

    boolean admin(Player player) {
        Identity identity = current(player);
        return identity != null && identity.admin();
    }

    String status(Player player) {
        Identity identity = current(player);
        if (identity == null) return wire == null ? "尚未收到群组身份，使用普通玩家权限。" : UNCONFIRMED;
        return "群组身份 · " + identity.group() + " · " + (identity.admin() ? "管理员" : "普通玩家");
    }

    String prefix(Player player) {
        Identity identity = current(player);
        if (identity == null) return "";
        String label = identity.prefix().replaceAll("(?i)[&§][0-9a-fk-orx]|<[^<>]{1,64}>", "").strip();
        return label.isEmpty() ? "" : label + " ";
    }
}
