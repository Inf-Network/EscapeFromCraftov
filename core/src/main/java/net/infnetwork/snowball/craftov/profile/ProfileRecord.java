package net.infnetwork.snowball.craftov.profile;

import org.jspecify.annotations.Nullable;

/**
 * Fields only a newer server understands travel with the record, even when it changes slots.
 * An immutable JSON fragment keeps copies independent and the shared model free of codec types.
 * Paper's plain Gson ignores it, so it never becomes a field of its own on disk.
 */
public abstract class ProfileRecord {
    public transient @Nullable String extraJson;
}
