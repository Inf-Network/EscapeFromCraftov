package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * A raid debits its fees in the same profile snapshot that makes them refundable. The player
 * owner calls these methods synchronously, then saves the whole profile before releasing it.
 */
public final class RaidRecovery {
    private RaidRecovery() {
    }

    /** Capture after loadout selection and before changing any gear. Training always costs zero. */
    public static void begin(Profile p, String raidKey, String map, String tier, boolean training,
                             long entryFee, long premium) {
        if (p.activeRaid != null || p.deployment != null) throw new IllegalStateException("Already deployed");
        if (raidKey.isBlank() || entryFee < 0 || premium < 0) throw new IllegalArgumentException("Invalid deployment");
        Profile.Deployment d = new Profile.Deployment();
        d.raid = raidKey;
        d.map = Objects.requireNonNull(map);
        d.tier = Objects.requireNonNull(tier);
        d.time = System.currentTimeMillis();
        d.training = training;
        d.entryFee = training ? 0 : entryFee;
        d.premium = training ? 0 : premium;
        long fees = Math.addExact(d.entryFee, d.premium);
        if (fees > p.money) throw new IllegalArgumentException("Insufficient balance");

        Gear gear = Gear.copy(p.loadout, p.secure, Set.of());
        d.loadout = gear.loadout;
        d.secure = gear.secure;
        d.taskDay = p.taskDay;
        p.tasks.forEach(task -> d.tasks.add(task.copy()));
        d.level = p.level;
        d.xp = p.xp;
        d.seasonId = p.seasonId;
        d.seasonXp = p.seasonXp;
        Profile.LuckDeploy luck = new Profile.LuckDeploy();
        luck.raid = raidKey;
        luck.pity.putAll(p.luck.pity);
        luck.jackpots.putAll(p.luck.jackpots);

        p.money -= fees;
        p.deployment = d;
        p.activeRaid = raidKey;
        p.luck.deployed = luck;
        if (!training) p.statInRaid("raids", 1);
    }

    /**
     * Undo only an unsettled raid. The refund, letter and removal of the recovery marker belong
     * in one atomic save. Returns false for a settled player, including a repeated call.
     */
    public static boolean voidRaid(Profile p, long compensation) {
        Profile.Deployment d = p.deployment;
        if (d == null && p.activeRaid == null) return false;
        // Clearing deployment also destroys the only record of the debt to another player.
        // Keep it intact until a durable, idempotent cross-profile reversal is available.
        if (d != null && !d.bounties.isEmpty()) {
            throw new IllegalStateException("Cannot reverse cross-profile bounties for " + p.uuid);
        }
        if (d != null && (d.raid.isBlank() || p.activeRaid != null && !p.activeRaid.equals(d.raid)
                || d.entryFee < 0 || d.premium < 0 || d.training && (d.entryFee != 0 || d.premium != 0))) {
            throw new IllegalStateException("Invalid deployment for " + p.uuid);
        }
        String raidKey = d == null ? p.activeRaid : d.raid;
        Profile.LuckDeploy luck = p.luck.deployed;
        if (luck != null && !luck.raid.equals(raidKey)) throw new IllegalStateException("Mismatched luck snapshot");
        long quota = luck == null ? p.luck.quota : Math.addExact(p.luck.quota, luck.quotaSpent);
        // Older saves only carried the marker. Keep their lobby gear and never invent a refund.
        Gear gear = d == null ? Gear.copy(p.loadout, p.secure, Set.of()) : Gear.copy(d.loadout, d.secure, d.gone);
        long money = p.money;
        Map<String, Long> stats = new HashMap<>(p.stats);
        List<ItemRecord> mailbox = new ArrayList<>(p.mailbox.size());
        for (ItemRecord item : p.mailbox) mailbox.add(item.copy());
        List<Profile.TaskState> tasks = new ArrayList<>();
        if (d != null) {
            gear.deduct(d.goneStacks);
            money = Math.addExact(Math.subtractExact(money, d.earned), Math.addExact(d.entryFee, d.premium));
            d.stats.forEach((key, amount) -> {
                long before = Math.subtractExact(p.stat(key), amount);
                if (before == 0) stats.remove(key);
                else stats.put(key, before);
            });
            d.tasks.forEach(task -> tasks.add(task.copy()));
            undoMail(mailbox, d.mailed);
        }
        List<Profile.Mail> mail = new ArrayList<>(p.mail);
        if (d == null || !d.training) {
            Profile.Mail letter = new Profile.Mail();
            letter.id = UUID.randomUUID().toString();
            letter.time = System.currentTimeMillis();
            letter.title = "服务器维护补偿";
            letter.money = Math.max(0, compensation);
            letter.body = "服务器中断，本次行动已作废。"
                    + (d == null ? "" : "\n「" + d.map + "」（" + d.tier + "）的配装和安全箱已恢复，已被带出的物品除外。"
                    + "\n入场费 ◈" + d.entryFee + " 和保险费 ◈" + d.premium + " 已退回，局内收支和进度已撤销。")
                    + (letter.money == 0 ? "" : "\n附件为 ◈" + letter.money + " 补偿，领取后到账。");
            mail.add(letter);
        }
        // Paper strips the insurance mark before queuing a claim or delivering it directly.
        // Match those by instance id, never by item type: older claims must stay payable.
        String mark = p.uuid + ":" + raidKey;
        mailbox.removeIf(item -> gear.voidReturn(item, mark));
        List<Profile.Claim> claims = new ArrayList<>();
        for (Profile.Claim claim : p.claims) {
            if (claim == null || claim.item == null) continue;
            ItemRecord copy = claim.item.copy();
            if (gear.voidReturn(copy, mark)) continue;
            Profile.Claim kept = new Profile.Claim(copy, claim.readyAt);
            kept.extraJson = claim.extraJson;
            kept.waitingFor = claim.waitingFor;
            claims.add(kept);
        }

        p.loadout = gear.loadout;
        p.secure = gear.secure;
        p.money = money;
        p.stats = stats;
        p.mailbox = mailbox;
        p.mail = mail;
        p.claims = claims;
        if (d != null) {
            p.taskDay = d.taskDay;
            p.tasks = tasks;
            p.level = d.level;
            p.xp = d.xp;
            if (Objects.equals(p.seasonId, d.seasonId)) p.seasonXp = d.seasonXp;
        }
        if (luck != null) {
            p.luck.pity = new HashMap<>(luck.pity);
            p.luck.jackpots = new HashMap<>(luck.jackpots);
            p.luck.quota = quota;
            p.luck.deployed = null;
        }
        p.leaveRaid();
        return true;
    }

    /** Each overflow delivery cancels one matching item, newest first to preserve older rewards. */
    private static void undoMail(List<ItemRecord> mailbox, List<ItemRecord> mailed) {
        if (mailed.isEmpty()) return;
        Map<String, Integer> remaining = new HashMap<>();
        for (ItemRecord item : mailed) remaining.merge(mailKey(item), 1, Integer::sum);
        for (int i = mailbox.size() - 1; i >= 0 && !remaining.isEmpty(); i--) {
            String key = mailKey(mailbox.get(i));
            Integer count = remaining.get(key);
            if (count == null) continue;
            mailbox.remove(i);
            if (count == 1) remaining.remove(key);
            else remaining.put(key, count - 1);
        }
    }

    private static String mailKey(ItemRecord item) {
        return hasUid(item) ? "uid:" + item.uid : ProfileJson.comparisonKey(item);
    }

    private static boolean hasUid(ItemRecord item) {
        return item.uid != null && !item.uid.isBlank();
    }

    /** A detached lobby inventory, walked in slot order so a stack is only deducted once. */
    private record Gear(Map<Integer, ItemRecord> loadout, List<ItemRecord> secure, Set<String> ids) {
        static Gear copy(Map<Integer, ItemRecord> loadout, List<ItemRecord> secure, Set<String> gone) {
            Gear result = new Gear(new TreeMap<>(), new ArrayList<>(), new HashSet<>(gone));
            loadout.forEach((slot, item) -> result.loadout.put(slot, item.copy()));
            secure.forEach(item -> result.secure.add(item.copy()));
            result.loadout.values().removeIf(item -> result.discard(item, gone));
            result.secure.removeIf(item -> result.discard(item, gone));
            return result;
        }

        private boolean discard(ItemRecord item, Set<String> gone) {
            if (item.isTest() || hasUid(item) && gone.contains(item.uid)) return true;
            if (hasUid(item)) ids.add(item.uid);
            item.insured = null;
            item.insuredAs = null;
            if (item.contents != null) item.contents.removeIf(child -> discard(child, gone));
            return false;
        }

        // Walk detached copies so pruning a nested duplicate cannot mutate a live claim on failure.
        boolean voidReturn(ItemRecord item, String mark) {
            if (mark.equals(item.insured) || hasUid(item) && ids.contains(item.uid)) return true;
            if (item.contents != null) item.contents.removeIf(child -> voidReturn(child, mark));
            return false;
        }

        void deduct(Map<String, Long> goneStacks) {
            if (goneStacks.isEmpty()) return;
            Map<String, Long> left = new HashMap<>(goneStacks);
            loadout.values().removeIf(item -> takeStack(item, left));
            secure.removeIf(item -> takeStack(item, left));
            loadout.values().forEach(item -> takeLoaded(item, left));
            secure.forEach(item -> takeLoaded(item, left));
        }

        private static boolean takeStack(ItemRecord item, Map<String, Long> left) {
            if (item.contents != null) item.contents.removeIf(child -> takeStack(child, left));
            if (hasUid(item)) return false;
            item.amount -= take(item.id, item.amount, left);
            return item.amount == 0;
        }

        private static void takeLoaded(ItemRecord item, Map<String, Long> left) {
            if (item.contents != null) item.contents.forEach(child -> takeLoaded(child, left));
            if (item.ammoType != null && item.ammo != null) item.ammo -= take(item.ammoType, item.ammo, left);
        }

        private static int take(String id, int available, Map<String, Long> left) {
            long wanted = left.getOrDefault(id, 0L);
            if (wanted <= 0 || available <= 0) return 0;
            int count = (int) Math.min(wanted, available);
            left.put(id, wanted - count);
            return count;
        }
    }
}
