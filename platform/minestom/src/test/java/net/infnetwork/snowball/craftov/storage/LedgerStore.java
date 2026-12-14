package net.infnetwork.snowball.craftov.storage;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.IntConsumer;

/** Expose the journal's existing interruption points to the offline raid integration test only. */
public final class LedgerStore {
    private LedgerStore() {}

    public static ProfileStore open(Path root, long compensation, IntConsumer checkpoint) throws IOException {
        return new ProfileStore(root, compensation, checkpoint);
    }
}
