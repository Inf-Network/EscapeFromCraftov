package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.Server;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.builder.Command;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;

import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

/** A disposable display fixture. Only the host owns layout negotiation and item projection. */
public final class CrateShots {
    public static void main(String[] args) throws Exception {
        if (!"local".equals(System.getenv("CRAFTOV_AUTH")) || !"27132".equals(System.getenv("CRAFTOV_PORT"))) {
            throw new IllegalArgumentException("Use the isolated crate fixture");
        }
        Server.main(args);
        var catalog = new LootCatalog();
        var menu = new CrateMenu(catalog);
        menu.install();
        var items = List.of("tape", "screws", "quantum_cpu", "armor_2", "pack_1", "helmet_2", "rig_1");
        var records = IntStream.range(0, 38).mapToObj(i -> new ItemRecord(items.get(i % items.size()), 1)).toList();
        // Pause a real search clock after three reveals. No server slot changes drive the animation.
        var scan = new Command("fixturescan");
        scan.setDefaultExecutor((sender, ctx) -> {
            if (!(sender instanceof Player p)) return;
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                var box = new Crate(() -> records);
                var clock = box.clock(catalog, "crate");
                for (int i = 0; i < 1000 && clock.revealed() < 3; i++) clock.advance(i, null);
                if (clock.revealed() != 3) throw new IllegalStateException("Expected three revealed items");
                box.preview(null, view -> menu.loot(p, "物资箱", view, new Entity(EntityType.INTERACTION),
                        () -> true, (index, mode) -> {}, false, null));
                System.out.println("SCAN " + p.getOpenInventory().getSize());
            });
        });
        MinecraftServer.getCommandManager().register(scan);
        var command = new Command("fixturecrate");
        command.setDefaultExecutor((sender, ctx) -> {
            if (!(sender instanceof Player p)) return;
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                var box = new Crate(() -> records);
                var view = box.view(null, "crate", 0, new Random(1), 0);
                menu.loot(p, "物资箱", view, new Entity(EntityType.INTERACTION), () -> true,
                        (index, mode) -> System.out.println("SELECT " + index + " " + mode), false, null);
                System.out.println("OPEN " + p.getOpenInventory().getSize());
            });
        });
        MinecraftServer.getCommandManager().register(command);
        System.out.println("CRATE READY");
    }
}
