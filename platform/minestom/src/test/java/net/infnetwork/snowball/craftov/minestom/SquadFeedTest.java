package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.loot.LootPickups.Find;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class SquadFeedTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private final SquadFeed feed = new SquadFeed(CATALOG);

    private static String plain(SquadFeed.Notice line) { return plain(line.chat()); }

    private static String plain(Component line) {
        var text = new StringBuilder(((TextComponent) line).content());
        for (var child : line.children()) text.append(plain(child));
        return text.toString();
    }

    @Test void rareFindsUseOneOrderedLinePerClickWithoutPrivateKeys() {
        var picks = List.of(new Find("screws", "roll:1"), new Find("gold_bar", "roll:2"),
                new Find("master_chip", "uid:private"), new Find("gold_bar", "roll:3"));
        var line = feed.found(1, "<昵称>", picks);
        assertEquals("队友 <昵称> 找到了 金条、机密主控芯片", plain(line));
        assertEquals("找到机密主控芯片等2种", line.summary());
        assertEquals(0xff4d4d, line.color());
        assertEquals(0xffc23d, line.chat().children().get(1).color().value());
        assertEquals(0xff4d4d, line.chat().children().getLast().color().value());
        assertNull(feed.found(1, "其他队友", picks));
        assertNotNull(feed.found(1, "同名新物资", List.of(new Find("gold_bar", "roll:4"))));
    }

    @Test void distinctSquadsAndRaidsDoNotShareNotices() {
        var picks = List.of(new Find("pocket_watch", "uid:one"));
        assertNotNull(feed.found(1, "A", picks));
        assertNull(feed.found(1, "B", picks));
        assertNotNull(feed.found(2, "C", picks));
        assertNotNull(new SquadFeed(CATALOG).found(1, "A", picks));
    }

    @Test void excludeOrdinaryUnknownAndEvenGoldAmmo() {
        assertEquals("GOLD", CATALOG.quality("ammo_308_m61"));
        assertNull(feed.found(1, "A", List.of(new Find("unknown", "a"), new Find("screws", "b"),
                new Find("urine_purifier", "c"), new Find("ammo_308_m61", "d"))));
    }

    @Test void onlySuccessfulReentryRearmsTheDisconnectNotice() {
        var link = new SquadFeed.Link();
        assertNull(link.returned("A"));
        assertEquals("队友 A 已断线，等待重连", plain(link.disconnected("A")));
        assertNull(link.disconnected("A"));
        assertEquals("队友 A 已重连，返回行动", plain(link.returned("A")));
        assertNull(link.returned("A"));
        assertNotNull(link.disconnected("A"));
        assertEquals("队友 A 失去联络", plain(link.lost("A", true)));
        assertNull(link.lost("A", true));
        assertNull(link.disconnected("A"));
        assertNull(link.returned("A"));
    }

    @Test void immediateLossDoesNotAnnounceAReconnectWindow() {
        var link = new SquadFeed.Link();
        assertEquals("队友 A 断线后阵亡", plain(link.lost("A", false)));
        assertNull(link.disconnected("A"));
        assertNull(link.lost("A", true));
    }
}
