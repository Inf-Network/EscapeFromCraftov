package net.infnetwork.snowball.craftov.client;

import org.jspecify.annotations.Nullable;

/** Per-connection presentation only. The server owns every phase change. */
final class InfSession {
    private static final int SIX_ROW_HEIGHT = 222;

    enum Phase {
        LOBBY("大厅", 0xFF70E6CE), QUEUE("排队", 0xFFF2C94C),
        RAID("局内", 0xFFFF9566), EXTRACTING("撤离中", 0xFF94EE8B);

        final String label;
        final int color;

        Phase(String label, int color) {
            this.label = label;
            this.color = color;
        }
    }

    private boolean negotiated;
    private @Nullable Phase phase;
    private String lobbyLabel = Phase.LOBBY.label;
    private boolean layoutEnabled;
    private boolean iconsReported;
    private int lastLayout = -1;
    private @Nullable Object cameraPlayer, cameraLevel;
    private float cameraTarget = Float.NaN;
    private long sampledAt;
    private long lastFrame;
    private double modifier, velocity;

    void reset() {
        negotiated = false;
        phase = null;
        lobbyLabel = Phase.LOBBY.label;
        layoutEnabled = false;
        iconsReported = false;
        lastLayout = -1;
        clearCamera();
    }

    boolean hello(int version) {
        reset();
        negotiated = version == 1;
        return negotiated;
    }

    boolean negotiated() { return negotiated; }

    void state(int id) {
        if (!negotiated) return;
        lobbyLabel = Phase.LOBBY.label;
        phase = switch (id) {
            case 0 -> Phase.LOBBY;
            case 1 -> Phase.QUEUE;
            case 2 -> Phase.RAID;
            case 3 -> Phase.EXTRACTING;
            default -> null;
        };
        if (phase == null) clearCamera();
    }

    @Nullable Phase phase() {
        return phase;
    }

    // Only the badge changes. Camera, menus and the HUD stream keep their v1 phase.
    void practice(int mode) {
        if (phase != Phase.LOBBY) return;
        switch (mode) {
            case 0 -> lobbyLabel = Phase.LOBBY.label;
            case 1 -> lobbyLabel = "靶场";
            case 2 -> lobbyLabel = "训练";
        }
    }

    String badgeLabel() {
        return phase == null ? "" : phase == Phase.LOBBY ? lobbyLabel : phase.label;
    }

    static boolean needsCompact(int guiHeight) { return guiHeight > 0 && guiHeight < SIX_ROW_HEIGHT; }

    boolean reportIcons() {
        if (phase == null || iconsReported) return false;
        iconsReported = true;
        return true;
    }

    void offerLayout(int version) {
        // A phase can only be confirmed after this connection's successful hello.
        layoutEnabled = phase != null && version == 1;
    }

    /** Return just the fit bit, or -1 when no update is due. Repeated offers must not undo a manual choice. */
    int layoutHint(int guiHeight) {
        if (!layoutEnabled || phase == null || guiHeight <= 0) return -1;
        int compact = needsCompact(guiHeight) ? 1 : 0;
        if (compact == lastLayout) return -1;
        lastLayout = compact;
        return compact;
    }

    // A respawn or dimension transfer may replace the local player or world without a frame
    // in between. Do not carry an old target, or its velocity, into the replacement world.
    boolean cameraOwner(@Nullable Object player, @Nullable Object level, boolean localFirstPerson) {
        if (phase == null || !localFirstPerson || player == null || level == null) {
            clearCamera();
            return false;
        }
        if (player != cameraPlayer || level != cameraLevel) {
            clearCamera();
            cameraPlayer = player;
            cameraLevel = level;
        }
        return true;
    }

    private void clearCamera() {
        cameraPlayer = null;
        cameraLevel = null;
        clearMotion();
    }

    private void clearMotion() {
        cameraTarget = Float.NaN;
        lastFrame = 0;
    }

    // The target already includes the local player's FOV Effects setting. Vanilla keeps its own
    // half-step history for every other view, including spectator cameras and third person.
    void cameraTick(float target, boolean localFirstPerson, long now) {
        if (phase == null || !localFirstPerson || !Float.isFinite(target)) {
            clearCamera();
            return;
        }
        float next = Math.clamp(target, .1f, 1.5f);
        if (!Float.isFinite(cameraTarget) || now < sampledAt || now - sampledAt > 250_000_000L) {
            clearMotion();
            smooth(next, true, now);
        } else if (cameraTarget != next) {
            // End the previous interval at the tick boundary. Otherwise a slow frame charges its
            // entire duration to a target that may only have arrived a millisecond ago.
            smooth(cameraTarget, true, now);
        }
        cameraTarget = next;
        sampledAt = now;
    }

    float cameraFrame(float vanilla, boolean localFirstPerson, long now) {
        if (!localFirstPerson || phase == null || !Float.isFinite(cameraTarget)
                || now < sampledAt || now - sampledAt > 250_000_000L) {
            clearCamera();
            return vanilla;
        }
        return smooth(cameraTarget, true, now);
    }

    float smooth(float target, boolean firstPerson, long now) {
        if (phase == null || !firstPerson) {
            lastFrame = 0;
            return target;
        }
        // Exact critically damped step. Preserve the speed through intermediate render samples,
        // but discard momentum that would widen the view immediately after reversing direction.
        long elapsed = now - lastFrame;
        if (lastFrame == 0 || elapsed < 0 || elapsed > 250_000_000L || !Float.isFinite(target)) {
            modifier = target;
            velocity = 0;
        } else if (elapsed > 0) {
            double dt = elapsed * 1e-9;
            double frequency = 66.0;
            double offset = modifier - target;
            if (velocity * offset >= 0) velocity = 0;
            double slope = velocity + frequency * offset;
            double decay = Math.exp(-frequency * dt);
            double next = (offset + slope * dt) * decay;
            if (next * offset <= 0) {
                modifier = target;
                velocity = 0;
            } else {
                modifier = target + next;
                velocity = (velocity - frequency * slope * dt) * decay;
            }
        }
        lastFrame = Float.isFinite(target) ? now : 0;
        return (float) modifier;
    }
}
