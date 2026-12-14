package net.infnetwork.snowball.craftov.client;

import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.UUID;

/** Binds one PLAY connection to its forwarded account until disconnect. */
final class AccountBinding {
    private @Nullable UUID account;
    private boolean invalid;
    private boolean ready;

    void backendReady() { ready = true; }

    boolean canRegister() { return ready && !invalid; }

    void accept(byte[] message) {
        if (invalid) return;
        if ((ready && account == null) || message.length != 17 || message[0] != 1) {
            invalid = true;
            return;
        }
        var buffer = ByteBuffer.wrap(message, 1, 16);
        var id = new UUID(buffer.getLong(), buffer.getLong());
        if (id.equals(new UUID(0, 0)) || account != null && !account.equals(id)) invalid = true;
        else account = id;
    }

    @Nullable DeviceRegistration resolve(@Nullable DeviceRegistration direct, UUID launcher) {
        if (invalid || direct == null) return null;
        return account == null ? direct : direct.forwarded(account, launcher);
    }
}
