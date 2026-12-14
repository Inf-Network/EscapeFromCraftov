package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.profile.Profile;

import java.util.Map;
import java.util.UUID;

/** Immutable instructions for releasing one client's escrow in the raid's redo transaction. */
public record EscortPayment(UUID client, long held, Map<UUID, Long> payouts) {
    public EscortPayment {
        payouts = Map.copyOf(payouts);
        if (held <= 0 || payouts.size() > 2 || payouts.containsKey(client)) throw new IllegalArgumentException("Invalid escort roster");
        long left = held;
        for (long share : payouts.values()) {
            if (share < 0 || share > left) throw new IllegalArgumentException("Invalid escort payment");
            left -= share;
        }
    }

    public long refund() { return held - payouts.values().stream().mapToLong(Long::longValue).sum(); }

    public void release(Profile p) {
        if (!client.equals(p.uuid) || p.escortEscrow != held) throw new IllegalStateException("Stale escort escrow");
        p.money = Math.addExact(p.money, refund());
        p.escortEscrow = 0;
    }

    /** The cumulative income is a watermark for snapshots captured before this credit. */
    static void credit(Profile p, long total) {
        long previous = p.stat("escort_income");
        if (previous >= total) return;
        long delta = Math.subtractExact(total, previous);
        p.money = Math.addExact(p.money, delta);
        p.addStat("escort_income", delta);
    }

    static boolean reclaim(Profile p) {
        if (p.escortEscrow == 0) return false;
        new EscortPayment(p.uuid, p.escortEscrow, Map.of()).release(p);
        return true;
    }
}
