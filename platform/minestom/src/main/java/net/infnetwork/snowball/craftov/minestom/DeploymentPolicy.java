package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.random.RandomGenerator;

/** Price a deployment from the actual carried slots. Secure inventory and cosmetics are never at risk. */
final class DeploymentPolicy {
    private final LootCatalog catalog;
    private final Map<String, Tier> tiers = new HashMap<>();
    private final double baseRate;
    private final Map<String, Double> rates = new HashMap<>();
    private final double lossChance;
    private final long returnMillis;
    private final String terms;

    record Quote(long gear, long minimum, long entry, long premium, long balance, boolean insured) {
        @Nullable String rejection() {
            if (gear < minimum) return "战备值 ◈" + gear + "，入场至少需要 ◈" + minimum + "。";
            if (balance < entry) return "余额不足，入场费为 ◈" + entry + "。";
            return null;
        }

        long charged() { return insured && balance - entry >= premium ? premium : 0; }

        String summary() {
            return "战备值 ◈" + gear + " · 要求 ◈" + minimum + " · 入场费 ◈" + entry + " · 保险费 ◈" + premium
                    + " · 余额 ◈" + balance + " · 自动投保" + (insured ? "已开启" : "已关闭");
        }
    }
    private record Tier(long minimum, long entry) {}

    DeploymentPolicy(LootCatalog catalog) {
        this(catalog, config());
    }

    private static Map<String, Object> config() {
        try (var input = DeploymentPolicy.class.getResourceAsStream("/content/config.yml")) {
            return new Yaml(new SafeConstructor(new LoaderOptions())).load(Objects.requireNonNull(input));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    DeploymentPolicy(LootCatalog catalog, Map<String, Object> config) {
        this.catalog = catalog;
        ((Map<?, ?>) config.get("tiers")).forEach((id, raw) -> {
            Map<?, ?> values = (Map<?, ?>) raw;
            tiers.put(id.toString(), new Tier(number(values, "min-value", 0).longValue(),
                    number(values, "entry-fee", 0).longValue()));
        });
        var insurance = (Map<?, ?>) config.getOrDefault("insurance", Map.of());
        baseRate = probability(number(insurance, "rate", 0.08));
        rates.put("GOLD", 0.12);
        rates.put("RED", 0.16);
        if (insurance.get("rarity-rate") instanceof Map<?, ?> overrides) {
            overrides.forEach((name, value) -> rates.put(name.toString(), probability((Number) value)));
        }
        lossChance = probability(number(insurance, "loss-chance", 0.3));
        returnMillis = Math.multiplyExact(60000L, number(insurance, "return-minutes", 30).longValue());
        terms = describeTerms();
    }

    private static Number number(Map<?, ?> config, String key, Number fallback) {
        if (!config.containsKey(key)) return fallback;
        if (config.get(key) instanceof Number n && Double.isFinite(n.doubleValue()) && n.doubleValue() >= 0) return n;
        throw new IllegalArgumentException("Invalid cost for " + key);
    }

    private static double probability(Number n) {
        if (!(n.doubleValue() >= 0 && n.doubleValue() <= 1)) throw new IllegalArgumentException("Invalid rate");
        return n.doubleValue();
    }

    private static String percent(double rate) {
        return BigDecimal.valueOf(rate).movePointRight(2).stripTrailingZeros().toPlainString() + "%";
    }

    String terms() { return terms; }

    private String describeTerms() {
        String chance = BigDecimal.ONE.subtract(BigDecimal.valueOf(lossChance))
                .movePointRight(2).stripTrailingZeros().toPlainString() + "%";
        String delay = returnMillis == 0 ? "关局后即可到账" : "关局后 " + returnMillis / 60000 + " 分钟到账";
        return "保费按装备价值 · 普通 " + percent(baseRate) + " · 金色 " + percent(rates.get("GOLD"))
                + " · 红色 " + percent(rates.get("RED"))
                + "\n阵亡遗留且未被带出的投保装备，每件找回率 " + chance
                + "\n" + delay + "，请在暂存箱查收。作废退费不理赔。";
    }

    private boolean insurable(ItemRecord item) {
        return !item.isTest() && switch (catalog.category(item.id)) {
            case WEAPON, HELMET, ARMOR, RIG, BACKPACK -> true;
            default -> false;
        };
    }

    Quote quote(Profile profile, String tier) {
        Tier gate = Objects.requireNonNull(tiers.get(tier), tier);
        long gear = 0, premium = 0;
        for (var entry : profile.loadout.entrySet()) {
            int slot = entry.getKey();
            if (slot < 0 || slot > Cargo.HEAD || slot == Cargo.KNIFE || slot == Cargo.TERMINAL) continue;
            ItemRecord item = entry.getValue();
            long price = catalog.gearValue(item);
            gear = Math.addExact(gear, price);
            if (insurable(item)) {
                double rate = rates.getOrDefault(catalog.quality(item.id), baseRate);
                premium = Math.addExact(premium, Math.round(price * rate));
            }
        }
        return new Quote(gear, gate.minimum, gate.entry, premium, profile.money, profile.autoInsure);
    }

    /** Only tag the raid copy. Recovery always restores an unmarked pre-deployment record. */
    void insure(Cargo bag, UUID owner, String raid) {
        for (int slot = 0; slot <= Cargo.HEAD; slot++) {
            ItemRecord item = bag.at(slot);
            if (item == null || !insurable(item)) continue;
            ItemRecord snapshot = item.copy();
            snapshot.contents = null;
            snapshot.uninsure();
            item.insured = owner + ":" + raid;
            item.insuredAs = snapshot;
        }
    }

    List<Profile.Claim> leftBehind(Cargo bag, UUID owner, String raid, long now, RandomGenerator rng,
                                   boolean extracted, Profile.InsuranceResult receipt) {
        List<Profile.Claim> result = new ArrayList<>();
        Set<String> counted = new HashSet<>();
        String mark = owner + ":" + raid;
        // Retained gear cannot be claimed. Abandoned packs share one UID check with any death loss.
        if (!extracted) {
            for (int slot = 0; slot <= Cargo.HEAD; slot++) {
                ItemRecord item = bag.at(slot);
                if (item != null) claim(item, mark, raid, counted, result, now, rng, receipt);
            }
        }
        for (var item : bag.abandonedGear()) claim(item, mark, raid, counted, result, now, rng, receipt);
        return result;
    }

    private void claim(ItemRecord item, String mark, String raid, Set<String> counted, List<Profile.Claim> claims,
                       long now, RandomGenerator rng, Profile.InsuranceResult receipt) {
        if (item.contents != null) {
            for (ItemRecord child : item.contents) claim(child, mark, raid, counted, claims, now, rng, receipt);
        }
        ItemRecord original = item.insuredAs;
        if (!mark.equals(item.insured) || original == null || !insurable(item) || !original.id.equals(item.id)
                || !Objects.equals(original.uid, item.uid) || item.uid != null && !counted.add(item.uid)) return;
        receipt.eligible++;
        if (rng.nextDouble() < lossChance) return;
        // Legacy non-stackable equipment can lack a UID. Bind both possible outcomes
        // only after the roll, leaving the original deployment snapshot untouched.
        if (item.uid == null) item.uid = UUID.randomUUID().toString();
        ItemRecord returned = item.copy();
        returned.contents = null;
        returned.uninsure();
        if (!Objects.equals(returned.optic, original.optic)) returned.optic = null;
        if (returned.attach != null) {
            returned.attach.entrySet().removeIf(e -> original.attach == null || !Objects.equals(original.attach.get(e.getKey()), e.getValue()));
            if (returned.attach.isEmpty()) returned.attach = null;
        }
        if (returned.ammo != null) {
            returned.ammo = Objects.equals(returned.ammoType, original.ammoType)
                    ? Math.min(returned.ammo, Objects.requireNonNullElse(original.ammo, 0)) : 0;
            returned.ammoType = original.ammoType;
        }
        if (original.dura != null && (returned.dura == null || returned.dura > original.dura)) returned.dura = original.dura;
        var pending = new Profile.Claim(returned, Math.addExact(now, returnMillis));
        pending.waitingFor = raid;
        claims.add(pending);
    }

    /** The server can shut down between a death and the raid closing. Keep an absolute fallback deadline. */
    int deliver(Profile profile, long now, Set<String> running) {
        int before = profile.claims.size();
        profile.claims.removeIf(claim -> {
            if (claim.waitingFor != null && running.contains(claim.waitingFor) || claim.readyAt > now) return false;
            profile.mailbox.add(claim.item);
            return true;
        });
        return before - profile.claims.size();
    }

    long deadline(long now) { return Math.addExact(now, returnMillis); }

    void closed(Profile profile, String raid, long now) {
        profile.closeInsurance(raid, deadline(now));
    }
}
