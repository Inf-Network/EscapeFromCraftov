package net.infnetwork.snowball.craftov.item;

import net.infnetwork.snowball.craftov.profile.ProfileRecord;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Serializable item instance used by stash, market, presets and nested container contents.
 * Fields are public and mutable so Gson can map them directly.
 */
public final class ItemRecord extends ProfileRecord {
    public String id;
    public int amount = 1;
    /** Unique instance id for guns, so the in-memory magazine can find its stack again. */
    public @Nullable String uid;
    /** Rounds loaded in a gun magazine. */
    public @Nullable Integer ammo;
    /** Ammo item id loaded in the magazine. */
    public @Nullable String ammoType;
    /** Remaining durability / med points / key uses. */
    public @Nullable Double dura;
    /** Items stored inside a rig or backpack. */
    public @Nullable List<ItemRecord> contents;
    /** Optic item id mounted on a gun. */
    public @Nullable String optic;
    /** Fitted attachments other than the sight, slot -> item id (guns only). */
    public java.util.@Nullable Map<String, String> attach;
    /** True for free-kit items, which sell for nothing (null otherwise, so it is left out of saved JSON). */
    public @Nullable Boolean kit;
    /**
     * Insurance mark "owner uuid:raid key" (InsuranceService). It travels with the record so a gun
     * that is rebuilt mid-raid (gunsmith, reconnect, packed into a dropped backpack) stays insured.
     */
    public @Nullable String insured;
    /**
     * The insured item as it was at deploy, which a claim cuts it back to (no sights, attachments,
     * rounds or durability it did not have then). Travels and goes away with {@link #insured}.
     */
    public @Nullable ItemRecord insuredAs;
    /**
     * Proving-ground armory item (true, else null so Gson leaves it out). Only exists inside a raid:
     * packed in a rig or backpack, or kept while its owner is disconnected. Never persisted, see
     * {@code ItemFactory.toRecord} on Paper.
     */
    public @Nullable Boolean test;

    public ItemRecord() {
    }

    public ItemRecord(String id, int amount) {
        this.id = id;
        this.amount = amount;
    }

    public ItemRecord copy() {
        ItemRecord copy = new ItemRecord(id, amount);
        copy.extraJson = extraJson;
        copy.uid = uid;
        copy.ammo = ammo;
        copy.ammoType = ammoType;
        copy.dura = dura;
        copy.optic = optic;
        copy.attach = attach == null ? null : new java.util.LinkedHashMap<>(attach);
        copy.kit = kit;
        copy.insured = insured;
        copy.insuredAs = insuredAs == null ? null : insuredAs.copy();
        copy.test = test;
        if (contents != null) {
            copy.contents = new ArrayList<>(contents.size());
            for (ItemRecord child : contents) {
                copy.contents.add(child.copy());
            }
        }
        return copy;
    }

    public boolean isTest() {
        return Boolean.TRUE.equals(test);
    }

    public boolean hasContents() {
        return contents != null && !contents.isEmpty();
    }

    public boolean isKit() {
        return Boolean.TRUE.equals(kit);
    }

    /** Two records stack when everything but the amount matches. */
    public boolean stacksWith(ItemRecord other) {
        return Objects.equals(id, other.id)
                && Objects.equals(extraJson, other.extraJson)
                && uid == null && other.uid == null
                && Objects.equals(ammo, other.ammo)
                && Objects.equals(ammoType, other.ammoType)
                && Objects.equals(dura, other.dura)
                && isKit() == other.isKit()
                && Objects.equals(insured, other.insured)
                && insuredAs == null && other.insuredAs == null
                && Objects.equals(test, other.test)
                && !hasContents() && !other.hasContents();
    }

    /** Removes the insurance mark from this record and everything inside it; true if there was one. */
    public boolean uninsure() {
        boolean had = insured != null || insuredAs != null;
        insured = null;
        insuredAs = null;
        if (contents != null) {
            for (ItemRecord child : contents) {
                had |= child.uninsure();
            }
        }
        return had;
    }

    /** Number of storage cells this record occupies, counting nested contents. */
    public int footprint() {
        int total = 1;
        if (contents != null) {
            for (ItemRecord child : contents) {
                total += child.footprint();
            }
        }
        return total;
    }
}
