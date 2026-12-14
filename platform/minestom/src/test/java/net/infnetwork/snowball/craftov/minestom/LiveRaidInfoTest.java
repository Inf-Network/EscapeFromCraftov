package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.kyori.adventure.dialog.DialogLike;
import net.kyori.adventure.text.TextComponent;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogAction;
import net.minestom.server.dialog.DialogBody;
import net.minestom.server.entity.Player;
import net.minestom.server.event.inventory.InventoryOpenEvent;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type.*;
import static org.junit.jupiter.api.Assertions.*;

/** Run the real page scheduler with a controlled game clock and no network or world. */
final class LiveRaidInfoTest {
    private static final Pos START = new Pos(.5, 65, .5, 180, 0);
    private static final Pos EAST = START.add(7, 0, 0);
    private final RaidExits exits = new RaidExits(new ExitLayout(List.of(
            new Exit("home", "常驻", START, 2, ALWAYS, 6, 0, 0, 0, "", 0, 1),
            new Exit("paid", "收费", EAST, 2, PAID, 4, 5000, 0, 0, "", 0, 1),
            new Exit("light", "轻装", EAST, 2, NO_BACKPACK, 2, 0, 0, 0, "", 0, 1),
            new Exit("gate", "限员", EAST, 2, LIMITED, 2, 0, 0, 0, "", 1, 1),
            new Exit("off", "未抽中", EAST, 2, ALWAYS, 2, 0, 0, 0, "", 0, 0),
            new Exit("late", "末班车", EAST, 2, TIMED, 2, 0, 50, 0, "", 0, 1),
            new Exit("timed", "限时", EAST, 2, TIMED, 2, 0, 5, 10, "", 0, 1)), Map.of()), 0, new Random(1));
    private final TerminalMenu terminal = new TerminalMenu(null, null, p -> false, null);
    private final List<Dialog.MultiAction> pages = new ArrayList<>();
    private int closed, clicks, reads;
    private boolean valid = true;
    private Pos feet = START;
    private RaidExits.Access access = new RaidExits.Access(4999, true);
    private long now;
    private final Player owner = new Player(new PlayerConnection() {
        @Override public void sendPacket(SendablePacket packet) {}
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    }, new GameProfile(UUID.randomUUID(), "ExitReader")) {
        @Override public void showDialog(DialogLike dialog) { pages.add((Dialog.MultiAction) dialog); }
        @Override public void closeDialog() { closed++; }
    };

    @BeforeAll static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    @AfterEach void cleanup() {
        terminal.forget(owner);
        poll();
        assertFalse(owner.eventNode().hasListener(InventoryOpenEvent.class));
    }

    private static void poll() {
        for (int n = 0; n < 6; ++n) MinecraftServer.getSchedulerManager().processTick();
    }

    private RaidInfo read() {
        reads++;
        return new RaidInfo(exits, feet, access, now, 2400, 30, false);
    }

    private void open(int first, int detail) {
        var page = detail < 0 ? read().list(first, n -> clicks++, n -> clicks++) : read().detail(detail, () -> clicks++);
        terminal.showLiveText(owner, page, "返回", () -> clicks++, () -> valid,
                () -> detail < 0 ? read().listText(first) : read().detailText(detail));
    }

    private String text() {
        var body = (DialogBody.PlainMessage) pages.getLast().metadata().body().getFirst();
        assertEquals(288, body.width());
        return ((TextComponent) body.contents()).content();
    }

    private String token() {
        var click = (DialogAction.RunCommand) pages.getLast().actions().getFirst().action();
        return click.command().substring("/cv ui ".length());
    }

    @Test void samplesOnlyTheDisplayedPageAndKeepsItsControlsAcrossWindowBoundaries() {
        open(6, -1);
        var original = pages.getFirst();
        assertTrue(text().contains("7. 限时") && text().contains("5 秒后开放"));
        String token = token();
        poll();
        assertTrue(reads > 1);
        assertEquals(1, pages.size());
        now = 100;
        poll();
        assertTrue(text().contains("5 秒后关闭") && text().contains("可用"));
        assertTrue(exits.justOpened(exits.gates.get(6), now));
        now = 200;
        poll();
        assertTrue(text().contains("已关闭") && !text().contains("1. 常驻"));
        assertEquals(3, pages.size());
        assertEquals(0, closed);
        assertEquals(original.actions(), pages.getLast().actions());
        assertEquals(original.exitAction(), pages.getLast().exitAction());
        assertEquals(original.metadata().title(), pages.getLast().metadata().title());
        terminal.press(owner, token);
        terminal.press(owner, token);
        assertEquals(1, clicks);
        now += 20;
        poll();
        assertEquals(3, pages.size());
    }

    @Test void headingDistanceAndPersonalEligibilityRefreshWithoutClockChanges() {
        open(0, -1);
        assertTrue(text().contains("→ 7 米 · 东") && text().contains("余额不足") && text().contains("无法携带背包"));
        feet = START.withYaw(0);
        poll();
        assertTrue(text().contains("← 7 米 · 东"));
        feet = feet.add(2, 0, 0);
        poll();
        assertTrue(text().contains("← 5 米 · 东"));
        access = new RaidExits.Access(5000, false);
        poll();
        assertFalse(text().contains("余额不足") || text().contains("无法携带背包"));
        assertEquals(4, pages.size());
        open(3, -1);
        assertTrue(text().contains("4. 限员"));
        var gate = exits.gates.get(3);
        gate.reserve();
        poll();
        assertTrue(text().contains("名额已满"));
        gate.release();
        poll();
        assertTrue(text().contains("剩余名额 1/1 人"));
        assertEquals(7, pages.size());
    }

    @Test void obsoleteTaskAndButtonsCannotReplaceTheNewDetailOrReadAnExpiredSeat() {
        open(0, -1);
        String stale = token();
        open(0, 1);
        String current = token();
        terminal.press(owner, stale);
        assertEquals(0, clicks);
        feet = EAST;
        access = new RaidExits.Access(8000, true);
        poll();
        assertEquals(3, pages.size());
        assertTrue(text().contains("当前余额 ◈8000") && text().contains("已在圈内"));
        assertEquals(current, token());
        int before = reads;
        valid = false;
        poll();
        terminal.press(owner, current);
        poll();
        assertEquals(before, reads);
        assertEquals(0, clicks);
        assertEquals(0, closed);
    }

    @Test void openingAndClosingAChestBetweenSamplesRetiresThePagePermanently() {
        open(0, 2);
        String stale = token();
        assertTrue(owner.openInventory(new Inventory(InventoryType.CHEST_1_ROW, "搜箱")));
        owner.closeInventory();
        now += 20;
        poll();
        terminal.press(owner, stale);
        assertEquals(1, reads);
        assertEquals(1, pages.size());
        assertEquals(0, clicks);
        assertEquals(0, closed);
    }
}
