package net.infnetwork.snowball.craftov.client;

import net.minecraft.client.multiplayer.resolver.ServerAddress;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

/** Each direct server address and player UUID has a separate, explicitly created key pair. */
record DeviceRegistration(Path directory, String endpoint, UUID player, @Nullable UUID localProfile) {
    private static final byte[] DOMAIN = "craftov/competition/v1\0".getBytes(StandardCharsets.US_ASCII);

    static @Nullable DeviceRegistration forServer(Path directory, String address, UUID player, boolean direct) {
        if (!direct || !ServerAddress.isValidAddress(address)) return null;
        ServerAddress parsed = ServerAddress.parseString(address);
        String host = parsed.getHost().toLowerCase(Locale.ROOT);
        if (host.isBlank() || parsed.getPort() < 1) return null;
        if (host.contains(":")) host = "[" + host + "]";
        return new DeviceRegistration(directory, host + ":" + parsed.getPort(), player, null);
    }

    DeviceRegistration forwarded(UUID account, UUID launcher) {
        // Existing direct keys remain in a separate namespace. A forwarded account
        // may be used by multiple local launcher profiles sharing one installation.
        // Never choose the namespace from the connection UUID: it can change on each login.
        return new DeviceRegistration(directory, endpoint, account, launcher.equals(account) ? null : launcher);
    }

    Path file() throws GeneralSecurityException {
        // Never interpolate a host supplied by the game into a path.
        String scope = localProfile == null ? endpoint : "forwarded/v1\0" + localProfile + "\0" + endpoint;
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(scope.getBytes(StandardCharsets.UTF_8));
        return directory.resolve(player + "-" + HexFormat.of().formatHex(hash) + ".infkey");
    }

    String register() throws IOException, GeneralSecurityException {
        String existing = publicKey();
        if (existing != null) return existing;
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] pub = pair.getPublic().getEncoded();
        byte[] secret = pair.getPrivate().getEncoded();
        byte[] body = ByteBuffer.allocate(4 + pub.length + secret.length).putInt(pub.length).put(pub).put(secret).array();
        try {
            PrivateFiles.create(file(), body);
        } finally {
            Arrays.fill(secret, (byte) 0);
            Arrays.fill(body, (byte) 0);
        }
        return Base64.getEncoder().encodeToString(pub);
    }

    @Nullable String publicKey() throws IOException, GeneralSecurityException {
        var pair = load();
        return pair == null ? null : Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
    }

    byte @Nullable [] prove(byte[] challenge) throws GeneralSecurityException, IOException {
        if (challenge.length != 49 || challenge[0] != 1) return null;
        ByteBuffer input = ByteBuffer.wrap(challenge, 1, 16);
        if (!player.equals(new UUID(input.getLong(), input.getLong()))) return null;
        KeyPair pair = load();
        if (pair == null) return null;
        Signature signature = Signature.getInstance("Ed25519");
        signature.initSign(pair.getPrivate());
        signature.update(DOMAIN);
        signature.update(challenge);
        return signature.sign();
    }

    private @Nullable KeyPair load() throws GeneralSecurityException, IOException {
        byte[] data = PrivateFiles.read(file());
        if (data == null) return null;
        try {
            if (data.length < 5) throw new IOException("Incomplete registration");
            int size = ByteBuffer.wrap(data).getInt();
            if (size < 1 || size >= data.length - 4) throw new IOException("Invalid registration");
            KeyFactory factory = KeyFactory.getInstance("Ed25519");
            var pub = factory.generatePublic(new X509EncodedKeySpec(Arrays.copyOfRange(data, 4, 4 + size)));
            var key = factory.generatePrivate(new PKCS8EncodedKeySpec(Arrays.copyOfRange(data, 4 + size, data.length)));
            return new KeyPair(pub, key);
        } finally {
            Arrays.fill(data, (byte) 0);
        }
    }
}
