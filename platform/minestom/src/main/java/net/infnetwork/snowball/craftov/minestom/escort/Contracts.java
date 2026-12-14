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
        final Set<UUID> arrived = new HashSet<>();
        final Set<UUID> departed = new HashSet<>();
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
        if (job == null) return;
        if (job.raid != null) {
            // Leaving during a live job keeps the frozen share, but a void reopens a lobby job.
            job.departed.add(id);
            return;
        }
        if (job.client.equals(id)) {
            for (UUID guard : job.guards) members.remove(guard, job);
            job.guards.clear();
        } else {
            job.guards.remove(id);
            members.remove(id, job);
        }
    }

    /** A rejected signup is withdrawn as a group. Check clients before removing any guards,
     * otherwise roster order could turn an accepted job into an open, non-refundable one. */
    public synchronized List<Edit> withdrawn(List<UUID> signup) {
        List<Edit> cancellations = new ArrayList<>();
        for (UUID id : signup) {
            Job job = members.get(id);
            if (job == null || job.writing || job.raid != null) continue;
            if (job.client.equals(id) && !job.guards.isEmpty()) {
                cancellations.add(new Edit(id, job.name, job.reward, job.id));
            } else if (!signup.contains(job.client)) leave(id);
        }
        return List.copyOf(cancellations);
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

    /** A saved deployment can precede world transfer by many ticks. Only the first completed
     * transfer of this seat qualifies. A later disconnect or early extraction keeps the share. */
    public synchronized void arrived(UUID id, String raid) {
        Job job = members.get(id);
        if (job == null || !raid.equals(job.raid)) return;
        if (job.client.equals(id)) job.arrived.add(id);
        else if (job.eligible.contains(id) && job.arrived.add(id)) service.put(id, raid);
    }

    private void unlock(Job job) {
        for (UUID guard : job.guards) service.remove(guard, job.raid);
        job.raid = null;
        job.eligible.clear();
        job.arrived.clear();
        for (UUID id : job.departed) leave(id);
        job.departed.clear();
    }

    /** A failed map launch can have locked clients whose seats were never constructed. */
    public synchronized void abortLaunch(String raid) {
        for (Job job : jobs.values()) {
            if (raid.equals(job.raid) && !job.arrived.contains(job.client)) unlock(job);
        }
    }

    /** Discard eligibility on an uncertain write. Disk recovery alone owns the escrow now. */
    public synchronized void failed(UUID id, String raid) {
        service.remove(id, raid);
        Job job = members.get(id);
        if (job == null || !raid.equals(job.raid)) return;
        if (job.client.equals(id)) {
            unlock(job);
            remove(job);
        } else {
            job.eligible.remove(id);
            job.arrived.remove(id);
            job.guards.remove(id);
            members.remove(id, job);
        }
    }

    public synchronized boolean serving(UUID id, String raid) { return raid.equals(service.get(id)); }

    public synchronized @Nullable EscortPayment payment(UUID client, String raid, boolean extracted) {
        Job job = members.get(client);
        if (job == null || !client.equals(job.client) || !raid.equals(job.raid)) return null;
        List<UUID> paid = job.arrived.contains(client)
                ? job.eligible.stream().filter(job.arrived::contains).toList() : List.of();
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
            if (voided || !job.arrived.contains(id)) {
                job.eligible.remove(id);
                job.arrived.remove(id);
            }
        } else if (voided) unlock(job);
        else remove(job);
    }

    public synchronized Map<UUID, Long> outstanding() {
        var held = new HashMap<UUID, Long>();
        for (Job job : jobs.values()) held.put(job.client, job.reward);
        return held;
    }
}
