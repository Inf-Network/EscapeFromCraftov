package net.infnetwork.snowball.craftov.minestom.hud;

import net.infnetwork.snowball.craftov.minestom.pack.PackService;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class DefeatBadgeTest {
    @Test void hidingTheFallbackForEnhancedHudKeepsTheStreakUntilTheSessionEnds() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var sounds = new ArrayList<Sound>();
        var viewer = new Player(new PlayerConnection() {
            @Override public void sendPacket(SendablePacket packet) {}
            @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
        }, new GameProfile(UUID.randomUUID(), "Unpacked")) {
            @Override public void playSound(Sound sound) { sounds.add(sound); }
        };
        var hud = new RaidHud(new PackService(), false);
        hud.beginTick(100);
        hud.confirmed(viewer);
        hud.beginTick(105);
        hud.hide(viewer);
        hud.beginTick(110);
        hud.confirmed(viewer);
        hud.clear(viewer);
        hud.beginTick(115);
        hud.confirmed(viewer);
        hud.clear(viewer);
        assertEquals(List.of(1, 2, 1).stream().map(tier -> new DefeatBadge(tier, 0).sound(false)).toList(), sounds);
    }

    @Test void theBadgeFadesIndependentlyOfTheChainAndMarker() {
        var badge = DefeatBadge.next(null, 100);
        assertTrue(badge.visible(150));
        assertFalse(badge.visible(151));
        assertTrue(badge.faded(149, 152));
        assertFalse(badge.faded(151, 153));
        assertFalse(badge.expired(220));
        assertTrue(badge.expired(221));
        assertEquals(2, DefeatBadge.next(badge, 220).count());
        assertEquals(1, DefeatBadge.next(badge, 221).count());
        var hit = RaidOverlay.EMPTY.render(null, HitMarker.DEFEAT, 0, badge);
        var after = RaidOverlay.EMPTY.render(null, null, 0, badge);
        assertTrue(hit.toString().contains("popup_craftov_hit_kill_image"));
        assertFalse(after.toString().contains("popup_craftov_hit_kill_image"));
        assertTrue(PlainTextComponentSerializer.plainText().serialize(after).contains("击败"));
    }

    @Test void theSixthSoundRepeatsButTheDisplayedCountKeepsGrowing() {
        DefeatBadge previous = null;
        int count = 0;
        for (var label : new String[]{"击败", "双杀", "三杀", "四杀", "五杀", "6 连杀 · 无人能挡", "7 连杀 · 无人能挡"}) {
            var badge = DefeatBadge.next(previous, 100 + count);
            previous = badge;
            assertEquals(++count, badge.count());
            assertEquals("craftov:kill." + Math.min(6, count), badge.sound(true).name().asString());
            assertEquals("minecraft", badge.sound(false).name().namespace());
            var frame = RaidOverlay.EMPTY.render(null, null, 0, badge);
            assertTrue(PlainTextComponentSerializer.plainText().serialize(frame).contains(label));
        }
    }
}
