package net.infnetwork.snowball.craftov.minestom.encounter.movement;

import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.attribute.Attribute;
import net.minestom.server.entity.attribute.AttributeModifier;
import net.minestom.server.entity.attribute.AttributeOperation;
import net.minestom.server.network.packet.server.play.SetExperiencePacket;
import net.minestom.server.sound.SoundEvent;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Raid-local stamina. Carried weight slows movement and raises the cost of sprinting and jumping. */
public final class Endurance implements AutoCloseable {
    private static final MovementRules RULES = MovementRules.INSTANCE;
    private static final Key LOAD = Key.key("craftov:encounter_load");
    private static final int MAX = 100;
    private static final int NO_SPRINT = 6;
    private final RaidAccess access;
    private final Map<UUID, State> states = new HashMap<>();
    private long lastTick = Long.MIN_VALUE;
    private boolean closed;

    public Endurance(RaidAccess access) {
        this.access = access;
    }

    /** Called by the raid clock. Repeated calls for a tick must never charge twice. */
    public void tick(long now) {
        if (closed || now <= lastTick) return;
        lastTick = now;
        int present = 0;
        for (Player player : access.players()) {
            if (!access.active(player)) continue;
            UUID id = player.getUuid();
            State state = states.get(id);
            if (state == null) {
                state = new State(player, now);
                states.put(id, state);
            } else if (state.player != player) {
                state.reconnect(player, now);
            }
            present++;
            state.tick(now, access, id);
        }
        // An instance transfer may remove a viewer before the caller observes the departure.
        if (present < states.size()) {
            for (State state : states.values()) if (state.tick != now) state.detach();
        }
    }

    boolean canSlide(UUID id) {
        State state = states.get(id);
        if (state == null || state.player == null) return false;
        // A pickup or transfer can change the load between two regular weigh-ins. Reuse
        // this measurement for the slide cost and the HUD on the same tick.
        Cargo cargo = access.inventory(id);
        if (cargo == null || !cargo.inRaid()) return false;
        state.weigh(cargo);
        return !state.exhausted && state.kilograms <= RULES.overload && state.stamina >= RULES.slide.stamina;
    }

    void slide(UUID id, long now, double cost) {
        State state = states.get(id);
        if (state == null || state.player == null || state.slideTick == now) return;
        state.slideTick = now;
        if (cost > 0 && !access.boosted(id)) {
            state.stamina = Math.max(0, state.stamina - cost * RULES.drainFactor(state.kilograms));
            state.lastSpend = now;
        }
    }

    public int percent(UUID id) {
        State state = states.get(id);
        return state == null ? MAX : (int) Math.ceil(state.stamina);
    }

    public boolean exhausted(UUID id) {
        State state = states.get(id);
        return state != null && state.exhausted;
    }

    public boolean overloaded(UUID id) {
        State state = states.get(id);
        return state != null && state.kilograms > RULES.overload;
    }

    /** A reconnectable seat keeps its meter but must never retain the old player or HUD. */
    public void disconnect(UUID id) {
        State state = states.get(id);
        if (state != null) state.detach();
    }

    public void remove(UUID id) {
        State state = states.remove(id);
        if (state != null) state.detach();
    }

    @Override public void close() {
        closed = true;
        for (State state : states.values()) state.detach();
        states.clear();
    }

    private static final class State {
        private @Nullable Player player;
        private long tick, nextWeigh, nextBar, lastSpend;
        private long slideTick = Long.MIN_VALUE;
        private double stamina = MAX, kilograms, lastY;
        private boolean grounded, jumpPressed, exhausted, overloaded;
        private int previousFood = -1;
        private int shown = -1;
        private @Nullable AttributeModifier load;

        State(Player player, long now) {
            this.player = player;
            tick = now - 1;
            nextWeigh = now;
        }

        void reconnect(Player next, long now) {
            detach();
            // Only active ticks count toward regen and its delay. Do not bill a reconnecting
            // runner for a sprint (or grant rest) over the whole offline interval.
            lastSpend += now - tick;
            tick = nextWeigh = nextBar = now;
            player = next;
            grounded = jumpPressed = false;
            if (exhausted) limitSprint(true);
            overloaded = false; // load and its client-side effects are re-evaluated immediately
        }

        void tick(long now, RaidAccess access, UUID id) {
            long elapsed = now - tick;
            tick = now;
            boolean downed = access.downed(id);
            boolean onGround = player.isOnGround();
            boolean jump = player.inputs().jump();
            double y = player.getPosition().y();
            // Holding jump across several hops costs once per takeoff. Falls and stairs are free.
            boolean takeoff = grounded && !onGround && (jump || jumpPressed) && y > lastY && !player.isFlying();
            grounded = onGround;
            jumpPressed = jump;
            lastY = y;

            if (now >= nextWeigh) {
                nextWeigh = now + 20;
                weigh(access.inventory(id));
            }
            boolean heavy = kilograms > RULES.overload;
            boolean blocked = heavy || exhausted;
            boolean sprint = !blocked && !downed && player.isSprinting();
            if (access.boosted(id)) {
                // A temporary energy effect refills stamina, but never bypasses the weight limit.
                stamina = MAX;
            } else if (slideTick == now) {
                // The seat already charged this step. It is neither a sprint nor a takeoff.
                grounded = true;
            } else if (sprint || takeoff && !downed) {
                double cost = (sprint ? RULES.sprintDrain * elapsed : 0) + (takeoff ? RULES.jumpCost : 0);
                stamina = Math.max(0, stamina - cost * RULES.drainFactor(kilograms));
                lastSpend = now;
            } else if (stamina < MAX && now - lastSpend > RULES.regenDelay) {
                long resting = Math.min(elapsed, now - lastSpend - RULES.regenDelay);
                stamina = Math.min(MAX, stamina + resting * (player.isSneaking() ? RULES.sneakingRegen : RULES.regen));
            }

            boolean tired = stamina <= 0 || exhausted && stamina < RULES.recoverAt;
            boolean changed = tired != exhausted || heavy != overloaded;
            if (changed) {
                limitSprint(tired || heavy);
                if (!downed) feedback(tired, heavy);
                exhausted = tired;
                overloaded = heavy;
            }
            if ((tired || heavy) && player.isSprinting()) player.setSprinting(false);
            if (downed || stamina >= MAX || access.drawsHud(player)) hideBar();
            else if (changed || shown < 0 || now >= nextBar) {
                nextBar = now + 5;
                int percent = (int) Math.ceil(stamina);
                if (shown != percent) {
                    shown = percent;
                    player.sendPacket(new SetExperiencePacket(percent / 100f, player.getLevel(), 0));
                }
            }
        }

        private void weigh(@Nullable Cargo cargo) {
            kilograms = cargo != null && cargo.inRaid() ? RULES.kilograms(cargo) : 0;
            applyLoad(RULES.speedPenalty(kilograms));
        }

        private void applyLoad(double penalty) {
            if (load == null && penalty == 0) return;
            var speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
            // Leave the base speed, the vanilla sprint modifier and other encounter effects intact.
            for (AttributeModifier current : speed.modifiers()) {
                if (current.id().equals(LOAD) && current != load) return;
            }
            if (penalty == 0) {
                speed.removeModifier(LOAD);
                load = null;
            } else if (load == null || load.amount() != -penalty || !speed.modifiers().contains(load)) {
                load = new AttributeModifier(LOAD, -penalty, AttributeOperation.ADD_MULTIPLIED_TOTAL);
                speed.addModifier(load);
            }
        }

        private void limitSprint(boolean blocked) {
            // Six food points stop vanilla clients from immediately restarting a sprint. Never
            // raise a lower food value or undo a change another service made during the lock.
            if (blocked && previousFood < 0 && player.getFood() > NO_SPRINT) {
                previousFood = player.getFood();
                player.setFood(NO_SPRINT);
            } else if (!blocked && previousFood >= 0) {
                if (player.getFood() == NO_SPRINT) player.setFood(previousFood);
                previousFood = -1;
            }
        }

        private void feedback(boolean tired, boolean heavy) {
            if (heavy && !overloaded || tired && !exhausted) {
                String reason = heavy ? "负重 " + Math.round(kilograms) + "kg，超载无法冲刺" : "体力耗尽，暂时无法冲刺";
                player.sendMessage(Component.text(reason, NamedTextColor.RED));
                player.playSound(Sound.sound(SoundEvent.ENTITY_WARDEN_HEARTBEAT, Sound.Source.PLAYER, 0.5f, heavy ? 0.8f : 1.3f));
            } else if (!heavy && !tired && player.getFood() > NO_SPRINT) {
                player.sendMessage(Component.text("可以再次冲刺", NamedTextColor.GREEN));
            }
        }

        private void hideBar() {
            if (shown < 0) return;
            shown = -1;
            // The meter is client-only. Restore the current XP, including changes made mid-raid.
            player.sendPacket(new SetExperiencePacket(player.getExp(), player.getLevel(), 0));
        }

        void detach() {
            if (player == null) return;
            applyLoad(0);
            limitSprint(false);
            hideBar();
            load = null;
            player = null;
        }
    }
}
