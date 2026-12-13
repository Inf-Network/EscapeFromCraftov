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

/** Optional signed identity from the proxy. Missing or stale replies grant no administrative access. */
final class NetworkIdentity {
    private final @Nullable IdentityWire wire;
    private final Map<Player, Pending> pending = new IdentityHashMap<>();
    private final Map<Player, Snapshot> cache = new IdentityHashMap<>();
    private record Pending(Request request, long start) {}
    private static final long MAX_AGE = java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
    private record Snapshot(Identity identity, long start) {}

    NetworkIdentity(Map<String, String> environment) throws IOException {
        String path = environment.get("CRAFTOV_BRIDGE_FILE");
        wire = path == null ? null : new IdentityWire(Path.of(path), environment.getOrDefault("CRAFTOV_BRIDGE_BACKEND", "craftov-test"));
    }

    void refresh(Player player) {
        if (wire == null || !player.isOnline()) return;
        Request query = new Request(player.getUuid(), UUID.randomUUID());
        pending.put(player, new Pending(query, System.nanoTime()));
        player.sendPluginMessage(IdentityWire.CHANNEL, wire.request(query));
    }

    boolean accept(Player player, byte[] packet) {
        Pending expected = pending.get(player);
        if (wire == null || expected == null || System.nanoTime() - expected.start >= MAX_AGE) return false;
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
        return record == null || System.nanoTime() - record.start >= MAX_AGE ? null : record.identity;
    }

    boolean trusted(Player player) { return current(player) != null; }

    boolean allowed(Player player, IdentityWire.Channel channel) {
        var identity = current(player);
        return identity != null && identity.allows(channel);
    }

    boolean muted(Player player) {
        var identity = current(player);
        return identity != null && identity.muted();
    }

    boolean admin(Player player) {
        Identity identity = current(player);
        return identity != null && identity.admin();
    }

    String status(Player player) {
        Identity identity = current(player);
        if (identity == null) return "尚未收到群组身份，使用普通玩家权限。";
        return "群组身份 · " + identity.group() + " · " + (identity.admin() ? "管理员" : "普通玩家");
    }

    String prefix(Player player) {
        Identity identity = current(player);
        if (identity == null) return "";
        String label = identity.prefix().replaceAll("(?i)[&§][0-9a-fk-orx]|<[^<>]{1,64}>", "").strip();
        return label.isEmpty() ? "" : label + " ";
    }
}
