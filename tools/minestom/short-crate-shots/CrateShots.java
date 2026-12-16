package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.Server;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.builder.Command;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.timer.TaskSchedule;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
        var reveal = new Command("fixturereveal");
        reveal.setDefaultExecutor((sender, ctx) -> {
            if (!(sender instanceof Player player)) return;
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                var source = new Entity(EntityType.INTERACTION);
                var box = new Crate(() -> records);
                var clock = box.clock(catalog, "crate");
                for (int i = 0; i < 1000 && clock.revealed() < 2; i++) clock.advance(i, null);
                if (clock.revealed() != 2) throw new IllegalStateException("Expected two visible items");
                box.preview(null, view -> menu.loot(player, "物资箱", view, source,
                        () -> true, (index, mode) -> {}, false, null));
                var window = player.getOpenInventory();
                System.out.println("REVEAL READY " + window.getSize());
                // Wait for a stable first frame before advancing exactly one real search step.
                player.scheduler().submitTask(() -> {
                    if (player.getOpenInventory() != window) return TaskSchedule.stop();
                    if (!Files.exists(Path.of("advance"))) return TaskSchedule.tick(1);
                    for (int i = 1000; i < 2000 && clock.revealed() < 3; i++) clock.advance(i, null);
                    if (clock.revealed() != 3) throw new IllegalStateException("Missing reveal");
                    box.preview(null, view -> menu.loot(player, "物资箱", view, source,
                            () -> true, (index, mode) -> {}, true, null));
                    if (player.getOpenInventory() != window) throw new IllegalStateException("Window changed");
                    System.out.println("REVEAL SENT");
                    return TaskSchedule.stop();
                });
            });
        });
        MinecraftServer.getCommandManager().register(reveal);
        // All pages use a real crate view. No special icon packets or client-side item overrides.
        var names = new ArrayList<String>();
        catalog.forEachModel((model, category) -> {
            if (category == LootCatalog.Category.VALUABLE || category == LootCatalog.Category.COLLECTIBLE) {
                names.add(model.substring("craftov:".length()));
            }
        });
        var loot = names.stream().sorted().map(id -> new ItemRecord(id, 1)).toList();
        var inventory = new Command("fixturecatalog");
        inventory.setDefaultExecutor((sender, ctx) -> {
            if (!(sender instanceof Player player)) return;
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                var box = new Crate(() -> loot);
                menu.loot(player, "物资箱", box.view(null, "crate", 0, new Random(1), 0),
                        new Entity(EntityType.INTERACTION), () -> true, (index, mode) -> {}, false, null);
                System.out.println("CATALOG " + loot.size() + " " + player.getOpenInventory().getSize());
            });
        });
        MinecraftServer.getCommandManager().register(inventory);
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
