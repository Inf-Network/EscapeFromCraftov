package net.infnetwork.snowball.craftov.core.network;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

/** Per-backend, one-request permission snapshots for the current proxy connection. */
public final class IdentityWire {
    public static final String CHANNEL = "craftov:identity";
    private static final int TAG_BYTES = 32;
    private static final int MAX_PACKET = 2048;
    private final SecretKeySpec key;
    private final String server;

    public record Request(UUID player, UUID nonce) {}
    public enum Channel {
        ADMIN("trchat.admin", "Admin"), STAFF("trchat.staff", "Staff"), BUILD("trchat.build", "Build");
        public final String permission;
        public final String label;
        Channel(String permission, String label) { this.permission = permission; this.label = label; }
        public int bit() { return 1 << ordinal(); }
    }
    public static final int MUTED = 8;
    public record Identity(String group, String prefix, boolean admin, int chatFlags) {
        public Identity(String group, String prefix, boolean admin) { this(group, prefix, admin, 0); }
        public boolean allows(Channel channel) { return (chatFlags & channel.bit()) != 0; }
        public boolean muted() { return (chatFlags & MUTED) != 0; }
    }
    public record Reply(Request request, Identity identity) {}

    public IdentityWire(Path file, String server) throws IOException {
        this(Files.readAllBytes(file), server);
    }

    public IdentityWire(byte[] key, String server) {
        if (key.length != 32 || !server.matches("[a-zA-Z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("Expected a 32-byte Craftov bridge key and a backend name");
        }
        this.key = new SecretKeySpec(key, "HmacSHA256");
        this.server = server;
    }

    public byte[] request(Request request) { return encode(request, Optional.empty()); }
    public byte[] reply(Request request, Identity identity) { return encode(request, Optional.of(identity)); }

    public Optional<Request> readRequest(byte[] packet) {
        return decode(packet, false).map(Reply::request);
    }

    public Optional<Identity> readReply(byte[] packet, Request expected) {
        return decode(packet, true).filter(reply -> reply.request().equals(expected)).map(Reply::identity);
    }

    private byte[] encode(Request request, Optional<Identity> snapshot) {
        try {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            out.writeByte(1);
            out.writeBoolean(snapshot.isPresent());
            out.writeUTF(server);
            for (UUID id : new UUID[]{ request.player(), request.nonce() }) {
                out.writeLong(id.getMostSignificantBits());
                out.writeLong(id.getLeastSignificantBits());
            }
            if (snapshot.isPresent()) {
                Identity identity = snapshot.get();
                out.writeUTF(shortText(identity.group(), 64));
                out.writeUTF(shortText(identity.prefix(), 256));
                out.writeBoolean(identity.admin());
                if (identity.chatFlags() != 0) out.writeByte(identity.chatFlags());
            }
            out.write(tag(bytes.toByteArray()));
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String shortText(String text, int limit) {
        return text.codePoints().filter(c -> !Character.isISOControl(c)).limit(limit)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }

    private Optional<Reply> decode(byte[] packet, boolean response) {
        if (packet.length <= TAG_BYTES || packet.length > MAX_PACKET) return Optional.empty();
        int split = packet.length - TAG_BYTES;
        byte[] body = Arrays.copyOf(packet, split);
        if (!MessageDigest.isEqual(tag(body), Arrays.copyOfRange(packet, split, packet.length))) return Optional.empty();
        try (var data = new DataInputStream(new ByteArrayInputStream(body))) {
            if (data.readUnsignedByte() != 1 || data.readBoolean() != response || !server.equals(data.readUTF())) {
                return Optional.empty();
            }
            var query = new Request(new UUID(data.readLong(), data.readLong()), new UUID(data.readLong(), data.readLong()));
            var identity = response ? new Identity(data.readUTF(), data.readUTF(), data.readBoolean(),
                    data.available() == 0 ? 0 : data.readUnsignedByte()) : new Identity("", "", false);
            return data.available() == 0 ? Optional.of(new Reply(query, identity)) : Optional.empty();
        } catch (IOException malformed) {
            return Optional.empty();
        }
    }

    private byte[] tag(byte[] bytes) {
        try {
            var mac = Mac.getInstance(key.getAlgorithm());
            mac.init(key);
            return mac.doFinal(bytes);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
