package net.infnetwork.snowball.craftov.minestom.rank;

import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Private, vanilla-readable account and settlement lines. Report indices are newest first. */
public final class RankView {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT)
            .withZone(ZoneId.systemDefault());
    private RankView() {}

    public static Component account(Profile p) {
        int required = RankRules.INSTANCE.minLevel();
        String level = p.level >= RankRules.MAX_LEVEL ? "已满级" : p.xp + "/" + RankRules.nextLevel(p.level);
        return Component.text("账号 Lv." + p.level + " · 经验 " + level, NamedTextColor.GOLD)
                .append(Component.text(" · " + RankRules.division(p.rankPoints) + " · 排位分 " + p.rankPoints, NamedTextColor.AQUA))
                .append(Component.text("\n" + (p.level >= required ? "可报名排位" : "排位需 Lv." + required)
                        + " · 撤离 " + p.stat("extracts") + " 次 · 阵亡 " + p.stat("deaths") + " 次 · /cv report 查看战报",
                        NamedTextColor.GRAY));
    }

    public static Component report(Profile p, int number, boolean settlement) {
        if (number < 1 || number > RaidProgress.HISTORY) {
            return Component.text("用法 /cv report [1–" + RaidProgress.HISTORY + "]，1 为最近一场。", NamedTextColor.RED);
        }
        if (number > p.reports.size() || p.reports.get(number - 1) == null) {
            return Component.text("暂无这场战报 · 已记录 " + p.reports.size() + " 场", NamedTextColor.GRAY);
        }
        var r = p.reports.get(number - 1);
        String title = settlement ? "行动结算" : "战报 #" + number + " · " + DATE.format(Instant.ofEpochMilli(r.time));
        String value = r.profit != null ? "净收益 ◈" + r.profit : r.lostValue != 0 ? "损失 ◈" + r.lostValue : "带出 ◈" + r.extractedValue;
        String points = r.rankDelta > 0 ? "+" + r.rankDelta : Integer.toString(r.rankDelta);
        var lines = Component.text().append(Component.text(title + " · " + r.map + " · " + r.tier, NamedTextColor.GOLD))
                .append(Component.text("\n" + r.outcome + " · " + r.seconds / 60 + "分" + r.seconds % 60 + "秒 · " + value, NamedTextColor.WHITE))
                .append(Component.text("\n干员 " + r.kills + " · 守卫 " + r.aiKills + " · 经验 +" + r.xp, NamedTextColor.AQUA))
                .append(Component.text(" · 排位分 " + points, r.rankDelta < 0 ? NamedTextColor.RED : NamedTextColor.GREEN));
        if (r.levelReward != null) lines.append(Component.text(" · 升级奖励 ◈" + r.levelReward, NamedTextColor.GOLD));
        if (settlement) lines.append(Component.text("\n当前 Lv." + p.level + " · " + RankRules.division(p.rankPoints)
                + " · " + p.rankPoints + " 分", NamedTextColor.GRAY));
        return lines.build();
    }
}
