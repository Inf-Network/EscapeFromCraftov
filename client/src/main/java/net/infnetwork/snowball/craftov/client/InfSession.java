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

    final FocusMotion focus = new FocusMotion();
    final HandPresentation hand = new HandPresentation(focus);
    private boolean negotiated;
    private @Nullable Phase phase;
    private int practice;
    private boolean layoutEnabled;
    private boolean iconsReported;
    private boolean releaseEnabled;
    private int heldSlot = -1;
    private int lastLayout = -1;
    private @Nullable Object cameraPlayer, cameraLevel;
    private float cameraTarget = Float.NaN;
    private long sampledAt;
    private long lastFrame;
    private double modifier, velocity;

    void reset() {
        negotiated = false;
        phase = null;
        practice = 0;
        layoutEnabled = false;
        iconsReported = false;
        releaseEnabled = false;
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
        boolean priorRaid = inRaid();
        var prior = phase;
        phase = switch (id) {
            case 0 -> Phase.LOBBY;
            case 1 -> Phase.QUEUE;
            case 2 -> Phase.RAID;
            case 3 -> Phase.EXTRACTING;
            default -> null;
        };
        if (phase == null) clearCamera();
        else if (prior != phase && !(priorRaid && inRaid())) clearHand();
        if (phase != Phase.LOBBY) practice = 0;
    }

    private boolean inRaid() { return phase == Phase.RAID || phase == Phase.EXTRACTING; }

    @Nullable Phase phase() {
        return phase;
    }

    // Practice shares the v1 lobby phase while keeping its own presentation lifetime.
    void practice(int mode) {
        if (phase != Phase.LOBBY || mode < 0 || mode > 2 || practice == mode) return;
        clearHand();
        practice = mode;
    }

    String badgeLabel() {
        if (phase == null) return "";
        if (phase != Phase.LOBBY) return phase.label;
        return switch (practice) {
            case 1 -> "靶场";
            case 2 -> "训练";
            default -> Phase.LOBBY.label;
        };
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

    void offerRelease(int version) {
        releaseEnabled = phase != null && version == 1;
        if (!releaseEnabled) heldSlot = -1;
    }

    int releaseEdge(int slot, boolean pressed) {
        int prior = heldSlot;
        heldSlot = -1;
        if (!releaseEnabled || !hasHandView() || slot < 0 || slot > 1) return -1;
        if (pressed) heldSlot = slot;
        else if (slot == prior) return slot;
        return -1;
    }

    private void clearHand() {
        heldSlot = -1;
        hand.clear();
    }

    boolean hasHandView() {
        return inRaid() || phase == Phase.LOBBY && practice != 0;
    }

    float previousView(long now) {
        return Float.isFinite(cameraTarget) ? focus.projection(cameraTarget, (float) modifier, now) : Float.NaN;
    }

    private void clearMotion() {
        clearHand();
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
            focus.retarget(cameraTarget, now);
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
        float shown = hand.frame(cameraTarget, now);
        if (!Float.isFinite(shown)) return smooth(cameraTarget, true, now);
        // Keep a single visible history. On an early reversal the ordinary filter must
        // resume from this frame, even if the return took less than one game tick.
        modifier = shown;
        lastFrame = now;
        velocity = 0;
        return shown;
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
