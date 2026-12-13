package net.infnetwork.snowball.craftov.minestom;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class CompetitionTest {
    @Test void rosterRequiredWhenConfigured(@TempDir Path root) throws Exception {
        assertTrue(Competition.roster(null).isEmpty());
        var roster = root.resolve("enrolled");
        var publicKey = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic();
        var id = UUID.randomUUID();
        var key = Base64.getEncoder().encodeToString(publicKey.getEncoded());
        String entry = id + " " + key;
        for (String bad : new String[]{"", "# no accounts", id + " broken", entry + "\n" + entry,
                entry + "\n" + UUID.randomUUID() + " " + key}) {
            Files.writeString(roster, bad);
            assertThrows(IOException.class, () -> Competition.roster(roster.toString()));
        }
        Files.writeString(roster, "# Test event\n" + entry);
        assertEquals(publicKey, Competition.roster(roster.toString()).get(id));
    }

    @Test void eachConnectionRequiresItsOwnDeviceProof() throws Exception {
        var id = UUID.randomUUID();
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var ticket = Competition.Ticket.issue(id, pair.getPublic());
        var packet = ByteBuffer.wrap(ticket.challenge());
        assertEquals(1, packet.get());
        assertEquals(id, new UUID(packet.getLong(), packet.getLong()));
        assertEquals(32, packet.remaining());
        Signature signature = Signature.getInstance("Ed25519");
        signature.initSign(pair.getPrivate());
        signature.update("craftov/competition/v1\0".getBytes(StandardCharsets.US_ASCII));
        signature.update(ticket.challenge());
        var proof = signature.sign();
        assertTrue(ticket.matches(proof));
        assertFalse(Competition.Ticket.issue(id, pair.getPublic()).matches(proof));
        assertFalse(ticket.matches(new byte[]{1}));
        assertFalse(ticket.matches(new byte[64]));
    }
}
