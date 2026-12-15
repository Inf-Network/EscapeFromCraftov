package net.infnetwork.snowball.craftov.minestom.rewards;

import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trader.Result;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Map;

/** The Paper pass shares account XP. A claim includes both the tier stamp and its delivery. */
public final class SeasonPass {
    public static final int TIERS = 40;
    private static final String[] SPECIAL = {"k47", "m4c", "scr", "dm14"};
    private static final String[] PARTS = {"att_vgrip", "att_compensator", "att_taclight", "att_extmag", "att_suppressor",
            "optic_holo", "att_vgrip", "optic_3x"};
    private static final String[] MEDS = {"medkit_s", "hemostat", "painkiller", "medkit_l", "adrenaline", "surgery"};
    private static final Map<?, ?> CONFIG = (Map<?, ?>) ContentTables.CONFIG.get("season");
    public static final String ID = CONFIG.get("id").toString();
    public static final String NAME = CONFIG.get("name").toString();
    public static final long STEP = Math.max(100, ((Number) CONFIG.get("xp-per-tier")).longValue());

    private SeasonPass() {}

    public record Reward(long money, @Nullable String item, int amount) {
        public String description(LootCatalog catalog) {
            return item == null ? "◈" + money : catalog.name(item) + " ×" + amount;
        }
    }

    public static void sync(Profile p) {
        if (ID.equals(p.seasonId)) return;
        p.seasonId = ID;
        p.seasonXp = 0;
        p.seasonClaimed = new LinkedHashSet<>();
    }

    public static int tier(Profile p) {
        return ID.equals(p.seasonId) ? tier(p.seasonXp) : 0;
    }

    private static int tier(long xp) {
        return Math.clamp(xp / STEP, 0, TIERS);
    }

    /** Field tasks can already have advanced the pass before the final raid score is applied. */
    public static @Nullable String reminder(Profile p, Profile.Deployment departure, LootCatalog catalog) {
        if (departure.training || !ID.equals(departure.seasonId)) return null;
        int unlocked = tier(p);
        int available = 0;
        for (int next = tier(departure.seasonXp) + 1; next <= unlocked; next++) {
            if (p.seasonClaimed.contains(next)) continue;
            String item = reward(next).item();
            if (item == null || catalog.known(item)) available++;
        }
        if (available == 0) return null;
        return "赛季通行证升至第 " + unlocked + " 级！新增 " + available + " 档奖励，回大厅输入 /cv season 领取。";
    }

    public static Reward reward(int tier) {
        if (tier < 1 || tier > TIERS) throw new IllegalArgumentException("Invalid pass tier");
        if (tier % 10 == 0) return new Reward(0, SPECIAL[tier / 10 - 1], 1);
        if (tier % 5 == 0) return new Reward(0, PARTS[tier / 5 - 1], 1);
        if (tier % 3 == 0) return new Reward(0, MEDS[(tier / 3 - 1) % MEDS.length], tier < 15 ? 2 : 1);
        return new Reward(3000 + 400L * tier, null, 0);
    }

    /** Run on a private lobby draft. The mailbox has no stash capacity limit. */
    public static Result claim(Profile p, LootCatalog catalog, int tier) {
        if (tier < 1 || tier > TIERS) return new Result(false, "没有这一级。");
        if (tier > tier(p)) return new Result(false, "尚未解锁该等级。");
        if (p.seasonClaimed.contains(tier)) return new Result(false, "该等级已经领取过。");
        Reward reward = reward(tier);
        String id = reward.item();
        if (id == null) p.money = Math.addExact(p.money, reward.money());
        else {
            if (!catalog.known(id)) return new Result(false, "奖励物品不存在。");
            int size = catalog.stack(id);
            for (int left = reward.amount(); left > 0; left -= size) p.mailbox.add(catalog.create(id, Math.min(size, left)));
        }
        p.seasonClaimed.add(tier);
        return new Result(true, "已领取通行证第 " + tier + " 级奖励 · " + reward.description(catalog)
                + (id == null ? "" : "，已存入暂存箱。"));
    }
}
