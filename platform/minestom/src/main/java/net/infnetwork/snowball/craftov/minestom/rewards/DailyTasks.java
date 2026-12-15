package net.infnetwork.snowball.craftov.minestom.rewards;

import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.infnetwork.snowball.craftov.minestom.rank.RankRules;
import net.infnetwork.snowball.craftov.minestom.trader.Trader.Result;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.profile.Profile.TaskState;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

/** Three different contracts per account day. Events are applied to the current deployment's profile. */
public final class DailyTasks {
    private static final int COUNT = 3;
    private static final Map<?, ?> CONFIG = (Map<?, ?>) ContentTables.CONFIG.get("tasks");
    public static final long COST = ((Number) CONFIG.get("reroll-cost")).longValue();
    public static final long BONUS = ((Number) CONFIG.get("all-done-bonus")).longValue();

    public enum Kind {
        AI_KILL("击败敌兵"), HEADSHOT("爆头击败敌兵"), MELEE_KILL("近战击败敌兵"), BOSS_KILL("击败首领"),
        PLAYER_KILL("击败其他干员"), SEARCH("首次搜索物资箱"), EXTRACT("成功撤离"),
        EXTRACT_MAP("指定地图撤离"), EXTRACT_VALUE("单局净收益");
        final String label;
        Kind(String label) { this.label = label; }
    }

    private final Map<String, String> maps;
    private final List<Kind> pool;
    private final Clock clock;
    private final RandomGenerator random;

    public static DailyTasks practice() {
        return new DailyTasks(Map.of(), false, false, Clock.systemDefaultZone(), ThreadLocalRandom.current());
    }

    public static DailyTasks forWorlds(Worlds worlds) {
        var maps = new java.util.LinkedHashMap<String, String>();
        boolean guards = false, bosses = false;
        for (String id : worlds.maps()) {
            if (!worlds.test(id)) maps.put(id, worlds.name(id));
            guards |= !worlds.guards(id).posts().isEmpty();
            bosses |= !worlds.guards(id).bosses().isEmpty();
        }
        return new DailyTasks(maps, guards, bosses, Clock.systemDefaultZone(), ThreadLocalRandom.current());
    }

    DailyTasks(Map<String, String> maps, boolean guards, boolean bosses, Clock clock, RandomGenerator random) {
        this.maps = Map.copyOf(maps);
        this.clock = clock;
        this.random = random;
        // The current encounter service confirms guards and bosses but has no special-hit events.
        // Completed legacy objectives remain readable when unfinished ones are replaced.
        pool = new ArrayList<>(List.of(Kind.PLAYER_KILL, Kind.SEARCH, Kind.EXTRACT, Kind.EXTRACT_VALUE));
        if (!maps.isEmpty()) pool.add(Kind.EXTRACT_MAP);
        if (guards || bosses) pool.add(Kind.AI_KILL);
        if (bosses) pool.add(Kind.BOSS_KILL);
    }

    public long today() { return LocalDateTime.now(clock).minusHours(4).toLocalDate().toEpochDay(); }

    /** Refresh in a new list so the previous profile can be restored on a failed write. */
    public boolean refresh(Profile p) {
        long day = today();
        boolean reset = p.taskDay != day || p.tasks.size() != COUNT;
        List<TaskState> tasks = reset ? new ArrayList<>() : new ArrayList<>(p.tasks);
        Set<String> used = new HashSet<>();
        for (TaskState task : tasks) if (task != null) used.add(task.kind);
        boolean changed = reset;
        for (int i = 0; i < COUNT; i++) {
            if (!reset) {
                TaskState task = tasks.get(i);
                if (task != null && (task.done || !retired(task))) continue;
            }
            TaskState next = roll(used);
            if (reset) tasks.add(next);
            else tasks.set(i, next);
            used.add(next.kind);
            changed = true;
        }
        if (changed) {
            p.taskDay = day;
            p.tasks = tasks;
        }
        return changed;
    }

    private boolean retired(TaskState task) {
        // Only migrate known unsupported objectives. Preserve unfamiliar records for newer hosts.
        if (Kind.HEADSHOT.name().equals(task.kind) || Kind.MELEE_KILL.name().equals(task.kind)) return true;
        return Kind.EXTRACT_MAP.name().equals(task.kind) && (task.map == null || !maps.containsKey(task.map));
    }

    public Result reroll(Profile p, int index, long day, String expected) {
        if (index < 0 || index >= COUNT || p.tasks.size() != COUNT || day != today() || day != p.taskDay) {
            return new Result(false, "任务已刷新，请重新查看。");
        }
        TaskState old = p.tasks.get(index);
        if (!expected.equals(old.kind) || old.done) return new Result(false, "任务已更换或已完成。");
        if (p.money < COST) return new Result(false, "块币不足，更换任务需要 ◈" + COST);
        Set<String> used = new HashSet<>();
        p.tasks.forEach(task -> used.add(task.kind));
        TaskState next = roll(used);
        p.tasks = new ArrayList<>(p.tasks);
        p.tasks.set(index, next);
        p.money -= COST;
        p.earnedInRaid(-COST);
        return new Result(true, "已更换任务 · -◈" + COST + " · " + describe(next));
    }

    private TaskState roll(Set<String> exclude) {
        var choices = pool.stream().filter(kind -> !exclude.contains(kind.name())).toList();
        Kind kind = choices.get(random.nextInt(choices.size()));
        TaskState task = new TaskState();
        task.kind = kind.name();
        switch (kind) {
            case AI_KILL -> { task.target = 5 + random.nextInt(8); task.reward = 1500 * task.target; }
            case HEADSHOT -> { task.target = 3 + random.nextInt(4); task.reward = 3000 * task.target; }
            case MELEE_KILL -> { task.target = 1 + random.nextInt(2); task.reward = 9000 * task.target; }
            case BOSS_KILL -> { task.target = 1; task.reward = 45000; }
            case PLAYER_KILL -> { task.target = 1 + random.nextInt(2); task.reward = 16000 * task.target; }
            case SEARCH -> { task.target = 8 + random.nextInt(10); task.reward = 900 * task.target; }
            case EXTRACT -> { task.target = 1 + random.nextInt(3); task.reward = 7000 * task.target; }
            case EXTRACT_MAP -> {
                task.map = List.copyOf(maps.keySet()).get(random.nextInt(maps.size()));
                task.mapName = maps.get(task.map);
                task.target = 1;
                task.reward = 12000;
            }
            case EXTRACT_VALUE -> { task.target = (3 + random.nextInt(10)) * 10000L; task.reward = Math.round(task.target * 0.3); }
        }
        task.xp = 300 + task.reward / 40;
        return task;
    }

    public static String describe(TaskState t) {
        Kind kind;
        try { kind = Kind.valueOf(t.kind); }
        catch (IllegalArgumentException e) { return "旧版任务"; }
        return switch (kind) {
            case EXTRACT_MAP -> "从「" + (t.mapName == null ? t.map : t.mapName) + "」撤离";
            case EXTRACT_VALUE -> "单局净收益达到 ◈" + t.target;
            default -> kind.label + " " + t.progress + "/" + t.target;
        };
    }

    public List<String> event(Profile p, Kind kind) {
        refresh(p);
        var messages = new ArrayList<String>();
        for (TaskState task : p.tasks) {
            if (!task.done && kind.name().equals(task.kind)) advance(p, task, messages);
        }
        return messages;
    }

    public void extraction(Profile p, String map, long profit, List<String> messages) {
        refresh(p);
        for (TaskState task : p.tasks) {
            if (task.done) continue;
            if (Kind.EXTRACT.name().equals(task.kind) || Kind.EXTRACT_MAP.name().equals(task.kind) && map.equals(task.map)
                    || Kind.EXTRACT_VALUE.name().equals(task.kind) && profit >= task.target) advance(p, task, messages);
        }
    }

    private void advance(Profile p, TaskState task, List<String> messages) {
        boolean value = Kind.EXTRACT_VALUE.name().equals(task.kind);
        task.progress = value ? task.target : Math.min(task.target, task.progress + 1);
        if (task.progress < task.target) {
            if (!Kind.SEARCH.name().equals(task.kind) || task.progress % 5 == 0) messages.add("每日任务 · " + describe(task));
            return;
        }
        task.done = true;
        p.money = Math.addExact(p.money, task.reward);
        p.earnedInRaid(task.reward);
        p.statInRaid("tasks_done", 1);
        int level = p.level;
        RankRules.INSTANCE.grantXp(p, task.xp);
        messages.add("每日任务完成 · " + describe(task) + " · +◈" + task.reward + " · +" + task.xp + " 经验");
        if (p.level > level) messages.add("账号升级至 Lv." + p.level);
        if (p.tasks.stream().allMatch(t -> t.done)) {
            p.money = Math.addExact(p.money, BONUS);
            p.earnedInRaid(BONUS);
            messages.add("今日任务全部完成 · 额外奖励 ◈" + BONUS);
        }
    }
}
