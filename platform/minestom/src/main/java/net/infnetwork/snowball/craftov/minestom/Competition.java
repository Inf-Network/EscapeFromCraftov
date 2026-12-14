package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.instance.Instance;
import net.minestom.server.timer.TaskSchedule;
import net.minestom.server.timer.Task;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;

/** A competition runs on its own backend. Gameplay and profiles are unavailable until admission. */
final class Competition {
    private static final SecureRandom RNG = new SecureRandom();
    private static final byte[] DOMAIN = "craftov/competition/v1\0".getBytes(StandardCharsets.US_ASCII);
    private final Map<UUID, PublicKey> roster;
    private final Map<Player, Task> timers = new IdentityHashMap<>();
    private final Map<Player, Ticket> pending = new IdentityHashMap<>();
    private final Instance holding;
    private final Instance lobby;
    private final Pos home;
    private final Game game;
    private final boolean forwarded;
    private final Transfers transfers = new Transfers();

    record Ticket(PublicKey key, byte[] challenge) {
        static Ticket issue(UUID id, PublicKey key) {
            byte[] nonce = new byte[32];
            RNG.nextBytes(nonce);
            byte[] challenge = ByteBuffer.allocate(49).put((byte) 1).putLong(id.getMostSignificantBits())
                    .putLong(id.getLeastSignificantBits()).put(nonce).array();
            return new Ticket(key, challenge);
        }

        boolean matches(byte[] proof) {
            if (proof.length != 64) return false;
            try {
                Signature verifier = Signature.getInstance("Ed25519");
                verifier.initVerify(key);
                verifier.update(DOMAIN);
                verifier.update(challenge);
                return verifier.verify(proof);
            } catch (GeneralSecurityException invalid) {
                return false;
            }
        }
    }

    static Map<UUID, PublicKey> roster(@Nullable String path) throws IOException {
        if (path == null) return Map.of();
        if (path.isBlank()) throw new IOException("Empty CRAFTOV_TOURNAMENT_ROSTER");
        var keys = new HashMap<UUID, PublicKey>();
        var devices = new HashSet<PublicKey>();
        int line = 0;
        try {
            var factory = KeyFactory.getInstance("Ed25519");
            for (String raw : Files.readAllLines(Path.of(path))) {
                line++;
                String entry = raw.strip();
                if (entry.isEmpty() || entry.startsWith("#")) continue;
                String[] fields = entry.split("\\s+");
                if (fields.length != 2 || fields[0].length() != 36) throw new IllegalArgumentException();
                UUID uuid = UUID.fromString(fields[0]);
                var key = factory.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(fields[1])));
                if (keys.putIfAbsent(uuid, key) != null || !devices.add(key)) throw new IllegalArgumentException();
            }
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("Invalid or duplicate competition enrollment on line " + line, e);
        }
        if (keys.isEmpty()) throw new IOException("Empty tournament roster");
        return Map.copyOf(keys);
    }

    Competition(Map<UUID, PublicKey> roster, Game game, Instance lobby, Pos home, boolean forwarded) {
        this.forwarded = forwarded;
        this.roster = roster;
        this.game = game;
        this.lobby = lobby;
        this.home = home;
        holding = roster.isEmpty() ? lobby : MinecraftServer.getInstanceManager().createInstanceContainer();
        if (!roster.isEmpty()) holding.viewDistance(2);
    }

    void configure(AsyncPlayerConfigurationEvent event) {
        // Minestom broadcasts the initial profile before the game can apply the viewer's
        // roster. Start unlisted so a late login never flashes in a private Tab list.
        event.getPlayer().setListed(false);
        event.setSpawningInstance(holding);
        event.getPlayer().setRespawnPoint(home);
        event.getPlayer().setGameMode(roster.isEmpty() ? GameMode.ADVENTURE : GameMode.SPECTATOR);
    }

    // A proxy may give the vanilla connection an ephemeral UUID. Send only this
    // player's own server-side account to the client. Never accept an ID in return.
    private void identify(Player player) {
        if (!forwarded) return;
        UUID id = player.getUuid();
        player.sendPluginMessage("craftov:account", ByteBuffer.allocate(17).put((byte) 1)
                .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array());
    }

    void join(Player player) {
        if (!player.isOnline()) return;
        if (roster.isEmpty()) {
            identify(player);
            game.join(player);
            return;
        }
        PublicKey key = roster.get(player.getUuid());
        if (key == null) {
            player.kick(Component.text("此账号未列入本场比赛名单。"));
            return;
        }
        identify(player);
        Ticket ticket = Ticket.issue(player.getUuid(), key);
        pending.put(player, ticket);
        player.sendPluginMessage("craftov:challenge", ticket.challenge());
        var timer = MinecraftServer.getSchedulerManager().buildTask(() -> {
            timers.remove(player);
            if (pending.remove(player, ticket) && player.isOnline()) {
                player.kick(Component.text("验证超时，请使用已登记的 INF 客户端参加比赛。"));
            }
        }).delay(TaskSchedule.seconds(12)).schedule();
        timers.put(player, timer);
    }

    private void cancelTimer(Player player) {
        Task timer = timers.remove(player);
        if (timer != null) timer.cancel();
    }

    void prove(Player player, byte[] proof) {
        // Consume before checking. Every connection, including a reconnect, gets a fresh ticket.
        cancelTimer(player);
        Ticket ticket = pending.remove(player);
        if (ticket == null || !player.isOnline()) return;
        if (!ticket.matches(proof)) {
            player.kick(Component.text("比赛设备与登记记录不符。"));
            return;
        }
        transfers.go(player, lobby, home, () -> {
            player.setGameMode(GameMode.ADVENTURE);
            player.sendMessage("比赛设备验证通过。");
            game.join(player);
        }, error -> player.kick(Component.text("比赛大厅加载失败，请重新连接。")));
    }

    void quit(Player player) {
        cancelTimer(player);
        pending.remove(player);
        transfers.cancel(player);
        game.quit(player);
    }
}
