package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.entity.Player;

/** Presentation capability for one connection. It never grants competition or account privileges. */
final class ClientLink {
    enum Phase {
        LOBBY(0), QUEUED(1), RAID(2), EXTRACTING(3);
        final byte code;
        Phase(int code) { this.code = (byte) code; }
    }

    private boolean enhanced;
    private Phase phase = Phase.LOBBY;

    static boolean supported(byte[] message) {
        return message.length == 1 && message[0] == 1;
    }

    void offer(Player player) {
        player.sendPluginMessage("craftov:hello", new byte[]{1});
    }

    void accept(Player player) {
        if (enhanced) return;
        enhanced = true;
        send(player);
    }

    void update(Player player, Phase next) {
        if (phase == next) return;
        phase = next;
        if (enhanced) send(player);
    }

    private void send(Player player) {
        player.sendPluginMessage("craftov:state", new byte[]{phase.code});
    }
}
