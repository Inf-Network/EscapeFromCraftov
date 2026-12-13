package net.infnetwork.snowball.craftov.minestom;

import org.jspecify.annotations.Nullable;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.SecureRandom;

/** Meta's authoritative nickname is presentation only. Never replace the profile or its UUID. */
final class MetaState {
    static final String CHANNEL = "meta:bridge";
    private static final SecureRandom RANDOM = new SecureRandom();
    private @Nullable Long nonce;
    private String nickname = "";
    private long expires;

    byte[] hello(long now) {
        nonce = RANDOM.nextLong();
        expires = now + 100;
        return ByteBuffer.allocate(9).put((byte) 1).putLong(nonce).array();
    }

    String name(String fallback) { return nickname.isEmpty() ? fallback : nickname; }

    boolean accept(byte[] payload, long now) {
        if (payload.length < 15 || payload.length > 2048 || nonce == null || now >= expires) return false;
        try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
            if (in.readUnsignedByte() != 129 || in.readLong() != nonce) return false;
            String original = in.readUTF();
            String name = in.readUTF();
            String rank = in.readUTF();
            if (in.available() == 1) in.readBoolean();
            if (in.available() != 0 || original.isBlank() || original.length() > 64 || rank.length() > 128
                    || name.length() > 16 || name.codePoints().anyMatch(c -> Character.isISOControl(c)
                    || Character.isWhitespace(c) || c == '§' || Character.getType(c) == Character.FORMAT)) return false;
            nonce = null;
            nickname = name;
            return true;
        } catch (IOException malformed) {
            return false;
        }
    }
}
