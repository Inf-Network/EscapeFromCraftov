package net.infnetwork.snowball.craftov.storage;

/** Limits are independent so repeated restarts cannot evict daily history. */
public record BackupPolicy(boolean enabled, int firstDelayMinutes, int intervalHours, int keepDaily, int keepShutdown) {
    public BackupPolicy {
        if (firstDelayMinutes < 0 || intervalHours < 1 || keepDaily < 0 || keepShutdown < 0) {
            throw new IllegalArgumentException("Invalid backup policy");
        }
    }
}
