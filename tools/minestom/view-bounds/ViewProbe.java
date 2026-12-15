import com.google.gson.Gson;
import it.unimi.dsi.fastutil.longs.LongPriorityQueue;
import net.infnetwork.snowball.craftov.minestom.Server;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.event.instance.InstanceChunkLoadEvent;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.event.player.PlayerPluginMessageEvent;
import net.minestom.server.network.packet.client.common.ClientSettingsPacket;
import net.minestom.server.event.player.PlayerSettingsChangeEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.instance.InstanceContainer;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.ReentrantLock;

/** Launch the real Craftov entry point and observe one disposable player at spawn and across one chunk boundary. */
public final class ViewProbe {
    private static final Gson JSON = new Gson();
    private static final String CHANNEL = "viewtest:snapshot";
    private static final ConcurrentLinkedQueue<String> loaded = new ConcurrentLinkedQueue<>();
    private static InstanceContainer lobby;

    // Packet order alone cannot tell whether an unloaded cell was still queued for sending.
    // Observe under Minestom's own lock and never modify or drain the player's queue.
    private static final Field QUEUE = field("chunkQueue");
    private static final Field LOCK = field("chunkQueueLock");

    private static Field field(String name) {
        try {
            var field = Player.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static int queued(Player player) {
        try {
            var lock = (ReentrantLock) LOCK.get(player);
            lock.lock();
            try {
                return ((LongPriorityQueue) QUEUE.get(player)).size();
            } finally {
                lock.unlock();
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private record State(long tick, long playerTick, int queued, String phase, int settings, int limit, int radius, String world, int x, int z, double blockZ) {}
    private record Snapshot(State player, List<String> requests, List<String> loads, List<String> chunks, int total) {}

    private static State state(Player player) {
        var pos = player.getPosition();
        var world = player.getInstance();
        return new State(lobby.getWorldAge(), player.getAliveTicks(), queued(player), player.getPlayerConnection().getClientState().name(),
                player.getSettings().viewDistance(), world == null ? -1 : world.viewDistance(), player.effectiveViewDistance(),
                world == null ? "unbound" : world == lobby ? "lobby" : world == Requests.holding ? "holding" : "other",
                pos.chunkX(), pos.chunkZ(), pos.z());
    }

    private static List<String> drain(ConcurrentLinkedQueue<String> queue) {
        var cells = new ArrayList<String>();
        for (String cell; (cell = queue.poll()) != null;) cells.add(cell);
        return cells;
    }

    private static Snapshot snapshot(Player player) {
        var chunks = lobby.getChunks().stream().map(chunk -> chunk.getChunkX() + "," + chunk.getChunkZ()).toList();
        int total = MinecraftServer.getInstanceManager().getInstances().stream()
                .filter(InstanceContainer.class::isInstance).mapToInt(i -> i.getChunks().size()).sum();
        return new Snapshot(state(player), drain(Requests.lookups), drain(loaded), chunks, total);
    }

    public static void main(String[] args) throws Exception {
        if (!"27201".equals(System.getenv("CRAFTOV_PORT")) || !"local".equals(System.getenv("CRAFTOV_AUTH"))
                || !Boolean.getBoolean("java.awt.headless") || Integer.getInteger("minestom.chunk-view-distance", 0) != 6) {
            throw new IllegalStateException("Use the private view-bounds runner");
        }
        Server.main(args);
        lobby = (InstanceContainer) MinecraftServer.getInstanceManager().getInstances().stream()
                .filter(i -> i.getDimensionName().equals("craftov:lobby")).findFirst().orElseThrow();
        if (!Requests.installed || lobby.viewDistance() != 6) throw new IllegalStateException("Missing lookup probe or wrong view distance");
        Requests.lobby = lobby;
        if (System.getenv("CRAFTOV_TOURNAMENT_ROSTER") != null) {
            Requests.holding = MinecraftServer.getInstanceManager().getInstances().stream()
                    .filter(i -> i != lobby && i.viewDistance() == 2).findFirst().orElseThrow();
        }
        var events = MinecraftServer.getGlobalEventHandler();
        events.addListener(InstanceChunkLoadEvent.class, event -> {
            if (event.getInstance() == lobby || event.getInstance() == Requests.holding) loaded.add(event.getChunkX() + "," + event.getChunkZ());
        });
        events.addListener(PlayerPacketEvent.class, event -> {
            if (event.getPacket() instanceof ClientSettingsPacket packet) {
                System.out.println("VIEW input " + packet.settings().viewDistance() + " " + JSON.toJson(state(event.getPlayer())));
            }
        });
        events.addListener(PlayerSettingsChangeEvent.class, event ->
                System.out.println("VIEW settings " + JSON.toJson(state(event.getPlayer()))));
        events.addListener(PlayerSpawnEvent.class, event ->
                System.out.println("VIEW spawn " + JSON.toJson(state(event.getPlayer()))));
        // The reply is a PLAY ordering barrier. This endpoint never loads or sends a chunk itself.
        events.addListener(PlayerPluginMessageEvent.class, event -> {
            if (CHANNEL.equals(event.getIdentifier())) {
                var player = event.getPlayer();
                player.sendPluginMessage(CHANNEL, JSON.toJson(snapshot(player)).getBytes(StandardCharsets.UTF_8));
            }
        });
        System.out.println("VIEW ready " + lobby.getChunks().size());
    }
}
