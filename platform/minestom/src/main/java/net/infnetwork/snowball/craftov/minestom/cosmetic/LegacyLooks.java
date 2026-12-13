package net.infnetwork.snowball.craftov.minestom.cosmetic;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.profile.Profile;

import java.util.ArrayList;
import java.util.Collection;

/** Convert old physical forms on a detached account, after recovery has chosen the surviving gear. */
public final class LegacyLooks {
    private LegacyLooks() {}

    public static Profile migrate(Profile p) {
        if (p.activeRaid != null || p.deployment != null) return p;
        var equipped = p.loadout.get(Cargo.KNIFE);
        var found = new ArrayList<ItemRecord>();
        strip(p.loadout.values(), found);
        strip(p.stash, found);
        strip(p.mailbox, found);
        strip(p.secure, found);
        for (var mail : p.mail) strip(mail.items, mail.claimed ? new ArrayList<>() : found);
        p.presets.removeIf(java.util.Objects::isNull);
        for (var plan : p.presets) {
            plan.slots.entrySet().removeIf(entry -> {
                if (entry.getValue() == null || !Looks.STANDARD.forms().contains(entry.getValue())) return false;
                plan.amounts.remove(entry.getKey());
                return true;
            });
        }
        if (equipped != null && p.knife == null && found.contains(equipped)) p.knife = equipped.id;
        // Record genuine legacy ownership even while all looks are available. Duplicate
        // records collapse into the same unlock and never generate a currency credit.
        for (var item : found) if (!Looks.STARTER.equals(item.id)) p.knives.add(item.id);
        return p;
    }

    private static void strip(Collection<ItemRecord> records, Collection<ItemRecord> found) {
        records.removeIf(item -> {
            if (item == null || item.id == null) return false;
            if (Looks.STANDARD.forms().contains(item.id)) {
                if (!item.isTest() && item.amount > 0) found.add(item);
                return true;
            }
            if (item.hasContents() && !item.isTest()) {
                strip(item.contents, found);
                if (item.contents.isEmpty()) item.contents = null;
            }
            return false;
        });
    }
}
