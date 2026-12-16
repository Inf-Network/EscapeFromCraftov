package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.infnetwork.snowball.craftov.core.hud.NoticeFrame;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static net.infnetwork.snowball.craftov.client.InfSession.Phase.*;
import static org.junit.jupiter.api.Assertions.*;

final class HudNoticesTest {
    private static final long MS = 1_000_000;
    private final HudMotion hud = new HudMotion();
    private final List<NoticeFrame> chat = new ArrayList<>();

    private static NoticeFrame message(String name) {
        return new NoticeFrame(name, "已重连", 0x7FD1AE, 100);
    }

    static byte[] snapshot(int flags, int left) {
        var condition = new HudFrame.Condition(41, 88, 3, 4, 2, 0, 4, false);
        var details = new HudFrame.Detail("白鸮", "急救脉冲", 0, 10, List.of(), condition);
        return new HudFrame(500, 80, 60, flags, left, left == 0 ? 0 : 100,
                1, 65, 2, 1, "试验场", "常驻撤离点", "", "", "", List.of(), details).encode();
    }

    private void enable() {
        hud.phase(RAID, 0);
        assertTrue(hud.offer(1, 0));
        hud.receive(snapshot(0, 0), 0);
    }

    @Test void hiddenLinesReachChatOnlyOnceAndVisibleOnesNeverDo() {
        enable();
        var first = message("蓝");
        var second = message("白");
        assertTrue(hud.receiveNotice(first.encode(), 0, chat::add));
        assertTrue(hud.receiveNotice(second.encode(), 50 * MS, chat::add));
        hud.notices(60 * MS).getFirst().shown();
        hud.flushNotices(299 * MS, chat::add);
        assertTrue(chat.isEmpty());
        hud.flushNotices(300 * MS, chat::add);
        hud.flushNotices(600 * MS, chat::add);
        assertEquals(List.of(first), chat);
        assertEquals(second, hud.notices(600 * MS).getFirst().notice());
        for (int i = 1; i <= 5; i++) hud.receive(snapshot(0, 0), i * 1000 * MS);
        assertEquals(1, hud.notices(5050 * MS - 1).size());
        assertTrue(hud.notices(5050 * MS).isEmpty());
    }

    @Test void overflowOnlyForwardsUnseenRows() {
        enable();
        for (String name : List.of("A", "B", "C", "D")) hud.receiveNotice(message(name).encode(), 1, chat::add);
        assertEquals(List.of(message("A")), chat);
        var rows = hud.notices(2);
        assertEquals(List.of("D", "C", "B"), rows.stream().map(r -> r.notice().sender()).toList());
        rows.getLast().shown();
        hud.receiveNotice(message("E").encode(), 3, chat::add);
        assertEquals(List.of(message("A")), chat);
    }

    @Test void extractionPreservesFeedButDownLobbyAndLeaseLossClearIt() {
        enable();
        var bytes = message("甲").encode();
        hud.receiveNotice(bytes, 1, chat::add);
        hud.phase(EXTRACTING, 2);
        hud.receive(snapshot(0, 80), 3);
        assertEquals(1, hud.notices(4).size());
        hud.phase(RAID, 5);
        hud.receive(snapshot(HudFrame.DOWN, 0), 6, chat::add);
        assertEquals(List.of(message("甲")), chat);
        chat.clear();
        hud.receiveNotice(bytes, 7, chat::add);
        hud.receive(snapshot(0, 0), 8);
        assertTrue(hud.notices(9).isEmpty());
        hud.receiveNotice(bytes, 10, chat::add);
        hud.phase(LOBBY, 11);
        hud.phase(RAID, 12);
        hud.receive(snapshot(0, 0), 13);
        assertTrue(hud.notices(14).isEmpty());
        hud.receiveNotice(bytes, 15, chat::add);
        hud.receive(snapshot(0, 0), 2100 * MS);
        hud.flushNotices(2100 * MS, chat::add);
        assertTrue(chat.isEmpty());
        assertTrue(hud.notices(2100 * MS).isEmpty());
    }

    @Test void downBeforeFirstDrawForwardsOnlyPendingRowsInOrder() {
        enable();
        hud.receiveNotice(message("已显示").encode(), 0, chat::add);
        hud.notices(1).getFirst().shown();
        hud.receiveNotice(message("甲").encode(), 50 * MS, chat::add);
        hud.receiveNotice(message("乙").encode(), 100 * MS, chat::add);
        hud.receive(snapshot(HudFrame.DOWN, 0), 200 * MS, chat::add);
        hud.receive(snapshot(HudFrame.DOWN, 0), 250 * MS, chat::add);
        hud.flushNotices(500 * MS, chat::add);
        assertEquals(List.of(message("甲"), message("乙")), chat);
        assertTrue(hud.notices(500 * MS).isEmpty());
    }

    @Test void lateFrameGapUsesChatButNeverRevivesAnOldSession() {
        enable();
        var bytes = message("甲").encode();
        hud.receiveNotice(bytes, 2000 * MS, chat::add);
        assertEquals(List.of(message("甲")), chat);
        hud.receive(snapshot(0, 0), 2100 * MS, chat::add);
        assertTrue(hud.notices(2100 * MS).isEmpty());
        hud.phase(LOBBY, 2101 * MS);
        hud.phase(RAID, 2102 * MS);
        hud.receiveNotice(bytes, 2120 * MS, chat::add);
        hud.receive(snapshot(0, 0), 2140 * MS, chat::add);
        hud.flushNotices(2500 * MS, chat::add);
        hud.reset();
        hud.receiveNotice(bytes, 5000 * MS, chat::add);
        assertEquals(List.of(message("甲")), chat);
    }

    @Test void malformedExtensionReleasesOnlyTheNoticeStreamUntilAnotherOffer() {
        enable();
        assertFalse(hud.receiveNotice(new byte[]{0}, 1, chat::add));
        assertTrue(hud.enabled());
        assertNotNull(hud.current(2));
        hud.receiveNotice(message("甲").encode(), 3, chat::add);
        assertTrue(hud.notices(4).isEmpty());
        hud.offer(1, 5);
        hud.receive(snapshot(0, 0), 6);
        hud.receiveNotice(message("乙").encode(), 7, chat::add);
        assertEquals(1, hud.notices(8).size());
        hud.reset();
        hud.flushNotices(400 * MS, chat::add);
        assertTrue(chat.isEmpty());
    }
}
