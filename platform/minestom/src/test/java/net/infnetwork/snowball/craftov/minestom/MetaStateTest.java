package net.infnetwork.snowball.craftov.minestom;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;

final class MetaStateTest {
    static byte[] reply(byte[] hello, String nick) throws IOException {
        assertEquals(1, hello[0]);
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeByte(0x81);
            out.writeLong(ByteBuffer.wrap(hello).getLong(1));
            out.writeUTF("Original");
            out.writeUTF(nick);
            out.writeUTF("display-only");
            out.writeBoolean(true);
        }
        return bytes.toByteArray();
    }

    @Test void onlyTheCurrentRequestMaySetOrClearTheCosmeticName() throws IOException {
        var state = new MetaState();
        var earlier = state.hello(1);
        var latest = state.hello(2);
        assertFalse(state.accept(reply(earlier, "Old"), 3));
        assertEquals("Account", state.name("Account"));
        assertTrue(state.accept(reply(latest, "阿白"), 4));
        assertFalse(state.accept(reply(latest, "Repeat"), 5));
        assertEquals("阿白", state.name("Account"));
        assertTrue(state.accept(reply(state.hello(6), ""), 7));
        assertEquals("Account", state.name("Account"));
    }

    @Test void disconnectTimeoutOrControlTextCannotChangeTheNextSession() throws IOException {
        var initial = new MetaState();
        byte[] query = initial.hello(1);
        byte[] state = reply(query, "Player");
        assertFalse(new MetaState().accept(state, 2));
        assertFalse(initial.accept(state, 101));
        for (String bad : new String[]{"x\ny", "§aTest", "two words", "too_long_123456789"}) {
            assertFalse(initial.accept(reply(initial.hello(200), bad), 201));
        }
        assertEquals("Original", initial.name("Original"));
    }
}
