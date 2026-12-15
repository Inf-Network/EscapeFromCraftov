package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.rank.RankRules;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/** A leader can count unavailable seats. Only the viewer's own refusal may leave the check. */
record PartyReadiness(boolean leader, int missing, @Nullable String personal) {
    static PartyReadiness check(UUID viewer, List<UUID> roster, boolean ranked, Predicate<UUID> available,
                                ToIntFunction<UUID> level, Function<UUID, DeploymentPolicy.Quote> quote) {
        boolean leader = roster.getFirst().equals(viewer);
        int missing = 0;
        String personal = null;
        for (UUID member : leader ? roster : List.of(viewer)) {
            // A disconnected or transferring member may no longer have an attached profile.
            String reason;
            if (!available.test(member)) reason = "队员离线、正在匹配或还未回到大厅。";
            else if (ranked && level.applyAsInt(member) < RankRules.INSTANCE.minLevel()) reason = rankRequirement() + "。";
            else reason = quote.apply(member).rejection();
            if (reason == null) continue;
            missing++;
            if (member.equals(viewer)) personal = reason;
        }
        return new PartyReadiness(leader, missing, personal);
    }

    static String rankRequirement() { return "排位赛需要账号等级 " + RankRules.INSTANCE.minLevel(); }

    static String rankHint(int viewerLevel) {
        String meets = viewerLevel >= RankRules.INSTANCE.minLevel() ? "已达到" : "未达到";
        return rankRequirement() + "\n本人等级 " + viewerLevel + " · " + meets + "\n排位不影响匹配池";
    }

    String status() {
        if (!leader) return ownStatus();
        return missing == 0 ? "全员就绪" : "未就绪 " + missing + " 人";
    }

    String ownStatus() { return personal == null ? "本人就绪" : "本人未就绪"; }

    String details() { return personal == null ? ownStatus() : ownStatus() + " · " + personal; }
}
