package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.minestom.server.MinecraftServer;
import net.minestom.server.dialog.DialogBody;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Player;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import net.minestom.server.network.packet.client.play.ClientCloseWindowPacket;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.minestom.server.network.packet.client.play.ClientClickWindowPacket.ClickType.*;
import static org.junit.jupiter.api.Assertions.*;

/** A submitted order deliberately remains in flight until the test ends. */
final class TradeMenuTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Map<Player, Profile> active = new HashMap<>();
    private static final Map<Player, List<Trade>> pending = new HashMap<>();
    private static final CargoMenu cargo = new CargoMenu(CATALOG, p -> null, (p, c) -> fail(), p -> true);
    private static final TradeMenu menu = new TradeMenu(CATALOG, cargo, active::get,
            (player, trade, redraw) -> pending.get(player).add(trade));

    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        cargo.install();
        menu.install();
    }

    private final Map<Integer, Integer> revisions = new HashMap<>();
    private final PlayerConnection connection = new PlayerConnection() {
        @Override public void sendPacket(SendablePacket packet) {
            if (packet instanceof WindowItemsPacket contents) revisions.put(contents.windowId(), contents.stateId());
        }
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    };
    private final Player player = new Player(connection, new GameProfile(UUID.randomUUID(), "TradeTest"));
    private final Profile profile = new Profile(player.getUuid(), "TradeTest");
    private final List<Trade> orders = new ArrayList<>();

    TradeMenuTest() {
        connection.setPlayer(player);
        connection.setClientState(ConnectionState.PLAY);
        connection.setServerState(ConnectionState.PLAY);
        CATALOG.starter(profile);
        var equipment = new Cargo(CATALOG, profile, false);
        equipment.saveLobby(profile);
        cargo.render(player, equipment);
        active.put(player, profile);
        pending.put(player, orders);
    }

    private Runnable paintedRepair() {
        var page = new TerminalDialog(new PanelLayout("terminal"), "战术终端");
        menu.repairTile(player, page, () -> fail("No redraw before the write completes"));
        var body = page.build("关闭", () -> {}).metadata().body();
        var content = assertInstanceOf(DialogBody.PlainMessage.class, body.getFirst()).contents();
        var commands = content.children().stream().map(Component::clickEvent).filter(java.util.Objects::nonNull)
                .map(click -> assertInstanceOf(ClickEvent.Payload.Text.class, click.payload()).value())
                .distinct().toList();
        assertEquals(1, commands.size());
        assertTrue(commands.getFirst().startsWith("/cv ui "));
        return page.action(commands.getFirst().substring(7));
    }

    @Test void paintedRepairChecksTheOriginalLobbyLoadoutAndDoesNotMutateIt() {
        profile.loadout.get(Cargo.ARMOR).dura = 30.0;
        Runnable replaced = paintedRepair();
        profile.loadout = new HashMap<>(profile.loadout);
        replaced.run();
        assertTrue(orders.isEmpty());
        Runnable unavailable = paintedRepair();
        active.remove(player);
        unavailable.run();
        assertTrue(orders.isEmpty());
        active.put(player, profile);
        paintedRepair().run();
        assertEquals(1, orders.size());
        assertTrue(orders.getFirst().result().message().contains("◈3,000"));
        assertEquals(30, profile.loadout.get(Cargo.ARMOR).dura);
        assertEquals(150_000, profile.money);
    }

    @Test void unknownHeightOnlyDefaultsTheShopAndLettersToThreeRows() {
        for (String command : List.of("trader", "mail")) {
            menu.command(player, command);
            assertEquals(27, player.getOpenInventory().getSize());
            assertEquals(6, player.getOpenInventory().getItemStack(8).amount());
        }
        assertFalse(StashPage.compact(player));
        assertEquals(TerminalLayout.DIALOG, TerminalLayout.automatic(player));
        assertTrue(orders.isEmpty());
    }

    @Test void aFirstTallHintOverridesTheFallbackButNotAnExplicitChoice() {
        var link = new ClientLink();
        link.layoutHint(player, 0);
        menu.command(player, "trader");
        assertEquals(27, player.getOpenInventory().getSize());
        link.update(player, ClientLink.Phase.LOBBY);
        link.accept(player);
        link.layoutHint(player, 0);
        menu.command(player, "trader");
        assertEquals(54, player.getOpenInventory().getSize());
        assertEquals(3, player.getOpenInventory().getItemStack(26).amount());
        link.layoutHint(player, 1);
        assertEquals(54, player.getOpenInventory().getSize());
        menu.command(player, "mail");
        assertEquals(27, player.getOpenInventory().getSize());
        send(window(), 8, PICKUP);
        tick();
        assertEquals(54, player.getOpenInventory().getSize());
        menu.command(player, "trader");
        assertEquals(54, player.getOpenInventory().getSize());
        StashPage.autoRows(player);
        menu.command(player, "trader");
        assertEquals(27, player.getOpenInventory().getSize());
        assertTrue(orders.isEmpty());
    }

    @Test void oneOrderPerWindowEvenWhenTheSaveIsDelayed() {
        StashPage.compact(player, false);
        menu.command(player, "trader");
        int previous = window();
        send(previous, 50, PICKUP);
        tick();
        assertEquals("craftov:bandage", player.getOpenInventory().getItemStack(0).get(DataComponents.ITEM_MODEL));
        send(previous, 0, PICKUP);
        tick();
        assertTrue(orders.isEmpty());
        send(window(), 0, PICKUP);
        send(window(), 0, PICKUP);
        tick();
        send(window(), 0, PICKUP);
        tick();
        assertEquals(1, orders.size());
        assertEquals(150_000, profile.money);
        assertEquals(2, profile.loadout.get(3).amount);
        assertTrue(player.getInventory().getCursorItem().isAir());
    }

    @Test void bothHalvesOfTheShopAndMailRejectOldRevisions() {
        StashPage.compact(player, false);
        var mail = new Profile.Mail();
        mail.id = "old";
        mail.title = "回执";
        mail.money = 500;
        profile.mail.add(mail);
        for (String command : List.of("trader", "mail")) {
            menu.command(player, command);
            int page = window(), revision = revisions.get(page);
            assertTrue(revision > 0);
            for (int old : List.of(0, revision + 1)) {
                send(page, old, 0, PICKUP);
                send(page, old, 84, QUICK_MOVE);
                tick();
                assertTrue(orders.isEmpty());
                assertEquals(page, window());
                assertEquals(revision, revisions.get(page));
            }
        }
        send(window(), 0, PICKUP);
        tick();
        assertEquals(1, orders.size());
    }

    @Test void noOrderAfterCloseOrReplacementOrLostLobbyAccess() {
        StashPage.compact(player, false);
        menu.command(player, "trader");
        send(window(), 84, QUICK_MOVE);
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientCloseWindowPacket(window()), connection);
        tick();
        menu.command(player, "trader");
        send(window(), 84, QUICK_MOVE);
        menu.command(player, "mail");
        tick();
        menu.command(player, "trader");
        send(window(), 84, QUICK_MOVE);
        active.remove(player);
        tick();
        assertTrue(orders.isEmpty());
    }

    @Test void predictedClicksAreRejectedAndOnlyShiftOnTheLowerInventorySells() {
        StashPage.compact(player, false);
        menu.command(player, "trader");
        for (var type : List.of(SWAP, THROW, PICKUP_ALL, QUICK_MOVE)) send(window(), 0, type);
        send(window(), 84, PICKUP);
        tick();
        player.getInventory().setCursorItem(ItemStack.of(Material.APPLE));
        send(window(), 84, QUICK_MOVE);
        tick();
        assertTrue(orders.isEmpty());
        player.getInventory().setCursorItem(ItemStack.AIR);
        send(window(), 84, QUICK_MOVE);
        send(window(), 84, QUICK_MOVE);
        tick();
        assertEquals(1, orders.size());
        assertTrue(orders.getFirst().result().message().contains("◈880"));
    }

    @Test void heldLetterShowsReviewInsteadOfClaimAndDoesNotExposeTheConflictingId() {
        var held = new Profile.Mail();
        held.id = "blocked";
        held.title = "旧奖励";
        held.escrowReviewUid = UUID.randomUUID().toString();
        var item = new ItemRecord("screws", 1);
        item.uid = held.escrowReviewUid;
        held.items.add(item);
        held.money = 123;
        profile.mail.add(held);
        menu.command(player, "mail");
        var icon = player.getOpenInventory().getItemStack(0);
        assertTrue(icon.get(DataComponents.CUSTOM_NAME).toString().contains("待核对"));
        String lore = icon.get(DataComponents.LORE).toString();
        assertTrue(lore.contains("联系管理员"));
        assertFalse(lore.contains("点击领取") || lore.contains(held.escrowReviewUid));
        send(window(), 0, PICKUP);
        tick();
        assertTrue(orders.isEmpty());
        assertFalse(held.claimed);
    }

    @Test void warnBeforeClaimIncludingAContainerOnAnotherPage() {
        var unknown = new ItemRecord("missing_old_item", 2);
        var rig = new ItemRecord("rig_1", 1);
        rig.contents = List.of(unknown);
        var pack = new ItemRecord("pack_1", 1);
        pack.contents = List.of(rig);
        for (int i = 0; i < 13; ++i) {
            var mail = new Profile.Mail();
            mail.id = "letter" + i;
            if (i == 0) mail.items.add(pack);
            profile.mail.add(mail);
        }
        StashPage.compact(player, true);
        menu.command(player, "mail");
        assertTrue(player.getOpenInventory().getItemStack(21).get(DataComponents.LORE).toString().contains("暂时无法穿戴"));
        send(window(), 26, PICKUP);
        tick();
        assertTrue(player.getOpenInventory().getItemStack(0).get(DataComponents.LORE).toString().contains("暂时无法穿戴"));
        assertFalse(profile.mail.getFirst().claimed);
        assertTrue(orders.isEmpty());
    }

    @Test void newestFirstMailPagesRetainTheSelectedId() {
        StashPage.compact(player, false);
        for (int i = 0; i < 46; i++) {
            var mail = new Profile.Mail();
            mail.id = "m" + i;
            mail.title = "编号" + i;
            mail.money = 5;
            profile.mail.add(mail);
        }
        menu.command(player, "mail");
        int previous = window();
        send(previous, 53, PICKUP);
        tick();
        // The standard mail switch displaces one cell. Both oldest letters are still reachable.
        send(previous, 0, PICKUP);
        send(window(), 1, PICKUP);
        send(window(), 1, PICKUP);
        tick();
        assertEquals(1, orders.size());
        assertTrue(orders.getFirst().result().message().contains("「编号0」"));
    }

    @Test void toggleInvalidatesQueuedPurchaseAndOldBottomSaleWithoutChangingProfile() {
        StashPage.compact(player, false);
        menu.command(player, "trader");
        int standard = window();
        assertEquals(54, player.getOpenInventory().getSize());
        send(standard, 26, PICKUP);
        send(standard, 0, PICKUP);
        tick();
        int compact = window();
        assertNotEquals(standard, compact);
        assertTrue(StashPage.compact(player));
        assertEquals(27, player.getOpenInventory().getSize());
        send(standard, 0, PICKUP);
        send(compact, 0, 0, PICKUP);
        send(compact, revisions.get(compact) + 1, 57, QUICK_MOVE);
        send(compact, 16, PICKUP);
        tick();
        assertTrue(orders.isEmpty());
        assertEquals(150_000, profile.money);
        send(compact, 57, QUICK_MOVE);
        send(compact, 57, QUICK_MOVE);
        tick();
        assertEquals(1, orders.size());
        assertTrue(orders.getFirst().result().message().contains("◈880"));
        send(compact, 8, PICKUP);
        tick();
        assertEquals(compact, window());
    }

    @Test void compactMailStaysOnTheOriginalLetterAcrossSizeChanges() {
        for (int i = 0; i < 47; i++) {
            var mail = new Profile.Mail();
            mail.id = "m" + i;
            mail.title = "编号" + i;
            mail.money = i + 1;
            profile.mail.add(mail);
        }
        StashPage.compact(player, true);
        menu.command(player, "mail");
        int old = window();
        send(old, 26, PICKUP);
        send(old, 0, PICKUP);
        tick();
        send(window(), 8, PICKUP);
        tick();
        assertFalse(StashPage.compact(player));
        send(window(), 26, PICKUP);
        tick();
        assertTrue(StashPage.compact(player));
        send(old, 0, PICKUP);
        send(window(), 0, 0, PICKUP);
        tick();
        assertTrue(orders.isEmpty());
        send(window(), 0, PICKUP);
        send(window(), 0, PICKUP);
        tick();
        assertEquals(1, orders.size());
        assertTrue(orders.getFirst().result().message().contains("「编号34」"));
        assertFalse(profile.mail.get(34).claimed);
    }

    @Test void compactCatalogueAndAllServicesAreReachable() {
        var trader = new Trader(CATALOG);
        StashPage.compact(player, true);
        menu.command(player, "trader");
        for (var tab : Trader.Tab.values()) {
            send(window(), 18 + tab.ordinal(), PICKUP);
            tick();
            var stock = trader.stock(tab);
            for (int offset = 0; offset < stock.size(); offset += 12) {
                if (offset > 0) {
                    send(window(), 17, PICKUP);
                    tick();
                }
                for (int i = 0; i < 12 && offset + i < stock.size(); i++) {
                    var item = player.getOpenInventory().getItemStack(i / 6 * 9 + i % 6);
                    assertEquals(CATALOG.model(stock.get(offset + i)), item.get(DataComponents.ITEM_MODEL));
                }
            }
        }
        for (int slot : List.of(1, 3, 5, 10, 12, 14)) assertFalse(player.getOpenInventory().getItemStack(slot).isAir());
        assertTrue(orders.isEmpty());
    }

    private int window() { return player.getOpenInventory().getWindowId(); }
    private void tick() { MinecraftServer.getSchedulerManager().processTick(); }
    private void send(int page, int slot, ClientClickWindowPacket.ClickType type) {
        send(page, revisions.get(page), slot, type);
    }
    private void send(int page, int revision, int slot, ClientClickWindowPacket.ClickType type) {
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientClickWindowPacket(
                page, revision, (short) slot, (byte) 0, type, Map.of(), ItemStack.Hash.AIR), connection);
    }
}
