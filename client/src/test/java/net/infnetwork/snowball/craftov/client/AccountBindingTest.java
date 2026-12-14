package net.infnetwork.snowball.craftov.client;

import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class AccountBindingTest {
    private final UUID account = UUID.randomUUID();
    private final UUID launcher = UUID.randomUUID();
    @TempDir Path root;

    private DeviceRegistration direct(UUID session) {
        return DeviceRegistration.forServer(root.resolve("inf-event"), "play.example.org:26186", session, true);
    }

    private static byte[] hint(UUID id) {
        return ByteBuffer.allocate(17).put((byte) 1).putLong(id.getMostSignificantBits())
                .putLong(id.getLeastSignificantBits()).array();
    }

    @Test void codecAcceptsExactlyOneVersionAndOneId() {
        var data = Unpooled.buffer();
        try {
            var bytes = hint(account);
            InfPayloads.Account.CODEC.encode(data, new InfPayloads.Account(bytes));
            assertEquals(17, data.readableBytes());
            assertArrayEquals(bytes, InfPayloads.Account.CODEC.decode(data).bytes());
            for (int n : new int[]{0, 16, 18, 4096}) {
                data.writeZero(n);
                assertEquals(0, InfPayloads.Account.CODEC.decode(data).bytes().length);
                assertFalse(data.isReadable());
            }
        } finally {
            data.release();
        }
    }

    @Test void sameLauncherAndAccountSurviveTwoProxySessions() throws Exception {
        var first = new AccountBinding();
        first.accept(hint(account));
        var registered = first.resolve(direct(UUID.randomUUID()), launcher);
        assertEquals(account, registered.player());
        assertNull(registered.publicKey());
        assertFalse(Files.exists(registered.directory()));
        String key = registered.register();
        var second = new AccountBinding();
        second.accept(hint(account));
        second.accept(hint(account));
        var returned = second.resolve(direct(UUID.randomUUID()), launcher);
        assertEquals(registered.file(), returned.file());
        assertEquals(key, returned.publicKey());
        assertEquals(key, returned.register());
        assertEquals(64, returned.prove(java.util.Arrays.copyOf(hint(account), 49)).length);
        assertNull(returned.prove(java.util.Arrays.copyOf(hint(launcher), 49)));
    }

    @Test void accountLauncherAndAddressAreAllPartOfTheBinding() throws Exception {
        var binding = new AccountBinding();
        var local = direct(UUID.randomUUID());
        binding.accept(hint(account));
        binding.resolve(local, launcher).register();
        assertNull(binding.resolve(local, UUID.randomUUID()).publicKey());
        assertNull(binding.resolve(null, launcher));
        assertNull(binding.resolve(DeviceRegistration.forServer(local.directory(), "other.example.org:26186",
                local.player(), true), launcher).publicKey());
        var other = new AccountBinding();
        other.accept(hint(UUID.randomUUID()));
        assertNull(other.resolve(local, launcher).publicKey());
        assertNull(local.publicKey());
        assertNull(direct(account).publicKey());
    }

    @Test void legacyRegistrationSurvivesAConsistentAccountMessage() throws Exception {
        var old = direct(account);
        String key = old.register();
        var binding = new AccountBinding();
        assertEquals(key, binding.resolve(old, account).publicKey());
        binding.accept(hint(account));
        assertEquals(key, binding.resolve(old, account).publicKey());
        assertEquals(key, binding.resolve(direct(UUID.randomUUID()), account).publicKey());
    }

    @Test void noRegistrationBeforeBackendConfirmationOrAfterALateIdentityChange() {
        var binding = new AccountBinding();
        assertFalse(binding.canRegister());
        binding.accept(hint(account));
        assertFalse(binding.canRegister());
        binding.backendReady();
        assertTrue(binding.canRegister());
        binding.accept(hint(account));
        assertTrue(binding.canRegister());
        binding.accept(hint(UUID.randomUUID()));
        assertFalse(binding.canRegister());
        var direct = new AccountBinding();
        direct.backendReady();
        assertTrue(direct.canRegister());
        direct.accept(hint(account));
        assertFalse(direct.canRegister());
        assertNull(direct.resolve(direct(account), launcher));
    }

    @Test void stableAndEphemeralConnectionIdsUseTheSameForwardedRegistration() throws Exception {
        var binding = new AccountBinding();
        binding.accept(hint(account));
        binding.backendReady();
        var permanent = binding.resolve(direct(account), launcher);
        var ephemeral = binding.resolve(direct(UUID.randomUUID()), launcher);
        assertEquals(permanent.file(), ephemeral.file());
        assertEquals(permanent.register(), ephemeral.publicKey());
        assertEquals(ephemeral.register(), permanent.publicKey());
        assertNull(direct(account).publicKey());
    }

    @Test void conflictingOrMalformedIdsDisableOnlyTheCurrentSession() {
        byte[] version = hint(account);
        version[0] = 2;
        for (byte[] invalid : new byte[][]{new byte[0], new byte[16], new byte[18], version,
                hint(new UUID(0, 0)), hint(UUID.randomUUID())}) {
            var binding = new AccountBinding();
            binding.accept(hint(account));
            binding.accept(invalid);
            binding.accept(hint(account));
            assertNull(binding.resolve(direct(account), launcher));
            assertNotNull(new AccountBinding().resolve(direct(account), launcher));
        }
    }
}
