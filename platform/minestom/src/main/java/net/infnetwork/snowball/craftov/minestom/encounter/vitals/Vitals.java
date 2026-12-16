package net.infnetwork.snowball.craftov.minestom.encounter.vitals;

import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.InjuryRecap.Result;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.VitalRules.Effect;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.VitalRules.Med;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.EntityPose;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.attribute.Attribute;
import net.minestom.server.entity.attribute.AttributeModifier;
import net.minestom.server.entity.attribute.AttributeOperation;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

/** One raid's 100-point health, timed knockdowns, teammate rescues and carried medical supplies. */
public final class Vitals {
    private static final VitalRules RULES = VitalRules.DEFAULT;
    private static final Key SPEED = Key.key("craftov:vitals");
    private static final double MAX_HP = 100;
    private static final int BLEED_TICKS = 30;
    private final RaidAccess access;
    private final RandomGenerator random;
    private final Map<UUID, State> states = new HashMap<>();
    private final Set<UUID> finished = new HashSet<>();
    private final Map<UUID, InjuryRecap.History> recaps = new HashMap<>();
    private long now;
    private boolean closed;

    private record Use(int slot, ItemRecord item, Med med, long end, boolean held) {}
    private record Rescue(UUID helper, Pos origin, long end, int total) {}

    private static final class State {
        final UUID id;
        final VitalsFeedback feedback = new VitalsFeedback();
        @Nullable Player player;
        double hp = MAX_HP;
        int downs;
        double downTicks;
        @Nullable UUID source;
        String cause = "倒地超时";
        Wounds wounds = new Wounds();
        long nextBleed;
        long painkillerUntil;
        long adrenalineUntil;
        long getUpUntil;
        long updated;
        @Nullable Use use;
        @Nullable Rescue rescue;
        // Reverse link only. Both players read the patient's single rescue clock.
        @Nullable State helping;
        double speed;
        long nextHint;
        long recoveryStripUntil;

        State(UUID id, long now) {
            this.id = id;
            updated = now;
            nextBleed = now + BLEED_TICKS;
        }
    }

    public Vitals(RaidAccess access) {
        this(access, ThreadLocalRandom.current());
    }

    Vitals(RaidAccess access, RandomGenerator random) {
        this.access = access;
        this.random = random;
    }

    /** Settlement can read this after removal, without rebinding the player or advancing the clock. */
    public InjuryRecap recap(UUID id) {
        var history = recaps.get(id);
        return history == null ? InjuryRecap.EMPTY : history.snapshot();
    }

    private void record(State s, String cause, double before, Result result) {
        if (result == Result.RECOVERED && s.hp == before) return;
        Double after = result == Result.ELIMINATED ? null : s.hp;
        recaps.computeIfAbsent(s.id, ignored -> new InjuryRecap.History())
                .add(new InjuryRecap.Entry(now, cause, before, after, result, s.player == null));
    }

    public int health(UUID id) {
        State state = states.get(id);
        return state == null ? 100 : Math.clamp((int) Math.ceil(state.hp), 0, 100);
    }

    public String status(Player player) {
        State s = states.get(player.getUuid());
        int hp = health(player.getUuid());
        return "生命 " + hp + "/100 · " + (s != null && s.downTicks > 0 ? "倒地" : "正常");
    }

    /** Both durations are game ticks. Down marks the countdown shown outside rescue and self-revival. */
    public record Progress(String label, int remaining, int total, boolean down) {}

    /** Read the live action without binding a connection, advancing time or performing rescue checks. */
    public @Nullable Progress progress(UUID id) {
        State s = states.get(id);
        if (s == null || s.player == null) return null;
        if (s.use == null && s.downTicks <= 0 && s.helping == null) return null;
        if (!active(s.player)) return null;
        Use use = s.use;
        if (use != null && use.end() > now) {
            if (tooLate(s, use)) {
                return new Progress("自救时间不足", (int) Math.ceil(s.downTicks), downDuration(s.downs), true);
            }
            String label = use.med().effect() == Effect.SELF_REVIVE
                    ? "自救" : "使用" + access.catalog().name(use.item().id);
            return new Progress(label, (int) (use.end() - now), use.med().ticks(), false);
        }
        State patient = s.rescue != null ? s : s.helping;
        if (patient != null && patient.rescue != null) {
            Rescue rescue = patient.rescue;
            State other = patient == s ? states.get(rescue.helper()) : patient;
            if (other != null && other.player != null && active(other.player) && rescue.end() > now) {
                return new Progress(patient == s ? "被救援" : "救援队友",
                        (int) (rescue.end() - now), rescue.total(), false);
            }
        }
        if (s.downTicks <= 0) return null;
        return new Progress("倒地 · " + downAdvice(s), (int) Math.ceil(s.downTicks), downDuration(s.downs), true);
    }

    private static int downDuration(int downs) {
        return downs == 1 ? RULES.firstTicks() : RULES.secondTicks();
    }

    /** A read-only snapshot taken on demand, without binding a player or advancing any timers. */
    public record Condition(int health, int downs, int downSeconds, int rescueSeconds, int painkillerSeconds,
                            int adrenalineSeconds, List<Injury> injuries) {
        public Condition { injuries = List.copyOf(injuries); }
    }

    public record Injury(String part, boolean lightBleed, boolean heavyBleed, boolean fracture) {}

    public Condition condition(UUID id) {
        State s = states.get(id);
        if (s == null) return new Condition(health(id), 0, 0, 0, 0, 0, List.of());
        var injuries = new ArrayList<Injury>();
        for (var part : Wounds.Part.values()) {
            boolean light = s.wounds.has(part, VitalRules.Wound.LIGHT_BLEED);
            boolean heavy = s.wounds.has(part, VitalRules.Wound.HEAVY_BLEED);
            boolean fracture = s.wounds.has(part, VitalRules.Wound.FRACTURE);
            if (!light && !heavy && !fracture) continue;
            String label = switch (part) {
                case HEAD -> "头部";
                case CHEST -> "胸部";
                case STOMACH -> "腹部";
                case LEFT_ARM -> "左臂";
                case RIGHT_ARM -> "右臂";
                case LEFT_LEG -> "左腿";
                case RIGHT_LEG -> "右腿";
            };
            injuries.add(new Injury(label, light, heavy, fracture));
        }
        return new Condition(health(id), s.downs, (int) Math.ceil(s.downTicks / 20),
                s.rescue == null ? 0 : secondsLeft(s.rescue.end()), secondsLeft(s.painkillerUntil),
                secondsLeft(s.adrenalineUntil), injuries);
    }

    private int secondsLeft(long until) {
        return (int) Math.ceilDiv(Math.max(0L, until - now), 20);
    }

    public boolean boosted(UUID id) {
        State state = states.get(id);
        return state != null && now < state.adrenalineUntil;
    }

    public boolean blocksSlide(UUID id) {
        State s = states.get(id);
        return s != null && (s.downTicks > 0 || s.use != null || s.helping != null
                || now >= s.painkillerUntil && s.wounds.legs() > 0);
    }

    /** The original knockdown attribution survives the shorter combat logout window. */
    public @Nullable UUID downedBy(UUID id) {
        State s = states.get(id);
        return s != null && s.downTicks > 0 ? s.source : null;
    }

    public boolean downed(UUID id) {
        State s = states.get(id);
        return s != null && s.downTicks > 0;
    }

    private boolean active(Player player) {
        return !closed && !finished.contains(player.getUuid()) && player.getInstance() == access.world()
                && access.active(player);
    }

    private State bind(Player player) {
        State s = states.computeIfAbsent(player.getUuid(), id -> new State(id, now));
        if (s.player != player) {
            if (s.player != null) disconnect(s.id);
            s.player = player;
            display(s);
        }
        return s;
    }

    public void tick(long now) {
        if (closed || now < this.now) return;
        this.now = now;
        for (Player player : List.copyOf(access.players())) if (active(player)) bind(player);
        // Elimination can synchronously release a seat. Never traverse a live seat collection here.
        for (State s : List.copyOf(states.values())) {
            if (states.get(s.id) != s || now <= s.updated) continue;
            if (s.player != null && !active(s.player)) disconnect(s.id);
            long elapsed = now - s.updated;
            s.updated = now;
            if (s.downTicks > 0) {
                if (s.player != null && !standingMate(s.id) && injectorSlot(access.inventory(s.id)) < 0) {
                    record(s, "倒地后无法获救", s.hp, Result.ELIMINATED);
                    eliminate(s, s.source, s.cause);
                    continue;
                }
                if (!rescue(s)) {
                    s.downTicks -= elapsed;
                    if (s.downTicks <= 0) {
                        record(s, "倒地超时", s.hp, Result.ELIMINATED);
                        eliminate(s, s.source, s.cause);
                        continue;
                    }
                }
                if (s.downTicks > 0 && s.player != null && s.rescue == null && s.use == null) {
                    bar(s, "倒地 · 剩余 " + (long) Math.ceil(s.downTicks / 20) + " 秒");
                }
            } else if (now >= s.nextBleed) {
                tickBleed(s);
            }
            if (states.get(s.id) != s || s.player == null) continue;
            if (s.use != null) continueUse(s, s.player, s.use);
            display(s);
        }
    }

    private void tickBleed(State s) {
        long first = s.nextBleed;
        long periods = 1 + (now - first) / BLEED_TICKS;
        s.nextBleed += periods * BLEED_TICKS;
        double bleed = s.wounds.bleed();
        if (bleed <= 0) return;
        // A delayed update can straddle grace. Discard protected deadlines without
        // shifting the next one or shielding a detached seat.
        if (s.player != null) {
            for (long due = first; due < s.nextBleed; due += BLEED_TICKS) {
                if (access.rejoinProtectedAt(s.id, due)) periods--;
            }
        }
        if (periods > 0) damage(s, s.wounds.source(), bleed * periods, "失血");
    }

    public boolean hit(Player victim, @Nullable UUID source, double points, String cause) {
        if (!active(victim) || !Double.isFinite(points) || points <= 0
                || source != null && access.allies(victim.getUuid(), source)) return false;
        State s = bind(victim);
        interrupt(s.id);
        if (s.downTicks > 0) {
            if (source != null && !source.equals(s.id)) {
                s.source = source;
                s.cause = cause;
            }
            s.downTicks -= points * 12; // Paper removes 0.6 seconds per point.
            // The latest event can differ from the existing elimination credit.
            record(s, cause, s.hp, s.downTicks <= 0 ? Result.ELIMINATED : Result.DOWN_HIT);
            if (s.downTicks <= 0) eliminate(s, s.source, s.cause);
            return true;
        }
        double before = s.hp;
        s.wounds.roll(source, points, cause, random);
        damage(s, source, points, cause);
        if (states.get(s.id) == s) {
            if (s.downTicks == 0 && s.hp < before) s.feedback.hurt(access.feedbackTick(now));
            display(s);
        }
        return true;
    }

    /** A detached seat has no connection or rescue prompt. Keep the same health across reconnects. */
    public boolean detachedHit(UUID id, @Nullable UUID source, double points) {
        if (closed || finished.contains(id) || !Double.isFinite(points) || points <= 0) return false;
        if (source != null && (source.equals(id) || access.allies(id, source))) return false;
        State s = states.computeIfAbsent(id, key -> new State(key, now));
        if (s.player != null || s.downTicks > 0) return false;
        damage(s, source, points, source == null ? "区域事件" : "留场角色");
        return true;
    }

    public boolean pulse(Player player) {
        if (!active(player) || downed(player.getUuid())) return false;
        State s = bind(player);
        double before = s.hp;
        s.hp = Math.min(MAX_HP, s.hp + 30);
        s.wounds.clearBleeds();
        record(s, "技能恢复", before, Result.RECOVERED);
        display(s);
        return true;
    }

    private void damage(State s, @Nullable UUID source, double points, String cause) {
        double before = s.hp;
        if (s.hp > points) {
            s.hp -= points;
            record(s, cause, before, Result.HURT);
            return;
        }
        Player player = s.player;
        if (player == null || s.downs >= RULES.maxDowns() || !standingMate(s.id) && injectorSlot(access.inventory(s.id)) < 0) {
            record(s, cause, before, Result.ELIMINATED);
            eliminate(s, source, cause);
            return;
        }
        interrupt(s.id);
        s.use = null;
        clearRecoveryStrip(s);
        s.hp = 1;
        s.downTicks = downDuration(++s.downs);
        s.updated = now;
        s.source = source;
        s.cause = cause;
        record(s, cause, before, Result.DOWNED);
        if (player.getOpenInventory() != null) player.closeInventory();
        // The matched pack already shows live advice. Even a single chat line remains over
        // the vanilla health panel when a quick recovery brings the panel back.
        if (!access.vitalsPack(player)) player.sendMessage("第" + s.downs + "次倒地 · " + downAdvice(s));
        for (Player mate : access.players()) {
            if (ally(s.id, mate)) mate.sendMessage("队友 " + access.name(player) + " 倒地"
                    + (downed(mate.getUuid()) ? "。" : "，靠近并右键救援。"));
        }
    }

    private boolean ally(UUID id, Player other) {
        return !id.equals(other.getUuid()) && active(other) && access.allies(id, other.getUuid());
    }

    private boolean standingMate(UUID id) {
        for (Player mate : access.players()) if (ally(id, mate) && !downed(mate.getUuid())) return true;
        return false;
    }

    // Advice is personal and live. The command uses the first eligible carry cell, and a
    // self-revival must finish strictly before expiry. A teammate's rescue pauses expiry.
    private String downAdvice(State s) {
        boolean hasMate = standingMate(s.id);
        Cargo bag = access.inventory(s.id);
        int slot = injectorSlot(bag);
        if (slot < 0) return hasMate ? "等待队友救援" : "暂无救援";
        if (s.downTicks <= RULES.meds().get(bag.at(slot).id).ticks()) {
            return hasMate ? "自救时间不足，请呼救" : "自救时间不足";
        }
        return hasMate ? "求援或自救 /cv revive" : "自救 /cv revive";
    }

    // Both knockdown eligibility and /cv revive use the same unlocked carry cells. Never
    // search secure storage, worn equipment, the mailbox or the contents of a packed item.
    private static int injectorSlot(@Nullable Cargo cargo) {
        if (cargo == null || !cargo.inRaid()) return -1;
        for (int slot = 0; slot < Cargo.PACK; slot++) {
            ItemRecord item = cargo.at(slot);
            if (item == null || item.amount <= 0 || !cargo.unlocked(slot)) continue;
            Med med = RULES.meds().get(item.id);
            if (med != null && med.effect() == Effect.SELF_REVIVE) return slot;
        }
        return -1;
    }

    private void eliminate(State s, @Nullable UUID source, String cause) {
        if (states.get(s.id) != s) return;
        remove(s.id);
        access.eliminated(s.id, source, cause);
    }

    /** Inspect a rescue without binding a seat, interrupting an action or starting a timer. */
    public boolean canAssist(Player user, Player target) {
        if (!active(user) || !ally(user.getUuid(), target) || downed(user.getUuid())
                || user.getOpenInventory() != null) return false;
        var patient = states.get(target.getUuid());
        var helper = states.get(user.getUuid());
        return patient != null && patient.player == target && patient.downTicks > 0
                && patient.use == null && patient.rescue == null && (helper == null || helper.use == null)
                && reachable(user, target);
    }

    public boolean assist(Player user, Player target) {
        if (!active(user) || !ally(user.getUuid(), target) || downed(user.getUuid()) || !downed(target.getUuid())) return false;
        State patient = bind(target);
        State helper = bind(user);
        if (helper.use != null || patient.use != null || patient.rescue != null || user.getOpenInventory() != null) return true;
        if (!reachable(user, target)) {
            user.sendMessage("请靠近倒地队友，保持同一高度且中间无遮挡。");
            return true;
        }
        interrupt(helper.id);
        int ticks = access.operator(helper.id) == Operator.MEDIC ? (int) Math.ceil(RULES.reviveTicks() / 1.5) : RULES.reviveTicks();
        patient.rescue = new Rescue(helper.id, user.getPosition(), now + ticks, ticks);
        helper.helping = patient;
        user.sendMessage("正在救援 " + access.name(target) + "，请保持原位。");
        return true;
    }

    private boolean reachable(Player user, Player target) {
        Pos from = user.getPosition(), to = target.getPosition();
        return Math.abs(from.y() - to.y()) < RULES.maxHeight() && from.distanceSquared(to) <= RULES.range() * RULES.range()
                && access.clear(user, target);
    }

    private boolean rescue(State patient) {
        Rescue rescue = patient.rescue;
        if (rescue == null) return false;
        State helper = states.get(rescue.helper());
        Player user = helper == null ? null : helper.player;
        if (user != null && patient.player != null && user.getOpenInventory() == null
                && ally(patient.id, user) && !downed(user.getUuid())
                && reachable(user, patient.player)) {
            double dx = user.getPosition().x() - rescue.origin().x();
            double dz = user.getPosition().z() - rescue.origin().z();
            if (dx * dx + dz * dz <= RULES.maxMove() * RULES.maxMove()) {
                if (now >= rescue.end()) {
                    revive(patient);
                    access.rescued(user);
                    user.sendMessage("救援成功。");
                } else {
                    String time = (rescue.end() - now + 19) / 20 + " 秒";
                    bar(helper, "正在救援 · " + time);
                    bar(patient, "队友正在救援你 · " + time);
                }
                return true;
            }
        }
        endRescue(patient);
        return false;
    }

    private void endRescue(State patient) {
        if (patient.rescue == null) return;
        State helper = states.get(patient.rescue.helper());
        patient.rescue = null;
        patient.nextHint = now;
        if (helper != null && helper.helping == patient) {
            helper.helping = null;
            clearRecoveryStrip(helper);
        }
    }

    private void interrupt(UUID id) {
        State s = states.get(id);
        if (s == null) return;
        endRescue(s);
        if (s.helping != null) endRescue(s.helping);
    }

    private void revive(State s) {
        double before = s.hp;
        s.downTicks = 0;
        s.hp = s.downs == 1 ? 35 : 20;
        boolean assisted = s.rescue != null;
        record(s, assisted ? "队友救援" : "自救", before, Result.REVIVED);
        s.getUpUntil = now + RULES.getUpTicks();
        s.nextBleed = now + BLEED_TICKS;
        s.source = null;
        endRescue(s);
        s.use = null;
        clearRecoveryStrip(s);
        if (s.player != null) {
            if (RULES.getUpTicks() <= 0) s.player.setPose(EntityPose.STANDING);
            if (access.vitalsPack(s.player)) {
                String label = assisted ? "队友已救起你" : "自救成功";
                s.player.sendActionBar(Component.text(label + " · 生命 " + (int) s.hp + "/100"));
                s.recoveryStripUntil = now + 60;
            } else if (assisted) {
                s.player.sendMessage("已被救起，" + status(s.player));
            }
        }
    }

    /** Start one self-rescue in its original cell without moving anything into the hotbar. */
    public boolean selfRevive(Player user) {
        UUID id = user.getUuid();
        if (!active(user) || !downed(id) || user.getOpenInventory() != null) return false;
        State s = bind(user);
        if (s.use != null || s.rescue != null) return false;
        Cargo cargo = access.inventory(id);
        if (cargo == null) return false;
        int slot = injectorSlot(cargo);
        if (slot < 0) return false;
        ItemRecord item = cargo.at(slot);
        Med med = RULES.meds().get(item.id);
        s.use = new Use(slot, item, med, now + med.ticks(), false);
        return true;
    }

    /** A switch away and back between two ticks must still interrupt a hand-bound use. */
    public void switched(Player user) {
        State s = states.get(user.getUuid());
        if (s != null && s.player == user && s.use != null && s.use.held()) s.use = null;
    }

    public boolean use(Player user) {
        if (!active(user)) return false;
        Cargo cargo = access.inventory(user.getUuid());
        int slot = user.getHeldSlot();
        if (cargo == null || !cargo.inRaid()) return false;
        ItemRecord item = cargo.at(slot);
        if (item == null || item.amount <= 0) return false;
        Med med = RULES.meds().get(item.id);
        if (med == null) return false;
        State s = bind(user);
        if (s.use != null || s.rescue != null || user.getOpenInventory() != null) return true;
        if (s.helping != null) {
            user.sendMessage("救援时不能使用医疗物资。");
        } else if ((med.effect() == Effect.SELF_REVIVE) != downed(s.id)) {
            user.sendMessage(downed(s.id) ? "倒地时只能使用自救注射器。" : "只有倒地时才能自救。");
        } else if (plan(s, item, med) == null) {
            user.sendMessage("当前无需使用此物品。");
        } else {
            s.use = new Use(slot, item, med, now + med.ticks(), true);
        }
        return true;
    }

    private Wounds.@Nullable Treatment plan(State s, ItemRecord item, Med med) {
        return s.wounds.plan(med, item.dura == null ? med.pool() : item.dura, MAX_HP - s.hp, RULES.costs(),
                access.operator(s.id) == Operator.MEDIC ? 1.2 : 1);
    }

    // The down clock is checked before a use can complete, including a tie on the last tick.
    private boolean tooLate(State state, Use use) {
        return use.med().effect() == Effect.SELF_REVIVE && state.downTicks > 0 && state.downTicks <= use.end() - now;
    }

    private void continueUse(State s, Player user, Use use) {
        Cargo cargo = access.inventory(s.id);
        if (cargo == null || !cargo.inRaid() || !cargo.unlocked(use.slot())
                || (use.held() && user.getHeldSlot() != use.slot()) || cargo.at(use.slot()) != use.item()
                || use.item().amount <= 0 || RULES.meds().get(use.item().id) != use.med()
                || user.getOpenInventory() != null) {
            s.use = null;
            return;
        }
        if (now < use.end()) {
            if (tooLate(s, use)) bar(s, "自救时间不足 · 倒地剩余 " + (int) Math.ceil(s.downTicks / 20) + " 秒");
            else bar(s, "使用" + access.catalog().name(use.item().id) + " · " + (use.end() - now + 19) / 20 + " 秒");
            return;
        }
        s.use = null;
        Med med = use.med();
        var result = plan(s, use.item(), med);
        if (result == null || (med.effect() == Effect.SELF_REVIVE) != downed(s.id)) return;
        if (result.remaining() > .5) use.item().dura = result.remaining();
        else if (!cargo.consume(use.slot(), use.item(), 1)) return;
        s.wounds = result.after();
        double before = s.hp;
        s.hp += result.heal();
        if (med.effect() != Effect.SELF_REVIVE) record(s, "物品恢复", before, Result.RECOVERED);
        switch (med.effect()) {
            case PAINKILLER -> s.painkillerUntil = now + med.effectTicks();
            case ADRENALINE -> s.adrenalineUntil = now + med.effectTicks();
            case SELF_REVIVE -> revive(s);
            case NONE -> { }
        }
        access.sync(user);
        if (med.effect() != Effect.SELF_REVIVE || !access.vitalsPack(user)) {
            user.sendMessage("已使用" + access.catalog().name(use.item().id) + " · " + status(user));
        }
    }

    private void bar(State s, String line) {
        if (s.player == null || now < s.nextHint || access.vitalsPack(s.player)) return;
        s.nextHint = now + 5;
        // Resolve the advice only on frames that need it, never over an active action.
        if (s.downTicks > 0 && s.use == null && s.rescue == null) line += " · " + downAdvice(s);
        s.player.sendActionBar(Component.text(line));
        s.recoveryStripUntil = s.downTicks > 0 || s.helping != null ? Long.MAX_VALUE : 0;
    }

    // Continuously refreshed clocks have an explicit end. The one-shot result expires
    // with the vanilla action bar so a later transition cannot blank a different notice.
    private void clearRecoveryStrip(State s) {
        s.nextHint = now;
        boolean visible = s.recoveryStripUntil > now;
        s.recoveryStripUntil = 0;
        if (!visible) return;
        if (s.player != null && s.player.getInstance() == access.world() && !s.player.isRemoved()) {
            s.player.sendActionBar(Component.empty());
        }
    }

    private void display(State s) {
        Player player = s.player;
        if (player == null) return;
        s.feedback.update(access, player, access.feedbackTick(now), s.hp, s.downTicks > 0, s.rescue != null);
        // Keep vanilla hearts in sync without triggering a vanilla death or altering max health.
        float shown = (float) Math.max(.1, s.hp / MAX_HP * player.getAttributeValue(Attribute.MAX_HEALTH));
        if (player.getHealth() != shown) player.setHealth(shown);
        int legs = now < s.painkillerUntil ? 0 : s.wounds.legs();
        double speed = s.downTicks > 0 ? -.65 : (now < s.adrenalineUntil ? .2 : 0) - .15 * legs;
        if (s.downTicks == 0 && access.rushing(s.id)) speed = (1 + speed) * 1.35 - 1;
        if (speed != s.speed) {
            var attribute = player.getAttribute(Attribute.MOVEMENT_SPEED);
            attribute.removeModifier(SPEED);
            if (speed != 0) attribute.addModifier(new AttributeModifier(SPEED, speed, AttributeOperation.ADD_MULTIPLIED_TOTAL));
            s.speed = speed;
        }
        if ((s.downTicks > 0 || legs > 0) && player.isSprinting()) player.setSprinting(false);
        if (s.downTicks > 0) {
            if (player.getPose() != EntityPose.SWIMMING) player.setPose(EntityPose.SWIMMING);
        } else if (s.getUpUntil > now) {
            if (player.getPose() != EntityPose.SNEAKING) player.setPose(EntityPose.SNEAKING);
        } else if (s.getUpUntil != 0) {
            s.getUpUntil = 0;
            if (!player.isSneaking()) player.setPose(EntityPose.STANDING);
        }
    }

    /** Detached seats keep health and clocks. No action from the old connection survives. */
    public void disconnect(UUID id) {
        interrupt(id);
        State s = states.get(id);
        if (s == null) return;
        clearRecoveryStrip(s);
        Player old = s.player;
        s.player = null;
        s.use = null;
        s.speed = 0;
        if (old == null) return;
        s.feedback.clear(old);
        old.getAttribute(Attribute.MOVEMENT_SPEED).removeModifier(SPEED);
        if (old.getInstance() == access.world() && !old.isRemoved()) {
            if (s.downTicks > 0 || s.getUpUntil != 0) old.setPose(EntityPose.STANDING);
            old.setHealth((float) old.getAttributeValue(Attribute.MAX_HEALTH));
        }
    }

    public void remove(UUID id) {
        finished.add(id);
        disconnect(id);
        states.remove(id);
    }

    public void close() {
        closed = true;
        for (UUID id : List.copyOf(states.keySet())) disconnect(id);
        states.clear();
        finished.clear();
        recaps.clear();
    }
}
