package net.infnetwork.snowball.craftov.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class DeviceRegistrationTest {
    private static final UUID PLAYER = UUID.fromString("01234567-89ab-cdef-0123-456789abcdef");
    private static final String SERVER = "play.example.org:26186";
    @TempDir Path game;

    private DeviceRegistration device(String address) {
        return DeviceRegistration.forServer(game.resolve("inf-event"), address, PLAYER, true);
    }

    private static byte[] challenge() {
        return ByteBuffer.allocate(49).put((byte) 1).putLong(PLAYER.getMostSignificantBits())
                .putLong(PLAYER.getLeastSignificantBits()).putLong(1234).array();
    }

    @Test
    void aServerCannotEnrollThePlayer() throws Exception {
        var device = device(SERVER);
        assertNull(device.publicKey());
        assertNull(device.prove(challenge()));
        assertTrue(Files.notExists(device.directory()));
    }

    @Test
    void registrationSurvivesRestartAndProofMatchesTheWireContract() throws Exception {
        String key = device(SERVER).register();
        var reopened = device("PLAY.EXAMPLE.ORG:26186");
        assertEquals(key, reopened.register());
        assertEquals(key, reopened.publicKey());
        byte[] challenge = challenge();
        byte[] proof = reopened.prove(challenge);
        assertEquals(64, proof.length);
        var verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(
                new X509EncodedKeySpec(Base64.getDecoder().decode(key))));
        verifier.update("craftov/competition/v1".getBytes(StandardCharsets.US_ASCII));
        verifier.update((byte) 0);
        verifier.update(challenge);
        assertTrue(verifier.verify(proof));
        challenge[48] ^= 1;
        verifier.update("craftov/competition/v1\0".getBytes(StandardCharsets.US_ASCII));
        verifier.update(challenge);
        assertFalse(verifier.verify(proof));
    }

    @Test
    void endpointPlayerAndDirectLoginAreAllRequired() throws Exception {
        var device = device(SERVER);
        String key = device.register();
        assertNull(device("play.example.org:26187").prove(challenge()));
        assertNull(device("elsewhere.example.org:26186").prove(challenge()));
        assertNull(DeviceRegistration.forServer(game, SERVER, PLAYER, false));
        assertNull(DeviceRegistration.forServer(device.directory(), SERVER, UUID.randomUUID(), true).publicKey());
        assertNotEquals(key, device("play.example.org:26187").register());
        assertEquals("[::1]:26186", device("[::1]:26186").endpoint());
        assertNull(device("bad host:99999"));
    }

    @Test
    void directChallengeBeforeHelloDoesNotEnableTheHud() throws Exception {
        var device = device(SERVER);
        device.register();
        InfSession hud = new InfSession();
        assertEquals(64, device.prove(challenge()).length);
        hud.state(0);
        assertNull(hud.phase());
        assertTrue(hud.hello(1));
        hud.state(0);
        assertEquals(InfSession.Phase.LOBBY, hud.phase());
    }

    @Test
    void wrongUuidVersionAndLengthAreIgnored() throws Exception {
        var device = device(SERVER);
        device.register();
        for (int length : new int[]{0, 1, 48, 50}) {
            assertNull(device.prove(java.util.Arrays.copyOf(challenge(), length)));
        }
        for (int index : new int[]{0, 1, 16}) {
            byte[] message = challenge();
            message[index] ^= 1;
            assertNull(device.prove(message));
        }
    }

    @Test
    void corruptFilesAreNeverSilentlyReplaced() throws Exception {
        var device = device(SERVER);
        device.register();
        Files.write(device.file(), new byte[]{0});
        assertThrows(IOException.class, device::register);
        assertThrows(IOException.class, () -> device.prove(challenge()));
        assertEquals(1, Files.size(device.file()));
    }

    @Test
    void posixRegistrationRejectsSharedFilesAndLinks() throws Exception {
        assumeTrue(game.getFileSystem().supportedFileAttributeViews().contains("posix"));
        var device = device(SERVER);
        device.register();
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(device.directory())));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(device.file())));
        var other = device("play.example.org:26187");
        Files.createSymbolicLink(other.file(), device.file());
        assertThrows(IOException.class, other::register);
        assertThrows(IOException.class, () -> other.prove(challenge()));
        Files.setPosixFilePermissions(device.file(), PosixFilePermissions.fromString("rw-r--r--"));
        assertThrows(IOException.class, () -> device.prove(challenge()));
    }
}
