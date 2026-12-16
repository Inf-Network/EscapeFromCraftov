package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.infnetwork.snowball.craftov.core.hud.NoticeFrame;
import net.minestom.server.entity.Player;

/** Presentation capability for one connection. It never grants competition or account privileges. */
final class ClientLink {
    enum Phase {
        // INF 1.x clears the previous HUD for a non-interactive phase and resumes on RAID.
        LOBBY(0), QUEUED(1), RAID(2), EXTRACTING(3), ENTRY(4);
        final byte code;
        Phase(int code) { this.code = (byte) code; }
    }

    // A display-only refinement of v1 LOBBY, never a raid or a HUD lease.
    enum PracticeBadge {
        NONE(0), RANGE(1), TRAINING(2);
        final byte code;
        PracticeBadge(int code) { this.code = (byte) code; }
    }

    private boolean enhanced;
    private boolean validStateSent;
    // The highest confirmed frame format on this connection. Zero means no HUD lease.
    private int hudVersion;
    private boolean hand, notices, noticeReady;
    private boolean retryOnDeploy;
    private long deadline;
    private Phase phase = Phase.LOBBY;
    private PracticeBadge practice = PracticeBadge.NONE;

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
        // A delayed hello may arrive after the transfer into the private instance.
        if (practice != PracticeBadge.NONE) sendPractice(player);
        if (phase == Phase.ENTRY) {
            // A client without a recognized phase cannot yet acknowledge HUD frames.
            retryOnDeploy = true;
            return;
        }
        // Keep hello/state v1 intact. Older clients simply ignore this optional offer.
        player.sendPluginMessage("craftov:hud_offer", new byte[]{HudFrame.VERSION});
    }

    void acknowledge(int version, long now) {
        if (!enhanced || retryOnDeploy) return;
        // A late renewal may arrive before the next display tick observes the timeout.
        if (version != HudFrame.VERSION || deadline != 0 && now >= deadline) hand = notices = noticeReady = false;
        // A renewal always uses v1, even when the client is displaying v2 or v3.
        if (version != HudFrame.VERSION) hudVersion = 0;
        else if (!hudEnabled()) hudVersion = HudFrame.VERSION;
        deadline = hudEnabled() && inRaid() ? now + 60 : 0;
    }

    void capabilities(int version) {
        if (!enhanced || !hudEnabled()) return;
        if (version != HudFrame.DETAILED) {
            hudVersion = HudFrame.VERSION;
            hand = notices = noticeReady = false;
        } else if (!detailed()) hudVersion = HudFrame.DETAILED;
    }

    void conditionCapabilities(int version) {
        if (!enhanced || !detailed()) return;
        hudVersion = version == 1 ? HudFrame.CONDITION : HudFrame.DETAILED;
        if (!conditionEnabled()) hand = notices = noticeReady = false;
    }

    void handCapabilities(int version) {
        hand = enhanced && conditionEnabled() && version == 1;
    }

    void noticeCapabilities(int version) {
        notices = enhanced && conditionEnabled() && version == NoticeFrame.VERSION;
        if (!notices) noticeReady = false;
    }

    void sentHud(boolean down) {
        noticeReady = notices && inRaid() && conditionEnabled() && !down;
    }

    boolean notice(Player player, String sender, String message, int color, int ticks, long now) {
        if (!notices || !noticeReady || !drawsHud(player, now)) return false;
        try {
            player.sendPluginMessage("craftov:notice", new NoticeFrame(sender, message, color, ticks).encode());
            return true;
        } catch (IllegalArgumentException unsupported) {
            // A long or formatted name can still use the original chat component.
            return false;
        }
    }

    private boolean hudEnabled() { return hudVersion != 0; }
    boolean detailed() { return hudVersion >= HudFrame.DETAILED; }
    boolean conditionEnabled() { return hudVersion == HudFrame.CONDITION; }
    boolean drawsHand() { return hand && conditionEnabled() && inRaid(); }

    boolean acceptsFocusEnd() {
        return enhanced && validStateSent && (inRaid() || phase == Phase.LOBBY && practice != PracticeBadge.NONE);
    }

    private boolean inRaid() {
        return phase == Phase.RAID || phase == Phase.EXTRACTING;
    }

    boolean drawsHud(Player player, long now) {
        if (!hudEnabled() || !inRaid()) return false;
        if (deadline == 0) deadline = now + 60;
        if (now >= deadline) stopHud(player);
        return hudEnabled();
    }

    void stopHud(Player player) {
        if (!hudEnabled()) return;
        hudVersion = 0;
        hand = notices = noticeReady = false;
        retryOnDeploy = true;
        // The v1 client clears its last frame on an unsupported offer, without acknowledging it.
        player.sendPluginMessage("craftov:hud_offer", new byte[]{0});
    }

    void practice(Player player, PracticeBadge badge) {
        if (phase != Phase.LOBBY || practice == badge) return;
        practice = badge;
        if (enhanced) sendPractice(player);
    }

    private void sendPractice(Player player) {
        player.sendPluginMessage("craftov:practice", new byte[]{practice.code});
    }

    void update(Player player, Phase next) {
        // Returning from practice is LOBBY -> LOBBY on the original wire protocol.
        practice(player, PracticeBadge.NONE);
        if (phase == next) return;
        boolean entering = !inRaid() && next == Phase.RAID;
        if (enhanced && next == Phase.ENTRY && !hudEnabled()) retryOnDeploy = true;
        phase = next;
        noticeReady = false;
        if (!inRaid()) deadline = 0;
        if (enhanced) send(player);
        if (entering && retryOnDeploy && enhanced) {
            retryOnDeploy = false;
            // Do not leave an entire session in fallback after a single missed renewal.
            player.sendPluginMessage("craftov:hud_offer", new byte[]{HudFrame.VERSION});
        }
    }

    void layoutHint(Player player, int value) {
        if (validStateSent && (value == 0 || value == 1)) TerminalLayout.hint(player, value == 1);
    }

    static int iconVersion(byte[] message) {
        return message.length == 1 && (message[0] == 1 || message[0] == 2) ? message[0] : 0;
    }

    void enableIcons(Player player, int version) {
        // Icon support is independent of the HUD lease and the optional server pack.
        if (validStateSent && player instanceof SquadPlayer viewer) viewer.enableInfIcons(version);
    }

    private void send(Player player) {
        player.sendPluginMessage("craftov:state", new byte[]{phase.code});
        // Older INF clients ignore the offer. ENTRY has no matching phase on INF 1.x.
        if (!validStateSent && phase != Phase.ENTRY) {
            validStateSent = true;
            player.sendPluginMessage("craftov:layout_offer", new byte[]{1});
            player.sendPluginMessage("craftov:focus_offer", new byte[]{1});
        }
    }
}
