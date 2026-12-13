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
    private final Map<Player, Request> pending = new IdentityHashMap<>();
    private final Map<Player, Snapshot> cache = new IdentityHashMap<>();
    private record Snapshot(Identity identity, long expiry) {}

    NetworkIdentity() throws IOException {
        String path = System.getenv("CRAFTOV_BRIDGE_FILE");
        wire = path == null ? null : new IdentityWire(Path.of(path), System.getenv().getOrDefault("CRAFTOV_BRIDGE_BACKEND", "craftov-test"));
    }

    void refresh(Player player) {
        if (wire == null || !player.isOnline()) return;
        Request query = new Request(player.getUuid(), UUID.randomUUID());
        pending.put(player, query);
        player.sendPluginMessage(IdentityWire.CHANNEL, wire.request(query));
    }

    void accept(Player player, byte[] packet, long now) {
        Request expected = pending.get(player);
        if (wire == null || expected == null) return;
        wire.readReply(packet, expected).ifPresent(identity -> {
            pending.remove(player);
            cache.put(player, new Snapshot(identity, now + 600));
        });
    }

    void quit(Player player) {
        pending.remove(player);
        cache.remove(player);
    }

    private @Nullable Identity current(Player player, long now) {
        Snapshot record = cache.get(player);
        return record == null || record.expiry <= now ? null : record.identity;
    }

    boolean admin(Player player, long now) {
        Identity identity = current(player, now);
        return identity != null && identity.admin();
    }

    String status(Player player, long now) {
        Identity identity = current(player, now);
        if (identity == null) return "尚未收到群组身份，使用普通玩家权限。";
        return "群组身份 · " + identity.group() + " · " + (identity.admin() ? "管理员" : "普通玩家");
    }

    String prefix(Player player, long now) {
        Identity identity = current(player, now);
        if (identity == null) return "";
        String label = identity.prefix().replaceAll("(?i)[&§][0-9a-fk-orx]|<[^<>]{1,64}>", "").strip();
        return label.isEmpty() ? "" : label + " ";
    }
}
