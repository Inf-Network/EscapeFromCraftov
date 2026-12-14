package net.infnetwork.snowball.craftov.minestom;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;

import java.lang.reflect.Modifier;

/** A single Shift click can move several cells. Check the entire displayed loadout, including
 * in-place changes and transient legacy fields, before acting on a deferred window click. */
final class CarrySnapshot {
    private static final Gson SNAPSHOT = new GsonBuilder().excludeFieldsWithModifiers(Modifier.STATIC).create();
    private final ItemRecord[] slots = new ItemRecord[Cargo.HEAD + 1];
    private final JsonElement contents;

    CarrySnapshot(Cargo cargo) {
        for (int i = 0; i < slots.length; i++) slots[i] = cargo.at(i);
        contents = SNAPSHOT.toJsonTree(slots);
    }

    boolean matches(Cargo cargo) {
        for (int i = 0; i < slots.length; i++) if (slots[i] != cargo.at(i)) return false;
        return contents.equals(SNAPSHOT.toJsonTree(slots));
    }
}
