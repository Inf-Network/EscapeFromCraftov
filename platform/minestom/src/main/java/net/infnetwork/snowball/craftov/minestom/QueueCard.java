package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.TerminalMenu.Tier;

import java.util.Map;

/** One visible map's deployment snapshot. Counts are players, capacity is squads per raid. */
record QueueCard(String name, int minutes, int capacity, Map<Tier, Integer> waiting) {
    QueueCard {
        waiting = Map.copyOf(waiting);
    }

    private String limit() { return "每局最多 " + capacity + " 队"; }

    private String count(Tier tier) { return "等待 " + waiting.get(tier) + " 人"; }

    String summary(Tier tier) { return count(tier) + " · " + limit(); }

    String tierHint(Tier tier) {
        return waiting.containsKey(tier) ? tier.label + " · " + count(tier) + "\n" + limit() : "这张地图不开放该难度";
    }

    String mapHint(Tier selected) {
        var hint = new StringBuilder(name).append(" · ").append(minutes).append(" 分钟\n").append(limit());
        for (Tier tier : Tier.values()) {
            if (!waiting.containsKey(tier)) continue;
            hint.append('\n');
            if (tier == selected) hint.append("▶ ");
            hint.append(tier.label).append(" · ").append(count(tier));
        }
        return hint.toString();
    }
}
