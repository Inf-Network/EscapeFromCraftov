package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.ProbeIcons;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.Auth;
import net.minestom.server.MinecraftServer;
import net.kyori.adventure.text.Component;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.instance.block.Block;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;

import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

/** Disposable offline fixture. The ordinary chest is a positive control for the mouse gesture. */
public final class DragProbe {
    private final LootCatalog catalog = new LootCatalog();
    private final CrateMenu menu = new CrateMenu(catalog);
    private Crate box;
    private final Entity source = new Entity(EntityType.INTERACTION);
    private Cargo bag;

    private void open(Player p, CrateCursor.@Nullable Choice resume) {
        for (int i = 3; i <= 7; i++) {
            var item = bag.at(i);
            p.getInventory().setItemStack(i, item == null ? ItemStack.AIR : ItemStack.builder(Material.PAPER)
                    .set(DataComponents.ITEM_MODEL, catalog.model(item.id)).maxStackSize(catalog.stack(item.id))
                    .amount(item.amount).lore(List.of(Component.text("数量 " + item.amount))).build());
        }
        var view = box.view(null, "crate", 0, new Random(1), 0);
        var deposit = new SharedDeposit(box, 8).snapshot(bag);
        var keys = new CrateKeys(bag, deposit);
        var cursor = new CrateCursor(box, view, bag, keys, deposit, new LootPickups(), ignored -> {}, catalog);
        menu.loot(p, "搜箱 · 拖动分放", view, source, () -> true, (index, mode) -> {}, false, null, null,
                new CrateMenu.CursorActions(cursor, resume, result -> open(p, result.remaining())));
    }

    private void command(String line) {
        var players = MinecraftServer.getConnectionManager().getOnlinePlayers();
        if (players.size() != 1) throw new IllegalStateException("Expected one client");
        var p = players.iterator().next();
        if (line.equals("control") || line.equals("search") || line.equals("partial")) {
            p.getInventory().setCursorItem(ItemStack.AIR);
            p.closeInventory();
            p.getInventory().clear();
            if (line.equals("control")) {
                var window = new Inventory(InventoryType.CHEST_1_ROW, "Control");
                window.setItemStack(0, ItemStack.of(Material.IRON_NUGGET, 5));
                p.openInventory(window);
            } else {
                box = new Crate(() -> List.of(new ItemRecord("screws", 5)));
                var profile = new Profile(p.getUuid(), p.getUsername());
                profile.loadout.put(3, new ItemRecord("screws", 5));
                if (line.equals("partial")) profile.loadout.put(5, new ItemRecord("screws", 4));
                bag = new Cargo(catalog, profile, true);
                open(p, null);
            }
        }
        System.out.println("STEP " + line + " cursor=" + p.getInventory().getCursorItem().amount()
                + " slots=" + IntStream.rangeClosed(3, 7).map(i -> p.getInventory().getItemStack(i).amount()).boxed().toList()
                + " crate=" + (box == null ? "[]" : box.search().stream().map(i -> i.amount).toList()));
    }

    public static void main(String[] args) throws Exception {
        var server = MinecraftServer.init(new Auth.Offline());
        var fixture = new DragProbe();
        var world = MinecraftServer.getInstanceManager().createInstanceContainer();
        world.setGenerator(unit -> unit.modifier().fillHeight(62, 65, Block.STONE));
        var events = MinecraftServer.getGlobalEventHandler();
        events.addListener(AsyncPlayerConfigurationEvent.class, event -> {
            event.setSpawningInstance(world);
            event.getPlayer().setGameMode(GameMode.ADVENTURE);
            event.getPlayer().setRespawnPoint(new Pos(.5, 65, .5));
        });
        events.addListener(PlayerSpawnEvent.class, e -> System.out.println("SPAWNED"));
        events.addListener(PlayerPacketEvent.class, event -> {
            if (event.getPacket() instanceof ClientClickWindowPacket packet) {
                System.out.println("CLICK " + packet.clickType() + " " + packet.button() + " " + packet.slot()
                        + " window=" + packet.windowId() + " revision=" + packet.stateId());
            }
        });
        ProbeIcons.install(fixture.catalog);
        fixture.menu.install();
        server.start("127.0.0.1", 26566);
        System.out.println("READY");
        try (var input = new BufferedReader(new InputStreamReader(System.in))) {
            for (String line; (line = input.readLine()) != null && !line.equals("stop"); ) {
                String cmd = line;
                MinecraftServer.getSchedulerManager().scheduleNextTick(() -> fixture.command(cmd));
            }
        } finally {
            MinecraftServer.stopCleanly();
        }
    }
}
