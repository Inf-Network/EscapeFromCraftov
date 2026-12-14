package net.infnetwork.snowball.craftov.storage;

/** The reserved portion of a mark. A negative day means no house award was taken. */
public record BountyDebit(long placed, long houseDay) {
    public BountyDebit {
        if (placed < 0 || houseDay < -1 || placed == 0 && houseDay < 0) throw new IllegalArgumentException("Invalid bounty debit");
    }
}
