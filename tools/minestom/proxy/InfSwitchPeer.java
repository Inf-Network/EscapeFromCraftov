import net.minestom.server.Auth;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.builder.Command;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.event.player.PlayerCommandEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerPluginMessageEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.instance.block.Block;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;

/** Ordinary backend for the loopback INF switch check. It never negotiates Craftov. */
public final class InfSwitchPeer {
    public static void main(String[] args) throws Exception {
        var secret = Files.readString(Path.of(System.getenv("CRAFTOV_FORWARDING_FILE")));
        var server = MinecraftServer.init(new Auth.Velocity(secret));
        var world = MinecraftServer.getInstanceManager().createInstanceContainer();
        world.setGenerator(unit -> unit.modifier().fillHeight(63, 64, Block.STONE));
        var events = MinecraftServer.getGlobalEventHandler();
        events.addListener(AsyncPlayerConfigurationEvent.class, event -> {
            event.setSpawningInstance(world);
            event.getPlayer().setRespawnPoint(new Pos(0.5, 64, 0.5));
        });
        events.addListener(PlayerSpawnEvent.class, event -> event.getPlayer().sendMessage("INF-PEER-READY"));
        events.addListener(PlayerDisconnectEvent.class, event -> System.out.println("PEER LEFT"));
        // Count commands before dispatch, including unknown commands. Never log their arguments.
        events.addListener(PlayerCommandEvent.class, event -> {
            String root = event.getCommand().split(" ", 2)[0];
            System.out.println(root.equals("probe") ? "PEER PROBE" : "PEER UNEXPECTED COMMAND");
        });
        events.addListener(PlayerPluginMessageEvent.class, event -> {
            if (event.getIdentifier().startsWith("craftov:")) System.out.println("PEER UNEXPECTED PAYLOAD");
        });
        // The other server may also own /cv. Its presence must not keep the old HUD alive.
        var cv = new Command("cv");
        cv.setDefaultExecutor((sender, context) -> System.out.println("PEER UNEXPECTED CV"));
        MinecraftServer.getCommandManager().register(cv);
        var probe = new Command("probe");
        probe.setDefaultExecutor((sender, context) -> sender.sendMessage("INF-PEER-ACK"));
        MinecraftServer.getCommandManager().register(probe);
        server.start("127.0.0.1", 27173);
        System.out.println("PEER READY");
        new BufferedReader(new InputStreamReader(System.in)).readLine();
        MinecraftServer.stopCleanly();
    }
}
