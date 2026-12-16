package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.core.hud.HandFrame;
import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.infnetwork.snowball.craftov.core.hud.NoticeFrame;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.List;
import java.util.function.Consumer;

/** Render-thread display state. Interpolation stops at the most recent server measurement. */
final class HudMotion {
    private static final long EXPIRES = 2_000_000_000L;
    private static final long RENEW = 1_000_000_000L;
    private boolean enabled, handEnabled, noticeEnabled;
    private final HudNotices feed = new HudNotices();
    private HandFrame hand = HandFrame.EMPTY;
    private @Nullable HudFrame frame;
    private long received, phaseChanged, renewed;
    private InfSession.@Nullable Phase phase;
    private float previousHp, previousStamina, previousProgress;

    boolean enabled() { return enabled; }

    void reset() {
        enabled = handEnabled = noticeEnabled = false;
        feed.clear();
        hand = HandFrame.EMPTY;
        frame = null;
        phase = null;
    }

    void phase(InfSession.@Nullable Phase next, long now) {
        if (phase == next) return;
        phase = next;
        if (!inRaid()) {
            hand = HandFrame.EMPTY;
            feed.clear();
        }
        frame = null;
        phaseChanged = now;
    }

    boolean offer(int version, long now) {
        enabled = phase != null && version == HudFrame.VERSION;
        renewed = now;
        handEnabled = noticeEnabled = enabled;
        feed.clear();
        hand = HandFrame.EMPTY;
        frame = null;
        return enabled;
    }

    int receive(byte[] bytes, long now) {
        return receive(bytes, now, ignored -> {});
    }

    /** Return an acknowledgement only for a live, valid stream. Zero tells the host to fall back. */
    int receive(byte[] bytes, long now, Consumer<NoticeFrame> chat) {
        if (!enabled || (phase != InfSession.Phase.RAID && phase != InfSession.Phase.EXTRACTING)) return -1;
        HudFrame next;
        try {
            next = HudFrame.decode(bytes);
        } catch (IOException malformed) {
            frame = null;
            hand = HandFrame.EMPTY;
            enabled = handEnabled = noticeEnabled = false;
            feed.clear();
            return 0;
        }
        if ((next.holdLeft() > 0) != (phase == InfSession.Phase.EXTRACTING)) return -1;
        HudFrame old = current(now);
        if (now - received >= EXPIRES) feed.clear();
        else if (!supportsNotices(next)) feed.fallback(now, chat);
        previousHp = old == null ? next.health() : health(now);
        previousStamina = old == null ? next.stamina() : stamina(now);
        previousProgress = old == null || !next.exit().equals(old.exit()) || next.holdLeft() > old.holdLeft()
                ? progressOf(next) : progress(now);
        received = now;
        frame = next;
        if (next.has(HudFrame.DOWN) || next.detail() == null || next.detail().condition() == null) hand = HandFrame.EMPTY;
        if (now - renewed < RENEW) return -1;
        renewed = now;
        return HudFrame.VERSION;
    }

    private static boolean supportsNotices(@Nullable HudFrame sample) {
        return sample != null && sample.detail() != null && sample.detail().condition() != null
                && !sample.has(HudFrame.DOWN);
    }

    boolean receiveNotice(byte[] bytes, long now, Consumer<NoticeFrame> chat) {
        // A backend change clears frame. A stalled connection can still have a valid
        // standing v3 frame whose two-second display window expired before the lease.
        if (!enabled || !noticeEnabled || !inRaid() || !supportsNotices(frame)) return true;
        try {
            var notice = NoticeFrame.decode(bytes);
            if (current(now) == null) {
                feed.clear();
                chat.accept(notice);
            } else feed.add(notice, now, chat);
            return true;
        } catch (IOException invalid) {
            noticeEnabled = false;
            feed.clear();
            return false;
        }
    }

    List<HudNotices.Row> notices(long now) {
        return noticeEnabled && supportsNotices(current(now)) ? feed.visible(now) : List.of();
    }

    void flushNotices(long now, Consumer<NoticeFrame> chat) {
        if (now - received >= EXPIRES) feed.clear();
        else if (noticeEnabled && supportsNotices(current(now))) feed.flush(now, chat);
    }

    private boolean inRaid() {
        return phase == InfSession.Phase.RAID || phase == InfSession.Phase.EXTRACTING;
    }

    // The hand stream sends only changes. Its lifetime is bounded by the main HUD lease.
    // A malformed extension should release only this panel, keeping navigation intact.
    boolean receiveHand(byte[] bytes) {
        if (!enabled || !handEnabled || !inRaid()) return true;
        try {
            hand = HandFrame.decode(bytes);
            return true;
        } catch (IOException malformed) {
            hand = HandFrame.EMPTY;
            handEnabled = false;
            return false;
        }
    }

    HandFrame hand(long now) {
        var sample = current(now);
        return sample != null && sample.detail() != null && sample.detail().condition() != null
                && !sample.has(HudFrame.DOWN) ? hand : HandFrame.EMPTY;
    }

    @Nullable HudFrame current(long now) {
        return frame != null && now - received < EXPIRES ? frame : null;
    }

    float entrance(long now) { return ease(now - phaseChanged, 180_000_000f); }
    float health(long now) { return blend(previousHp, frame.health(), now); }
    float stamina(long now) { return blend(previousStamina, frame.stamina(), now); }
    float progress(long now) { return blend(previousProgress, progressOf(frame), now); }

    private static float progressOf(HudFrame sample) {
        return sample.holdTotal() == 0 ? 0 : 1f - (float) sample.holdLeft() / sample.holdTotal();
    }

    private float blend(float start, float target, long now) {
        return start + (target - start) * ease(now - received, 240_000_000f);
    }

    private static float ease(long elapsed, float duration) {
        float t = Math.clamp(elapsed / duration, 0, 1);
        return t * t * (3 - 2 * t);
    }
}
