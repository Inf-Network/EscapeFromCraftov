package net.infnetwork.snowball.craftov.client;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.client.InfSession.Phase.*;
import static org.junit.jupiter.api.Assertions.*;

/** Use real command trees and wire frames without starting a client or a proxy. */
final class BackendSessionTest {
    private static final byte[] FRAME = new HudFrame(400, 75, 50, 0, 0, 0, 12, 64, 25, 1,
            "试验场", "出口", "", "", "", List.of()).encode();
    private final BackendSession<Object> backend = new BackendSession<>();
    private final InfSession session = backend.session;
    private final HudMotion hud = backend.hud;
    private final Object handler = new Object();
    private final MenuKeys keys = new MenuKeys();

    private static CommandDispatcher<Object> tree(String... roots) {
        var tree = new CommandDispatcher<Object>();
        for (var name : roots) tree.register(LiteralArgumentBuilder.literal(name));
        return tree;
    }

    private void state(int phase) {
        session.state(phase);
        hud.phase(session.phase(), 1);
    }

    private void enable(CommandDispatcher<?> commands) {
        assertTrue(backend.hello(1, commands));
        state(2);
        session.offerLayout(1);
        assertEquals(1, session.layoutHint(180));
        assertTrue(hud.offer(1, 2));
        assertEquals(-1, hud.receive(FRAME, 3));
        assertNotNull(hud.current(4));
        assertTrue(backend.editorActive(backend.generation()));
    }

    private void inactive() {
        // Late state, offers and frames alone must never revive a departed backend.
        state(2);
        session.offerLayout(1);
        assertNull(session.phase());
        assertEquals(-1, session.layoutHint(240));
        assertFalse(hud.enabled());
        assertNull(hud.current(5));
        assertFalse(hud.offer(1, 6));
        assertEquals(-1, hud.receive(FRAME, 2_000_000_000L));
        assertFalse(backend.account().canRegister());
        assertNull(keys.poll(session.phase(), true, true, false, MenuKeys.EditorInput.NONE, false, false));
        assertNull(keys.poll(session.phase(), true, false, true, MenuKeys.EditorInput.NONE, false, false));
        assertNull(keys.poll(session.phase(), true, false, false, new MenuKeys.EditorInput(true, false), true, false));
    }

    @Test void sameHandlerBackendSwitchCannotReplayPendingPrivateNotices() {
        backend.join(handler);
        var commands = tree("cv", "craftov");
        enable(commands);
        var notice = new net.infnetwork.snowball.craftov.core.hud.NoticeFrame("甲", "已断线", 0xF2C94C, 100);
        hud.receive(HudNoticesTest.snapshot(0, 0), 4);
        assertTrue(hud.receiveNotice(notice.encode(), 5, row -> fail()));
        assertEquals(1, hud.notices(6).size());
        backend.observe(tree("hub"));
        assertFalse(hud.enabled());
        hud.flushNotices(500_000_000L, row -> fail());
        assertTrue(hud.receiveNotice(notice.encode(), 500_000_001L, row -> fail()));
        backend.observe(commands);
        enable(commands);
        hud.receive(HudNoticesTest.snapshot(0, 0), 600_000_000L);
        assertTrue(hud.notices(600_000_001L).isEmpty());
    }

    @Test void practiceLabelsExpireOnBackendChangeAndDisconnectWithoutChangingRaidAccess() {
        backend.join(handler);
        var commands = tree("craftov");
        assertTrue(backend.hello(1, commands));
        state(0);
        session.practice(1);
        assertEquals("靶场", session.badgeLabel());
        assertTrue(hud.offer(1, 2));
        hud.receive(FRAME, 3);
        assertNull(hud.current(4));
        backend.observe(tree("hub"));
        session.practice(2);
        assertEquals("", session.badgeLabel());
        assertTrue(backend.hello(1, commands));
        state(0);
        assertEquals("大厅", session.badgeLabel());
        session.practice(2);
        backend.leave(handler);
        assertEquals("", session.badgeLabel());
        backend.join(new Object());
        assertTrue(backend.hello(1, commands));
        state(0);
        assertEquals("大厅", session.badgeLabel());
    }

    @Test void aPeerOnTheSamePlayHandlerClearsHudKeysFovLayoutAndEditorUntilFreshHello() {
        backend.join(handler);
        var craftov = tree("cv", "craftov", "sdz");
        enable(craftov);
        long opened = backend.generation();
        assertEquals(1f, session.smooth(1f, true, 1));
        assertTrue(session.smooth(.5f, true, 5_000_001) > .5f);
        assertEquals(MenuKeys.Action.BAG, keys.poll(session.phase(), true, false, true, MenuKeys.EditorInput.NONE, true, false));
        backend.observe(tree("server", "party", "help"));
        assertTrue(backend.owns(handler));
        assertEquals(.5f, session.smooth(.5f, true, 6_000_001));
        inactive();
        backend.observe(craftov);
        inactive();
        enable(craftov);
        assertFalse(backend.editorActive(opened));
        assertEquals(.75f, session.smooth(.75f, true, 7_000_001));
        state(0);
        assertEquals(MenuKeys.Action.STASH, keys.poll(session.phase(), true, false, true, MenuKeys.EditorInput.NONE, true, false));
    }

    @Test void delayedAndFilteredCommandTreesCanOnlyRevokeNeverEnable() {
        backend.join(handler);
        backend.observe(tree("cv"));
        inactive();
        enable(tree());
        backend.observe(tree("help"));
        assertEquals(RAID, session.phase());
        backend.observe(tree("cv"));
        backend.observe(tree("craftov"));
        backend.observe(tree("sdz"));
        assertEquals(RAID, session.phase());
        backend.observe(tree());
        inactive();
    }

    @Test void lateHelloAndStateOnTheSameHandlerCannotReviveMissingOrCollidingCommands() {
        for (var peer : List.of(tree("server"), tree("cv", "server"))) {
            backend.join(handler);
            enable(tree("cv", "craftov", "sdz"));
            backend.observe(peer);
            inactive();
            assertFalse(backend.hello(1, peer));
            inactive();
            backend.join(handler);
            assertFalse(backend.hello(1, peer));
            inactive();
            var returned = tree("craftov", "cv");
            backend.observe(returned);
            inactive();
            enable(returned);
            backend.leave(handler);
        }
        backend.join(new Object());
        enable(tree());
    }

    @Test void unchangedPlayAndRefreshedAliasesSurviveEntryRespawnAndLongLobbyIdle() {
        backend.join(handler);
        var craftov = tree("craftov", "cv");
        enable(craftov);
        long opened = backend.generation();
        backend.observe(craftov);
        backend.observe(tree("sdz", "cv", "server"));
        assertTrue(backend.editorActive(opened));
        assertNotNull(hud.current(5));
        for (int phase : new int[]{0, 1, 4, 2, 3, 0}) {
            state(phase);
            backend.observe(tree("party", "craftov"));
            assertEquals(opened, backend.generation());
            assertEquals(-1, session.layoutHint(180));
        }
        assertNull(hud.current(120_000_000_000L));
        assertEquals(LOBBY, session.phase());
        assertTrue(hud.enabled());
        assertTrue(backend.account().canRegister());
        assertEquals(MenuKeys.Action.TERMINAL, keys.poll(session.phase(), true, true, false, MenuKeys.EditorInput.NONE, true, false));
        state(2);
        assertEquals(1, hud.receive(FRAME, 120_000_000_001L));
    }

    @Test void repeatJoinAndReconfigurationEndOldSessionButStaleDisconnectDoesNotEndTheNewOne() {
        backend.join(handler);
        enable(tree("cv"));
        long opened = backend.generation();
        backend.join(handler);
        inactive();
        enable(tree("cv"));
        assertFalse(backend.editorActive(opened));
        backend.leave(handler);
        assertFalse(backend.owns(handler));
        inactive();
        Object replacement = new Object();
        backend.join(replacement);
        enable(tree("cv"));
        backend.leave(handler);
        assertTrue(backend.owns(replacement));
        assertFalse(backend.owns(handler));
        assertEquals(RAID, session.phase());
        assertNotNull(hud.current(5));
    }

    @Test void aConfigurationListenerOrAClosedSocketRevokesPlayEvenWithoutAFabricStartEvent() {
        for (boolean connected : new boolean[]{true, false}) {
            backend.join(handler);
            enable(tree("cv"));
            assertTrue(backend.playing(handler, handler, true));
            assertFalse(backend.playing(handler, connected ? new Object() : handler, connected));
            assertNull(backend.owner());
            assertFalse(backend.hello(1, tree("cv")));
            inactive();
            var replacement = new Object();
            backend.join(replacement);
            enable(tree("cv"));
            assertFalse(backend.playing(handler, handler, false));
            assertTrue(backend.playing(replacement, replacement, true));
            assertEquals(RAID, session.phase());
        }
    }

    @Test void unsupportedHelloRevokesRegistrationAndLegacyPhasesDoNotNeedLayoutOrHud() {
        backend.join(handler);
        enable(tree("cv"));
        assertFalse(backend.hello(0, tree("cv")));
        inactive();
        assertFalse(backend.hello(1, tree()));
        backend.join(new Object());
        assertTrue(backend.hello(1, tree()));
        state(1);
        assertEquals(QUEUE, session.phase());
        assertEquals(-1, session.layoutHint(180));
        assertFalse(hud.enabled());
        assertTrue(backend.account().canRegister());
    }

    @Test void forwardedIdentityMustBeConfirmedAgainAndConflictsStayRejected(@TempDir Path root) {
        var launcher = UUID.randomUUID();
        var direct = DeviceRegistration.forServer(root, "play.example.org:26186", launcher, true);
        UUID account = UUID.randomUUID();
        var hint = ByteBuffer.allocate(17).put((byte) 1).putLong(account.getMostSignificantBits())
                .putLong(account.getLeastSignificantBits()).array();
        backend.join(handler);
        // A directly enrolled legacy server can send a challenge before any presentation handshake.
        assertSame(direct, backend.account().resolve(direct, launcher));
        backend.account().accept(hint);
        assertEquals(account, backend.account().resolve(direct, launcher).player());
        assertFalse(backend.account().canRegister());
        enable(tree("cv"));
        backend.observe(tree("peer"));
        assertNull(backend.account().resolve(direct, launcher));
        assertFalse(backend.account().canRegister());
        backend.account().accept(hint);
        assertEquals(account, backend.account().resolve(direct, launcher).player());
        assertFalse(backend.account().canRegister());
        enable(tree("craftov"));
        assertTrue(backend.account().canRegister());
        backend.observe(tree("peer"));
        hint[1] ^= 1;
        backend.account().accept(hint);
        backend.join(handler);
        enable(tree("craftov", "cv"));
        assertFalse(backend.account().canRegister());
        assertNull(backend.account().resolve(direct, launcher));
    }
}
