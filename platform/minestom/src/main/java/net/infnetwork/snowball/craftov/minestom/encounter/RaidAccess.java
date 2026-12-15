package net.infnetwork.snowball.craftov.minestom.encounter;

import net.infnetwork.snowball.craftov.minestom.hud.HandProgress;
import net.infnetwork.snowball.craftov.minestom.hud.Reticle;
import net.infnetwork.snowball.craftov.minestom.hud.HitMarker;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Crates;
import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.infnetwork.snowball.craftov.minestom.world.RaidBlocks;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.Entity;
import net.minestom.server.instance.Instance;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Tick-thread view over a single match. UUIDs keep the same seat across reconnects. */
public interface RaidAccess {
    default String name(Player player) { return player.getUsername(); }
    Instance world();
    default boolean inside(Pos pos) { return true; }
    default @Nullable RaidBlocks blocks() { return null; }
    default boolean clear(Entity from, Entity to) {
        var blocks = blocks();
        return blocks == null ? from.hasLineOfSight(to) && !blocked(from, to) : blocks.clear(from, to);
    }
    String map();
    String tier();
    LootCatalog catalog();
    Collection<Player> players();
    boolean active(Player player);
    default void handFrame(Player player, Reticle reticle, HandProgress progress) {}
    /** A personal item hint just occupied the action bar, including rejected or cancelled actions. */
    default void itemHintSent(Player player) {}
    default boolean marker(Player player, HitMarker marker) { return false; }
    default boolean canBorrowSupply(Player player) { return false; }
    default boolean pointerEnabled(Player player) { return false; }
    /** Inputs can be drained before the vitals simulation catches up to the game clock. */
    default long feedbackTick(long simulationTick) { return simulationTick; }
    default boolean vitalsPack(Player player) { return false; }
    default boolean packLoaded(Player player) { return false; }
    /** Returning players remain active for AI, movement, timers and interactions. */
    default boolean rejoinProtected(UUID id) { return false; }
    /** A delayed periodic update can span the end of the current connection's grace period. */
    default boolean rejoinProtectedAt(UUID id, long tick) { return rejoinProtected(id); }
    default boolean rejoinBlocksHit(UUID victim, @Nullable UUID source) {
        return rejoinProtected(victim) || source != null && rejoinProtected(source);
    }
    boolean allies(UUID first, UUID second);
    @Nullable Cargo inventory(UUID id);
    void sync(Player player);
    boolean downed(UUID id);
    default @Nullable Operator operator(UUID id) { return null; }
    default boolean rushing(UUID id) { return false; }
    default boolean blocked(Entity from, Entity to) { return false; }
    default boolean drawsHud(Player player) { return false; }
    default boolean boosted(UUID id) { return false; }
    void hit(Player victim, @Nullable UUID source, double points, String cause);
    default void guardHit(Player victim, Entity guard, double points, String name) {
        hit(victim, null, points, name);
    }
    /** A live detached seat is distinct from a replay or cosmetic mannequin. */
    default @Nullable UUID detachedOwner(Entity target) { return null; }
    default void detachedHit(Entity target, Player source, double points) {}
    default void detachedAreaHit(Entity target, double points) {}
    void cast(Player user, double points, double range);
    default void rescued(Player helper) {}
    /** Notify the seat's logout clock of a confirmed guard encounter. */
    default void guardContact(Player player) {}
    void defeated(Player user, Entity npc);
    default void defeated(Player user, Entity npc, boolean boss) { defeated(user, npc); }
    default @Nullable Crates crates() { return null; }
    default void remains(Entity npc, String name, String kind, int grade, int baseGrade, List<ItemRecord> carried) {}
    void eliminated(UUID id, @Nullable UUID source, String cause);
}
