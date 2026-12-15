package net.infnetwork.snowball.craftov.minestom.trader;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog.Category;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.MarketBook;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static net.infnetwork.snowball.craftov.minestom.trader.Trader.Result;

/** System mail is oldest first on disk. Keep the attachment history after a claim. */
public final class Letters {
    private static final Pattern LEGACY_ID = Pattern.compile("[a-z0-9_][a-z0-9_-]*");
    private static final UUID NIL = new UUID(0, 0);
    private final LootCatalog catalog;
    private final @Nullable MarketBook escrow;

    public Letters(LootCatalog catalog) { this(catalog, null); }

    private Letters(LootCatalog catalog, @Nullable MarketBook escrow) {
        this.catalog = catalog;
        this.escrow = escrow;
    }

    public static int unread(Profile p) {
        return (int) p.mail.stream().filter(letter -> !letter.claimed).count();
    }

    public Result open(Profile p, String id, boolean delete) {
        if (id == null || id.isBlank()) return Result.reject("邮件编号异常，已暂停领取");
        Profile.Mail found = null;
        for (var mail : p.mail) {
            if (!Objects.equals(mail.id, id)) continue;
            if (found != null) return Result.reject("邮件编号重复，已暂停领取");
            found = mail;
        }
        if (found == null) return Result.reject("邮件不存在");
        if (found.escrowReviewUid != null) return Result.reject("邮件附件归属待核对，已暂停领取，请联系管理员。");
        if (delete) {
            if (!found.claimed) return Result.reject("请先领取附件或标为已读");
            p.mail.remove(found);
            return Result.ok("邮件已删除");
        }
        if (found.claimed) return Result.reject("邮件已读，附件已领取");
        var ids = new HashSet<String>();
        String reason = claim(p, found, ids);
        String message = reason != null ? reason : found.hasAttachments() ? "已领取「" + found.title + "」的附件，块币 "
                + Trader.money(found.money) + "，物品 " + found.items.size() + " 组" : "已读「" + found.title + "」";
        if (ids.isEmpty() || escrow != null) return new Result(reason == null, message);
        // Even a refused claim needs a writer-side lookup before a listing can disappear.
        return new Result(reason == null, message, (draft, book) -> new Letters(catalog, book).open(draft, id, false));
    }

    public Result claimAll(Profile p) {
        int done = 0;
        boolean checkEscrow = false;
        String stopped = "";
        for (var mail : p.mail) {
            if (mail.claimed) continue;
            Result result;
            try {
                result = open(p, mail.id, false);
            } catch (ArithmeticException overflow) {
                // Keep the successfully claimed prefix, just like a full stash.
                result = Result.reject("金额或数量超出范围，已暂停领取");
            }
            checkEscrow |= result.marketCheck() != null;
            if (!result.changed()) {
                if (done == 0) return result;
                stopped = "，" + result.message();
                break;
            }
            done++;
        }
        if (done == 0) return Result.reject("没有未读邮件");
        String message = "已领取 " + done + " 封邮件" + stopped;
        return checkEscrow ? new Result(true, message, (draft, book) -> new Letters(catalog, book).claimAll(draft))
                : Result.ok(message);
    }

    public Result clearRead(Profile p) {
        int before = p.mail.size();
        p.mail.removeIf(mail -> mail.claimed);
        return before == p.mail.size() ? Result.reject("没有已读邮件") : Result.ok("已删除 " + (before - p.mail.size()) + " 封已读邮件");
    }

    private boolean valid(ItemRecord item, Set<ItemRecord> seen, Set<String> ids, boolean topLevel) {
        if (item == null || item.id == null || item.id.isBlank() || item.amount <= 0 || item.isTest()
                || item.insured != null || item.insuredAs != null || !seen.add(item)) return false;
        if (item.uid != null) {
            try {
                var uid = UUID.fromString(item.uid);
                if (NIL.equals(uid) || !uid.toString().equals(item.uid) || !ids.add(item.uid)) return false;
            } catch (IllegalArgumentException malformed) {
                return false;
            }
        }
        boolean state = item.ammo != null || item.ammoType != null || item.optic != null || item.attach != null;
        if (!catalog.known(item.id)) {
            // Definitions may disappear after import. Paper caps all stacks at 99. Without
            // a definition we cannot verify a container, durability or type-specific state.
            return LEGACY_ID.matcher(item.id).matches() && item.amount <= 99 && !item.hasContents()
                    && item.dura == null && !state;
        }
        var category = catalog.category(item.id);
        int limit = catalog.stack(item.id);
        // Only top-level ordinary stacks can be split without changing a container's layout
        // or copying a unique field. Paper never created stacks of more than 99 units.
        if (category == Category.MELEE || item.amount > 99 || item.amount > limit && (!topLevel || limit == 1
                || item.isKit() || state || catalog.durability(item.id) > 0 || !Cargo.divisible(item))) return false;
        if (item.dura != null && (!Double.isFinite(item.dura) || item.dura < 0
                || item.dura > catalog.durability(item.id))) return false;
        if (state) {
            if (category != Category.WEAPON || item.uid == null) return false;
            if (item.ammo != null && (item.ammo < 0 || item.ammo > 0 && item.ammoType == null)) return false;
            if (item.ammoType != null && catalog.category(item.ammoType) != Category.AMMO) return false;
            if (item.optic != null && catalog.category(item.optic) != Category.ATTACHMENT) return false;
            if (item.attach != null) for (var part : item.attach.entrySet()) {
                if (part.getKey() == null || part.getKey().isBlank() || part.getValue() == null
                        || catalog.category(part.getValue()) != Category.ATTACHMENT) return false;
            }
        }
        if (item.hasContents()) {
            if (item.contents.size() > catalog.slots(item.id)) return false;
            for (var child : item.contents) if (!valid(child, seen, ids, false)) return false;
        }
        return true;
    }

    // Only live holdings can conflict. A claimed letter retains a historical copy of its items.
    private static boolean conflicts(Profile p, Profile.Mail selected, Set<String> ids) {
        if (ids.isEmpty()) return false;
        if (conflicts(p.loadout.values(), ids) || conflicts(p.stash, ids) || conflicts(p.secure, ids)
                || conflicts(p.mailbox, ids)) return true;
        for (var claim : p.claims) if (conflicts(claim.item, ids)) return true;
        for (var other : p.mail) {
            if (other != selected && !other.claimed && other.items != null && conflicts(other.items, ids)) return true;
        }
        return false;
    }

    private static boolean conflicts(Iterable<ItemRecord> items, Set<String> ids) {
        for (var item : items) if (conflicts(item, ids)) return true;
        return false;
    }

    private static boolean conflicts(ItemRecord item, Set<String> ids) {
        return conflictingUid(item, ids) != null;
    }

    private static @Nullable String conflictingUid(ItemRecord item, Set<String> ids) {
        if (item == null) return null;
        if (item.uid != null) {
            String uid = item.uid.strip().toLowerCase(Locale.ROOT);
            if (ids.contains(uid)) return uid;
        }
        if (item.hasContents()) for (var child : item.contents) {
            String uid = conflictingUid(child, ids);
            if (uid != null) return uid;
        }
        return null;
    }

    private @Nullable String claim(Profile p, Profile.Mail mail, Set<String> ids) {
        if (p.money < 0 || mail.money < 0 || mail.items == null) return "邮件附件异常，已暂停领取";
        var seen = Collections.newSetFromMap(new IdentityHashMap<ItemRecord, Boolean>());
        long extra = 0;
        for (var item : mail.items) {
            if (!valid(item, seen, ids, true) || catalog.gearValue(item) < 0) {
                ids.clear();
                return "邮件附件异常，已暂停领取";
            }
            if (catalog.known(item.id)) extra += Math.ceilDiv(item.amount, catalog.stack(item.id)) - 1;
        }
        if (escrow != null && !ids.isEmpty()) {
            // Unsold listings still own their item until return, even if the expiry timer elapsed.
            for (var listing : escrow.listings.values()) {
                String uid = conflictingUid(listing.item, ids);
                if (uid == null) continue;
                // Even a listing owned by the recipient may be sold before the next claim.
                mail.escrowReviewUid = uid;
                return "邮件附件编号与交易行托管物品冲突，归属待核对，请联系管理员。";
            }
        }
        if (conflicts(p, mail, ids)) return "邮件附件编号与已有物品冲突，已暂停领取";
        long cells = seen.size() + extra;
        if (cells > 0 && p.stashUsed() + cells > p.stashCapacity) return "仓库空间不足，附件需要 " + cells + " 格";
        // A UID-bearing letter still needs its escrow check even if the money cannot fit.
        if (!ids.isEmpty() && mail.money > Long.MAX_VALUE - p.money) return "金额或数量超出范围，已暂停领取";
        long balance = Math.addExact(p.money, mail.money);
        for (var item : mail.items) {
            int limit = catalog.known(item.id) ? catalog.stack(item.id) : item.amount;
            for (int left = item.amount; left > 0; left -= limit) {
                var part = item.copy();
                part.amount = Math.min(left, limit);
                p.stash.add(part);
            }
        }
        p.money = balance;
        mail.claimed = true;
        return null;
    }
}
