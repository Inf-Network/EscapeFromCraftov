package net.infnetwork.snowball.craftov.minestom.cosmetic;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;

import java.util.ArrayList;
import java.util.Collection;
import java.util.UUID;

/** Convert old physical forms on a detached account, after recovery has chosen the surviving gear. */
public final class LegacyLooks {
    private LegacyLooks() {}

    public static Profile migrate(Profile p, LootCatalog catalog) {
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
        long refund = 0;
        for (var item : found) {
            int copies = item.amount;
            if (!Looks.STANDARD.owns(p, item.id)) {
                p.knives.add(item.id);
                copies--;
            }
            if (copies > 0 && !item.isKit()) {
                refund = Math.addExact(refund, catalog.legacyRefund(item.id, copies));
            }
        }
        if (refund > 0) {
            var letter = new Profile.Mail();
            letter.id = UUID.randomUUID().toString();
            letter.time = System.currentTimeMillis();
            letter.title = "重复外观补偿";
            letter.body = "外观已记入档案，重复的同款按商人收购价折成块币。";
            letter.money = refund;
            p.mail.add(letter);
        }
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
