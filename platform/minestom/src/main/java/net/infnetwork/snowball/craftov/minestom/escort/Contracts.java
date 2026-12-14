package net.infnetwork.snowball.craftov.minestom.escort;

import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.EscortPayment;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;

/** The hall lives for one server run. Only a committed client outcome can spend its escrow. */
public final class Contracts {
    public static final List<Long> REWARDS = List.of(20000L, 50000L, 100000L, 250000L);
    public static final double FAILURE = ((Number) ((Map<?, ?>) ContentTables.CONFIG.get("escort")).get("failure-share")).doubleValue();
    public record Listing(String id, UUID client, String name, long reward, List<UUID> guards, boolean locked) {}
    public record Edit(UUID client, String name, long reward, @Nullable String cancel) {}
    private static final class Job {
        final String id = UUID.randomUUID().toString().substring(0, 8);
        final UUID client;
        final String name;
        final long reward;
        final List<UUID> guards = new ArrayList<>();
        final Set<UUID> eligible = new HashSet<>();
        final Set<UUID> finished = new HashSet<>();
        @Nullable String raid;
        boolean writing;
        Job(Edit order) { client = order.client; name = order.name; reward = order.reward; }
        Listing listing() { return new Listing(id, client, name, reward, List.copyOf(guards), raid != null); }
    }

    private final Map<String, Job> jobs = new LinkedHashMap<>();
    private final Map<UUID, Job> members = new HashMap<>();
    private final Map<UUID, String> service = new HashMap<>();

    public synchronized List<Listing> listings() {
        return jobs.values().stream().filter(j -> !j.writing).map(Job::listing).toList();
    }

    public synchronized @Nullable Listing current(UUID id) {
        Job job = members.get(id);
        return job == null ? null : job.listing();
    }

    private String busy(Job job, UUID id, String action) {
        if (job.client.equals(id)) return (job.raid != null ? "你的护航委托正在行动中，这局结束后才能" : "你已经发布了一份护航委托，取消后才能") + action + "。";
        return "你正在护航 " + job.name + (job.raid != null ? "，老板这局结束后才能" : "，离开其小队后才能") + action + "。";
    }

    public synchronized @Nullable String refusal(Profile p, Edit edit) {
        if (!p.uuid.equals(edit.client) || p.activeRaid != null || p.deployment != null) return "请先返回大厅。";
        Job job = members.get(edit.client);
        if (job != null && job.writing) return "委托正在保存。";
        if (edit.cancel != null) {
            if (job == null || !job.client.equals(edit.client) || !job.id.equals(edit.cancel)) return "该委托已失效。";
            if (job.raid != null) return "行动进行中，无法取消。";
            if (p.escortEscrow != job.reward || edit.reward != job.reward || p.money > Long.MAX_VALUE - job.reward) return "托管金额异常。";
        } else {
            if (job != null) return busy(job, edit.client, "发布新的委托");
            if (!REWARDS.contains(edit.reward)) return "请选择大厅中的赏金档位。";
            if (p.escortEscrow != 0) return "尚有未处理的托管款。";
            if (p.money < edit.reward) return "块币不足以托管 ◈" + edit.reward;
        }
        return null;
    }

    /** Hold the membership slot while the account writer persists both fields. */
    public synchronized void begin(Profile p, Edit edit) {
        String error = refusal(p, edit);
        if (error != null) throw new IllegalStateException(error);
        Job job;
        if (edit.cancel == null) {
            do { job = new Job(edit); } while (jobs.containsKey(job.id));
            jobs.put(job.id, job);
            members.put(p.uuid, job);
            p.money -= job.reward;
            p.escortEscrow = job.reward;
        } else {
            job = members.get(p.uuid);
            p.money += job.reward;
            p.escortEscrow = 0;
        }
        job.writing = true;
    }

    public synchronized void complete(Profile p, Edit edit, boolean success) {
        Job job = members.get(p.uuid);
        if (job == null || !job.writing) throw new IllegalStateException("No pending contract");
        job.writing = false;
        if (!success) {
            p.money += edit.cancel == null ? job.reward : -job.reward;
            p.escortEscrow = edit.cancel == null ? 0 : job.reward;
        }
        if (success == (edit.cancel != null)) remove(job);
    }

    private void remove(Job job) {
        jobs.remove(job.id);
        members.remove(job.client, job);
        for (UUID guard : job.guards) members.remove(guard, job);
    }

    public synchronized @Nullable String accept(UUID guard, String id, BiFunction<UUID, UUID, @Nullable String> join) {
        Job job = jobs.get(id);
        if (job == null || job.writing || job.raid != null) return "该委托已不可接取。";
        if (job.client.equals(guard)) return "不能接取自己的委托。";
        Job held = members.get(guard);
        if (held != null) return held == job ? "你已经接取了这份委托。" : busy(held, guard, "接取别的委托");
        if (job.guards.size() >= 2) return "该委托护航名额已满。";
        String refusal = join.apply(job.client, guard);
        if (refusal != null) return refusal;
        job.guards.add(guard);
        members.put(guard, job);
        return null;
    }

    public synchronized void leave(UUID id) {
        Job job = members.get(id);
        if (job == null || job.raid != null) return;
        if (job.client.equals(id)) {
            for (UUID guard : job.guards) members.remove(guard, job);
            job.guards.clear();
        } else {
            job.guards.remove(id);
            members.remove(id, job);
        }
    }

    /** Membership is frozen against the actual starting squad, including any fill players. */
    public synchronized void lock(String raid, List<UUID> roster) {
        for (UUID client : roster) {
            Job job = members.get(client);
            if (job == null || !client.equals(job.client) || job.writing || job.raid != null || job.guards.isEmpty()) continue;
            job.raid = raid;
            for (UUID guard : job.guards) if (roster.contains(guard)) job.eligible.add(guard);
        }
    }

    public synchronized List<UUID> deploymentOrder(List<UUID> roster) {
        return roster.stream().sorted(java.util.Comparator.comparing(id -> {
            Job job = members.get(id);
            return job != null && job.client.equals(id) && job.raid != null;
        })).toList();
    }

    public synchronized void deployed(UUID id, String raid, boolean success) {
        Job job = members.get(id);
        if (job == null || !raid.equals(job.raid) || !job.eligible.contains(id)) return;
        if (success) service.put(id, raid);
        else job.eligible.remove(id);
    }

    public synchronized boolean serving(UUID id, String raid) { return raid.equals(service.get(id)); }

    public synchronized @Nullable EscortPayment payment(UUID client, String raid, boolean extracted) {
        Job job = members.get(client);
        if (job == null || !client.equals(job.client) || !raid.equals(job.raid)) return null;
        var paid = job.eligible.stream().filter(id -> serving(id, raid) || job.finished.contains(id)).toList();
        long pool = extracted ? job.reward : Math.round(job.reward * Math.clamp(FAILURE, 0, 1));
        Map<UUID, Long> shares = new LinkedHashMap<>();
        for (UUID id : paid) shares.put(id, pool / paid.size());
        return new EscortPayment(client, job.reward, shares);
    }

    public synchronized void finished(UUID id, String raid, boolean voided) {
        service.remove(id, raid);
        Job job = members.get(id);
        if (job == null || !raid.equals(job.raid)) return;
        if (!job.client.equals(id)) {
            if (voided) job.eligible.remove(id);
            else if (job.eligible.contains(id)) job.finished.add(id);
        } else if (voided) {
            job.raid = null;
            job.eligible.clear();
            job.finished.clear();
            for (UUID guard : job.guards) service.remove(guard, raid);
        } else remove(job);
    }

    public synchronized Map<UUID, Long> outstanding() {
        var held = new HashMap<UUID, Long>();
        for (Job job : jobs.values()) held.put(job.client, job.reward);
        return held;
    }
}
