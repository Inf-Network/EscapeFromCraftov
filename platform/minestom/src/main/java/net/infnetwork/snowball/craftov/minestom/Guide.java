package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

/** The six Paper guide bits survive reordering, skipping the briefing and switching platforms. */
final class Guide {
    static final Guide RULES = new Guide(ContentTables.CONFIG);
    final boolean enabled, briefing, training;
    final int reward, cooldown, countdown, downTicks, hp;
    final List<Double> speeds;

    Guide(Map<String, Object> config) {
        var tutorial = (Map<?, ?>) config.get("tutorial");
        enabled = Boolean.TRUE.equals(tutorial.get("enabled"));
        briefing = Boolean.TRUE.equals(tutorial.get("briefing"));
        reward = (int) tutorial.get("reward");
        var course = (Map<?, ?>) config.get("training");
        training = Boolean.TRUE.equals(course.get("enabled"));
        cooldown = (int) course.get("cooldown-seconds") * 20;
        countdown = (int) course.get("switch-countdown-seconds") * 20;
        var range = (Map<?, ?>) config.get("range");
        var targets = (Map<?, ?>) range.get("targets");
        hp = (int) targets.get("hp");
        downTicks = (int) targets.get("down-seconds") * 20;
        speeds = ((List<?>) range.get("moving-speeds")).stream().map(n -> ((Number) n).doubleValue()).toList();
    }

    enum Step {
        TERMINAL(0, "打开战术终端 · /cv"), RANGE(1, "进入个人靶场 · /cv range"),
        FOV(5, "检查 FOV 特效 · /cv fov ok"), MODULE(2, "在靶场试装配件"),
        DEPLOY(3, "开始行动或完成训练"), EXTRACT(4, "成功撤离");
        final int bit;
        final String hint;
        Step(int bit, String hint) { this.bit = 1 << bit; this.hint = hint; }

        LobbyStations.@Nullable Station station() {
            return switch (this) {
                case RANGE, MODULE -> LobbyStations.Station.RANGE;
                case DEPLOY, EXTRACT -> LobbyStations.Station.DEPLOY;
                case TERMINAL, FOV -> null;
            };
        }
    }

    boolean active(Profile p) {
        return enabled && !p.tutorialDone && (p.tutorialMask != 0 || p.stat("extracts") == 0);
    }

    private boolean guided(Profile p) { return active(p) && !p.guideMuted; }

    // A player can enter a raid before completing any of the lobby steps.
    boolean needsExitHint(Profile p) {
        return guided(p) && (p.tutorialMask & Step.EXTRACT.bit) == 0;
    }

    @Nullable Step next(Profile p) {
        if (guided(p)) {
            for (Step step : Step.values()) if ((p.tutorialMask & step.bit) == 0) return step;
        }
        return null;
    }

    // A private practice world records bits only. A full unpaid mask survives a disconnect
    // between the last exercise and arrival in the lobby.
    boolean record(Profile p, Step... steps) {
        if (!active(p)) return false;
        int before = p.tutorialMask;
        for (Step step : steps) p.tutorialMask |= step.bit;
        return before != p.tutorialMask;
    }

    boolean advance(Profile p, Step... steps) {
        boolean changed = record(p, steps);
        if (active(p) && (p.tutorialMask & 63) == 63) {
            p.tutorialDone = true;
            p.money += reward;
            return true;
        }
        return changed;
    }
}
