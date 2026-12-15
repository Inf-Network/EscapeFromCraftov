import net.infnetwork.snowball.craftov.minestom.Server;
import net.minestom.server.MinecraftServer;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.event.player.PlayerPacketOutEvent;
import net.minestom.server.network.packet.client.play.ClientPlayerPositionAndRotationPacket;
import net.minestom.server.network.packet.client.play.ClientPlayerRotationPacket;
import net.minestom.server.network.packet.server.play.PlayerPositionAndLookPacket;
import net.minestom.server.network.packet.server.play.PlayerRotationPacket;
import net.minestom.server.timer.TaskSchedule;

import java.util.Locale;

/** Read-only telemetry for the disposable clients in the original-map fixture. */
public final class RouteObserver {
    private static void heading(String name, String event, float yaw, float pitch) {
        if (!name.matches("(?:Alpha|Bravo)[0-9a-f]{8}")) return;
        System.out.printf(Locale.ROOT, "HEADING %c %s %.4f %.4f%n", name.charAt(0), event, yaw, pitch);
    }

    public static void main(String[] args) throws Exception {
        Server.main(args);
        var events = MinecraftServer.getGlobalEventHandler();
        events.addListener(PlayerPacketEvent.class, event -> {
            if (event.getPacket() instanceof ClientPlayerRotationPacket p) {
                heading(event.getPlayer().getUsername(), "turn", p.yaw(), p.pitch());
            } else if (event.getPacket() instanceof ClientPlayerPositionAndRotationPacket p) {
                heading(event.getPlayer().getUsername(), "move", p.position().yaw(), p.position().pitch());
            }
        });
        events.addListener(PlayerPacketOutEvent.class, event -> {
            if (event.getPacket() instanceof PlayerPositionAndLookPacket p) {
                heading(event.getPlayer().getUsername(), "position", p.yaw(), p.pitch());
            } else if (event.getPacket() instanceof PlayerRotationPacket p) {
                heading(event.getPlayer().getUsername(), "rotation", p.yaw(), p.pitch());
            }
        });
        MinecraftServer.getSchedulerManager().scheduleTask(() -> {
            for (var player : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
                String name = player.getUsername();
                if (!name.matches("(?:Alpha|Bravo|Play)[0-9a-f]{8}")) continue;
                var pos = player.getPosition();
                System.out.printf(Locale.ROOT, "ROUTE %s %.2f %.2f %.2f %.4f%n",
                        name, pos.x(), pos.y(), pos.z(), pos.yaw());
            }
        }, TaskSchedule.nextTick(), TaskSchedule.tick(2));
    }
}
