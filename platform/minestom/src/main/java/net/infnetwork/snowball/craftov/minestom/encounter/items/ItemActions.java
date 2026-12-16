package net.infnetwork.snowball.craftov.minestom.encounter.items;

import net.infnetwork.snowball.craftov.minestom.hud.HandProgress;
import net.infnetwork.snowball.craftov.minestom.hud.Reticle;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.ActionCues;
import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.encounter.PeerAudio;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One match's tick-thread item inputs. Charges and cast deadlines follow the item, while
 * ongoing actions and view changes belong to one uninterrupted period in the hand.
 */
public final class ItemActions implements AutoCloseable {
    private static final ItemRules RULES = new ItemRules();
    private final RaidAccess access;
    private final PeerAudio peers;
    private final Map<UUID, Hand> hands = new HashMap<>();
    private final Map<ItemKey, Long> nextCast = new HashMap<>();
    private long now;
    private boolean closed;

    // A rebuilt record can still represent the same item. Legacy records without a UID
    // retain their object identity so two otherwise identical items have separate timers.
    private record ItemKey(UUID owner, Object instance) {}

    public ItemActions(RaidAccess access) {
        this.access = access;
        peers = new PeerAudio(access);
    }

    public void tick(long now) {
        if (closed) return;
        this.now = now;
        peers.tick(now);
        nextCast.values().removeIf(deadline -> deadline <= now);
        hands.values().removeIf(hand -> {
            if (valid(hand.player) && hand.matches(hand.player, access.inventory(hand.player.getUuid()))) return false;
            hand.view.clear();
            return true;
        });
        for (Player player : access.players()) {
            Hand hand = hand(player);
            if (hand == null) {
                if (valid(player)) access.handFrame(player, Reticle.DOT, HandProgress.IDLE);
                continue;
            }
            if (hand.refill != null && now >= hand.refill.end) finishRefill(hand);
            // The vanilla client may suppress repeated uses during the transition cooldown.
            if (hand.focused && now > Math.max(hand.focusAt, hand.lastUse) + RULES.releaseTimeout) release(player);
            hand.view.show(hand.item, hand.mark(now));
            hand.view.point(now);
            hand.updateReticle(now);
            access.handFrame(player, hand.reticle, hand.progress(now));
        }
    }

    /** One accepted input spends exactly one stored charge and issues a single game cast. */
    public boolean primary(Player user) {
        Hand hand = hand(user);
        if (hand == null) return false;
        if (hand.busy(now) || nextCast.containsKey(hand.key)) return true;
        int charges = hand.charges();
        if (charges <= 0) {
            if (!access.pointerEnabled(user)) {
                boolean available = access.canBorrowSupply(user) || countSupplies(hand.item, hand.bag, hand.skill, null) > 0;
                hint(user, available ? "物资已用尽 · 按 Q 补充" : "没有可用的补充物资");
            }
            return true;
        }
        nextCast.put(hand.key, now + hand.skill.interval());
        hand.item.ammo = charges - 1;
        access.sync(user);
        hand.view.show(hand.item, hand.mark(now));
        hand.view.animate(Math.clamp(hand.skill.interval(), 2, 6));
        access.cast(user, hand.skill.points(), hand.skill.range());
        return true;
    }

    /** Practice can reject a trial even after counting the attempt. Let each mode confirm it. */
    public void presentCast(Player user) {
        Hand hand = hands.get(user.getUuid());
        if (hand != null && hand.matches(user, access.inventory(user.getUuid()))) {
            hand.motion.confirm(now);
            boolean quiet = RULES.quietAudio(hand.item);
            ActionCues.primary(access, user, hand.skill.audio(), quiet);
            peers.primary(user, hand.skill.audio(), quiet, access.feedbackTick(now));
        }
    }

    /** Vanilla repeats use while held. A repeat extends the deadline without restarting the view. */
    public boolean secondary(Player user) {
        Hand hand = hand(user);
        if (hand == null) return false;
        if (hand.busy(now)) return true;
        hand.lastUse = now;
        if (hand.focused) return true;
        hand.focused = true;
        hand.focusAt = now + hand.skill.focusTicks();
        hand.view.show(hand.item, HandView.FOCUS);
        hand.view.animate(hand.skill.focusTicks());
        hand.view.focus(RULES.zoom(hand.skill, hand.item));
        ActionCues.focus(access, user);
        return true;
    }

    /** Only an action that still owns the current hand may be visible. */
    public HandProgress progress(Player user) {
        Hand hand = hands.get(user.getUuid());
        return hand != null && hand.player == user && valid(user)
                && hand.matches(user, access.inventory(user.getUuid())) ? hand.progress(now) : HandProgress.IDLE;
    }

    public Reticle reticle(Player user) {
        if (!valid(user)) return Reticle.HIDDEN;
        Hand hand = hands.get(user.getUuid());
        return hand != null && hand.matches(user, access.inventory(user.getUuid())) ? hand.reticle : Reticle.DOT;
    }

    public boolean focusing(Player user) {
        Hand hand = hands.get(user.getUuid());
        return hand != null && hand.player == user && hand.focused;
    }

    /** Training only credits a cast after the focus animation has completed. */
    public boolean focused(Player user) {
        Hand hand = hands.get(user.getUuid());
        return hand != null && hand.player == user && hand.focused && now >= hand.focusAt;
    }

    public void release(Player user) {
        Hand hand = hands.get(user.getUuid());
        if (hand == null || hand.player != user || !hand.focused) return;
        hand.focused = false;
        hand.view.release();
        hand.view.animate(0);
        // Keep the display stack stable through the input queue. Game checks the exact
        // stack identity for later inputs. The regular display pass follows in this tick.
    }

    /** Reserve references only. Leaving the match, opening a menu or switching items costs nothing. */
    public boolean dropKey(Player user) {
        Hand hand = hand(user);
        if (hand == null) return false;
        if (hand.busy(now)) return true;
        if (hand.charges() >= hand.skill.capacity()) {
            hint(user, "已补满");
            return true;
        }
        List<Supply> supplies = supplies(hand);
        if (supplies.isEmpty()) {
            hint(user, "没有可用的补充物资");
            return true;
        }
        release(user);
        int ticks = Math.round(hand.skill.restoreTicks() * (hand.charges() == 0 ? 1.2f : 1f)
                * (access.rushing(user.getUuid()) ? .7f : 1));
        hand.refill = new Refill(now, now + ticks, supplies);
        hand.view.show(hand.item, HandView.RESTORE);
        hand.view.animate(ticks);
        if (!access.pointerEnabled(user)) hint(user, "补充中");
        return true;
    }

    private record Supply(int slot, ItemRecord item) {}
    private record Refill(long start, long end, List<Supply> supplies) {}

    /** The HUD and the action must agree on which single type can be used next. */
    public record Readout(boolean continuous, int capacity, int reserve) {}

    public static Readout readout(ItemRecord item, Cargo bag) {
        var skill = RULES.skill(item.id);
        if (skill == null) return new Readout(false, 0, 0);
        int reserve = countSupplies(item, bag, skill, null);
        return new Readout(RULES.continuous(item.id), skill.capacity(), reserve);
    }

    private static List<Supply> supplies(Hand hand) {
        var available = new ArrayList<Supply>();
        countSupplies(hand.item, hand.bag, hand.skill, available);
        return available;
    }

    private static int countSupplies(ItemRecord hand, Cargo bag, ItemRules.Skill skill, @Nullable List<Supply> out) {
        String selected = hand.ammoType;
        boolean locked = hand.ammo != null && hand.ammo > 0;
        int count = 0;
        for (int slot = 3; slot < Cargo.PACK; slot++) {
            ItemRecord item = bag.at(slot);
            if (item == null || item.amount <= 0 || !bag.unlocked(slot) || item.isTest() != hand.isTest()
                    || !RULES.compatible(skill, item.id)) continue;
            if (!locked && item.id.equals(hand.ammoType)) {
                // The previous type wins even when a compatible alternative came first.
                locked = true;
                count = 0;
                if (out != null) out.clear();
                selected = item.id;
            } else if (!locked && count == 0) selected = item.id;
            if (!item.id.equals(selected)) continue;
            count += item.amount;
            if (out != null) out.add(new Supply(slot, item));
        }
        return count;
    }

    private void finishRefill(Hand hand) {
        Refill refill = hand.refill;
        hand.refill = null;
        int added = 0;
        for (Supply supply : refill.supplies) {
            ItemRecord source = supply.item;
            int count = Math.min(source.amount, hand.skill.capacity() - hand.charges());
            if (count <= 0) continue;
            if (source.isTest() != hand.item.isTest() || !RULES.compatible(hand.skill, source.id)
                    || hand.charges() > 0 && !source.id.equals(hand.item.ammoType)) continue;
            // Cargo checks both the slot and the original identity before removing anything.
            if (hand.bag.consume(supply.slot, source, count)) {
                hand.item.ammo = hand.charges() + count;
                hand.item.ammoType = source.id;
                added += count;
            }
        }
        hand.view.animate(0);
        if (added > 0) {
            access.sync(hand.player);
            ActionCues.restored(access, hand.player);
        }
        hint(hand.player, added > 0 ? "已补充 " + added + " 份物资" : "物资位置已变化，补充取消");
    }

    private void hint(Player user, String text) {
        user.sendActionBar(Component.text(text, NamedTextColor.GOLD));
        access.itemHintSent(user);
    }

    private boolean valid(Player player) {
        return access.active(player) && !access.downed(player.getUuid()) && player.getOpenInventory() == null;
    }

    private @Nullable Hand hand(Player user) {
        if (closed || !valid(user)) return null;
        UUID id = user.getUuid();
        Cargo bag = access.inventory(id);
        Hand old = hands.get(id);
        if (old != null) {
            if (old.matches(user, bag)) return old;
            clearHand(id);
        }
        int slot = user.getHeldSlot();
        if (bag == null || !bag.inRaid() || slot < 0 || slot > 1) return null;
        ItemRecord item = bag.at(slot);
        if (item == null || item.amount != 1) return null;
        ItemRules.Skill skill = RULES.skill(item.id);
        if (skill == null) return null;
        var view = new HandView(user, slot, access.catalog().model(item.id), access, RULES.continuous(item.id));
        Hand hand = new Hand(user, bag, slot, item, skill, view, now + skill.drawTicks());
        hands.put(id, hand);
        view.show(item, HandView.DRAW);
        view.animate(skill.drawTicks());
        return hand;
    }

    /** Call for each slot change, even if the client has already switched back before this tick. */
    public void switched(Player user) {
        UUID id = user.getUuid();
        Hand hand = hands.get(id);
        if (hand != null && hand.player == user) clearHand(id);
    }

    private void clearHand(UUID id) {
        Hand hand = hands.remove(id);
        if (hand != null) hand.view.clear();
    }

    public void remove(UUID id) {
        peers.remove(id);
        clearHand(id);
        nextCast.keySet().removeIf(key -> key.owner.equals(id));
    }

    @Override public void close() {
        closed = true;
        peers.clear();
        for (Hand hand : hands.values()) hand.view.clear();
        hands.clear();
        nextCast.clear();
    }

    private static final class Hand {
        private final Player player;
        private final Cargo bag;
        private final int slot;
        private final ItemRecord item;
        private final ItemRules.Skill skill;
        private final HandView view;
        private final Reticle.Motion motion;
        private Reticle reticle = Reticle.HIDDEN;
        private Pos previous;
        private final long ready;
        private final ItemKey key;
        private long lastUse;
        private long focusAt;
        private boolean focused;
        private @Nullable Refill refill;

        Hand(Player player, Cargo bag, int slot, ItemRecord item, ItemRules.Skill skill, HandView view, long ready) {
            this.player = player;
            this.bag = bag;
            this.slot = slot;
            this.item = item;
            this.key = new ItemKey(player.getUuid(), item.uid == null || item.uid.isBlank() ? item : item.uid);
            this.skill = skill;
            this.view = view;
            this.motion = new Reticle.Motion(skill.idlePixels(), skill.travelPixels());
            this.previous = player.getPosition();
            this.ready = ready;
        }

        void updateReticle(long now) {
            // Sample actual travel. A held key against a wall is not movement, and some
            // clients send position updates without separate directional key events.
            Pos at = player.getPosition();
            double dx = at.x() - previous.x(), dz = at.z() - previous.z();
            previous = at;
            boolean moving = dx * dx + dz * dz > 0.0001;
            reticle = motion.frame(now, focused, moving, player.isSprinting(), player.isSneaking(), player.isOnGround());
        }

        int charges() { return item.ammo == null ? 0 : item.ammo; }
        HandProgress progress(long now) {
            if (refill != null) return HandProgress.restore(refill.start, refill.end, now);
            if (now < ready) return HandProgress.draw(ready - skill.drawTicks(), ready, now);
            return HandProgress.IDLE;
        }

        boolean busy(long now) { return now < ready || refill != null; }
        boolean matches(Player user, @Nullable Cargo inventory) {
            return player == user && bag == inventory && user.getHeldSlot() == slot && bag.at(slot) == item;
        }

        int mark(long now) {
            if (refill != null) return HandView.RESTORE;
            if (now < ready) return HandView.DRAW;
            if (focused) return now < focusAt ? HandView.FOCUS : HandView.FOCUSED;
            return HandView.IDLE;
        }
    }
}
