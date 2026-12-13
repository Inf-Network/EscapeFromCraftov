package net.infnetwork.snowball.craftov.core.network;

import net.infnetwork.snowball.craftov.core.network.IdentityWire.Identity;
import net.infnetwork.snowball.craftov.core.network.IdentityWire.Request;
import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class IdentityWireTest {
    private final byte[] key = new SecureRandom().generateSeed(32);
    private final IdentityWire wire = new IdentityWire(key, "craftov-test");
    private final Request request = new Request(UUID.randomUUID(), UUID.randomUUID());
    private final Identity snapshot = new Identity("vip", "[队员] ", false);

    @Test void staffChannelsStaySeparateFromAdministratorStatus() {
        var verified = new Identity("group", "[VIP]", false,
                IdentityWire.Channel.BUILD.bit() | IdentityWire.Channel.STAFF.bit() | IdentityWire.MUTED);
        Identity received = wire.readReply(wire.reply(request, verified), request).orElseThrow();
        assertTrue(received.muted());
        assertTrue(received.allows(IdentityWire.Channel.BUILD));
        assertTrue(received.allows(IdentityWire.Channel.STAFF));
        assertFalse(received.allows(IdentityWire.Channel.ADMIN));
        assertFalse(received.admin());
        assertFalse(snapshot.allows(IdentityWire.Channel.BUILD));
    }

    @Test void bindsTheCurrentRequestAccountAndServer() {
        byte[] reply = wire.reply(request, snapshot);
        assertEquals(snapshot, wire.readReply(reply, request).orElseThrow());
        assertTrue(wire.readReply(reply, new Request(UUID.randomUUID(), request.nonce())).isEmpty());
        assertTrue(wire.readReply(reply, new Request(request.player(), UUID.randomUUID())).isEmpty());
        assertTrue(new IdentityWire(key, "other").readReply(reply, request).isEmpty());
        assertTrue(wire.readRequest(reply).isEmpty());
        assertEquals(request, wire.readRequest(wire.request(request)).orElseThrow());
    }

    @Test void noPrivilegesFromInvalidFrames() {
        assertThrows(IllegalArgumentException.class, () -> new IdentityWire(new byte[0], "craftov-test"));
        assertTrue(wire.readReply(new byte[0], request).isEmpty());
        assertTrue(wire.readReply(new byte[2049], request).isEmpty());
        byte[] reply = wire.reply(request, snapshot);
        reply[reply.length - 1] ^= 1;
        assertTrue(wire.readReply(reply, request).isEmpty());
    }
}
