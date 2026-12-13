package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.minestom.server.entity.Player;

/** Presentation capability for one connection. It never grants competition or account privileges. */
final class ClientLink {
    enum Phase {
        LOBBY(0), QUEUED(1), RAID(2), EXTRACTING(3);
        final byte code;
        Phase(int code) { this.code = (byte) code; }
    }

    private boolean enhanced;
    private boolean hudEnabled;
    private long deadline;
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
        // Keep hello/state v1 intact. Older clients simply ignore this optional offer.
        player.sendPluginMessage("craftov:hud_offer", new byte[]{HudFrame.VERSION});
    }

    void acknowledge(int version, long now) {
        if (!enhanced) return;
        hudEnabled = version == HudFrame.VERSION;
        deadline = 0;
        if (hudEnabled && inRaid()) deadline = now + 60;
    }

    private boolean inRaid() {
        return phase == Phase.RAID || phase == Phase.EXTRACTING;
    }

    boolean drawsHud(long now) {
        if (!hudEnabled || !inRaid()) return false;
        if (deadline == 0) deadline = now + 60;
        if (now >= deadline) hudEnabled = false;
        return hudEnabled;
    }

    void update(Player player, Phase next) {
        if (phase == next) return;
        phase = next;
        if (!inRaid()) deadline = 0;
        if (enhanced) send(player);
    }

    private void send(Player player) {
        player.sendPluginMessage("craftov:state", new byte[]{phase.code});
    }
}
