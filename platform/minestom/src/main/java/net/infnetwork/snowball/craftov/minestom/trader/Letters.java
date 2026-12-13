package net.infnetwork.snowball.craftov.minestom.trader;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

import static net.infnetwork.snowball.craftov.minestom.trader.Trader.Result;

/** System mail is oldest first on disk. Keep the attachment history after a claim. */
public final class Letters {
    private final LootCatalog catalog;

    public Letters(LootCatalog catalog) { this.catalog = catalog; }

    public static int unread(Profile p) {
        return (int) p.mail.stream().filter(letter -> !letter.claimed).count();
    }

    public Result open(Profile p, String id, boolean delete) {
        Profile.Mail found = null;
        for (var mail : p.mail) {
            if (!Objects.equals(mail.id, id)) continue;
            if (found != null) return Result.reject("邮件编号重复，已暂停领取");
            found = mail;
        }
        if (found == null) return Result.reject("邮件不存在");
        if (delete) {
            if (!found.claimed) return Result.reject("请先领取附件或标为已读");
            p.mail.remove(found);
            return Result.ok("邮件已删除");
        }
        if (found.claimed) return Result.reject("邮件已读，附件已领取");
        String reason = claim(p, found);
        if (reason != null) return Result.reject(reason);
        return Result.ok(found.hasAttachments() ? "已领取「" + found.title + "」的附件，块币 "
                + Trader.money(found.money) + "，物品 " + found.items.size() + " 组" : "已读「" + found.title + "」");
    }

    public Result claimAll(Profile p) {
        int done = 0;
        for (var mail : p.mail) {
            if (mail.claimed) continue;
            Result result = open(p, mail.id, false);
            if (!result.changed()) {
                return done == 0 ? result : Result.ok("已领取 " + done + " 封邮件，" + result.message());
            }
            done++;
        }
        return done == 0 ? Result.reject("没有未读邮件") : Result.ok("已领取 " + done + " 封邮件");
    }

    public Result clearRead(Profile p) {
        int before = p.mail.size();
        p.mail.removeIf(mail -> mail.claimed);
        return before == p.mail.size() ? Result.reject("没有已读邮件") : Result.ok("已删除 " + (before - p.mail.size()) + " 封已读邮件");
    }

    private boolean valid(ItemRecord item) {
        return item != null && item.id != null && !item.id.isBlank() && item.amount > 0 && !item.isTest()
                && catalog.known(item.id) && catalog.category(item.id) != LootCatalog.Category.MELEE
                && (item.contents == null || item.contents.stream().allMatch(this::valid));
    }

    private @Nullable String claim(Profile p, Profile.Mail mail) {
        if (mail.money < 0 || mail.items == null || mail.items.stream().anyMatch(item -> !valid(item))) return "邮件附件异常，已暂停领取";
        int cells = 0;
        for (ItemRecord item : mail.items) cells = Math.addExact(cells, item.footprint());
        if (cells > 0 && (long) p.stashUsed() + cells > p.stashCapacity) return "仓库空间不足，附件需要 " + cells + " 格";
        long balance = Math.addExact(p.money, mail.money);
        for (ItemRecord item : mail.items) p.stash.add(item.copy());
        p.money = balance;
        mail.claimed = true;
        return null;
    }
}
