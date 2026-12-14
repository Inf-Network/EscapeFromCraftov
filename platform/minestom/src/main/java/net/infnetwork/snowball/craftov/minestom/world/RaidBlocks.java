package net.infnetwork.snowball.craftov.minestom.world;

import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.collision.BoundingBox;
import net.minestom.server.collision.CollisionUtils;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.PlayerChunkLoadEvent;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.SharedInstance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.network.packet.server.play.BlockChangePacket;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.particle.Particle;
import net.minestom.server.sound.SoundEvent;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** One raid's logical and visible blocks. A chunk packet always contains the original terrain. */
public final class RaidBlocks implements Block.Getter {
    private static final BoundingBox POINT = new BoundingBox(Vec.ZERO, Vec.ZERO);
    private static final Map<String, List<String>> KEYS = keys((Map<?, ?>) ContentTables.ITEMS.get("items"));
    private final Instance world;
    private final Map<BlockVec, String> doors;
    private final Set<BlockVec> switches;
    private @Nullable Consumer<BlockVec> supportLost;
    private final Set<BlockVec> unlocked = new HashSet<>();
    private final Map<BlockVec, Block> changes = new HashMap<>();
    private final Map<Long, Map<BlockVec, BlockChangePacket>> chunks = new HashMap<>();

    static Map<String, List<String>> keys(Map<?, ?> items) {
        var result = new HashMap<String, List<String>>();
        items.forEach((id, raw) -> {
            if (raw instanceof Map<?, ?> item && "KEY".equals(item.get("category")) && item.get("lock") instanceof String lock) {
                result.computeIfAbsent(lock, ignored -> new ArrayList<>()).add(id.toString());
            }
        });
        result.replaceAll((lock, ids) -> List.copyOf(ids));
        return Map.copyOf(result);
    }

    public RaidBlocks(Instance world, Map<BlockVec, String> doors, Set<BlockVec> switches) {
        this.world = world;
        this.doors = Map.copyOf(doors);
        this.switches = Set.copyOf(switches);
        world.eventNode().addListener(PlayerChunkLoadEvent.class,
                e -> replay(e.getPlayer(), e.getChunkX(), e.getChunkZ()));
    }

    /** The raid owns its support listener. Chunk replays only send packets and never invoke it. */
    public void onSupportLost(@Nullable Consumer<BlockVec> listener) { supportLost = listener; }

    private static long chunk(int x, int z) { return ((long) x << 32) | (z & 0xffffffffL); }

    // Chunk delivery can run outside the game tick. Serialize it with changes so that an old
    // refresh can never undo a new door state or restore an expired cover.
    private synchronized void replay(Player p, int x, int z) {
        // Check under the same lock as restoreTemplate so a delayed chunk callback cannot
        // re-apply an overlay after the viewer has moved to a linked replay instance.
        if (p.getInstance() != world) return;
        var packets = chunks.get(chunk(x, z));
        if (packets != null) packets.values().forEach(p::sendPacket);
    }

    /** Undo only this viewer's virtual blocks, leaving the active raid and its listeners intact. */
    public synchronized void restoreTemplate(Player viewer) {
        Instance destination = viewer.getInstance();
        if (destination == world || !SharedInstance.areLinked(world, destination)) return;
        for (BlockVec pos : changes.keySet()) viewer.sendPacket(new BlockChangePacket(pos, world.getBlock(pos)));
    }

    private synchronized void show(BlockVec pos, Block value) {
        var packet = new BlockChangePacket(pos, value);
        long key = chunk(pos.chunkX(), pos.chunkZ());
        if (world.getBlock(pos).stateId() == value.stateId()) {
            changes.remove(pos);
            var entries = chunks.get(key);
            if (entries != null && entries.remove(pos) != null && entries.isEmpty()) chunks.remove(key);
        } else {
            changes.put(pos, value);
            chunks.computeIfAbsent(key, ignored -> new HashMap<>()).put(pos, packet);
        }
        for (Player player : world.getPlayers()) player.sendPacket(packet);
    }

    private void clearSupport(BlockVec pos, Block air) {
        show(pos, air);
        // Moving entities and closing inventories must not hold the chunk replay lock.
        if (supportLost != null) supportLost.accept(pos);
    }

    @Override public Block getBlock(int x, int y, int z, Condition condition) {
        if (!changes.isEmpty()) {
            Block value = changes.get(new BlockVec(x, y, z));
            if (value != null) return value;
        }
        var chunk = world.getChunk(x >> 4, z >> 4);
        if (chunk == null || (y >> 4) < chunk.getMinSection() || (y >> 4) >= chunk.getMaxSection()) return Block.STONE;
        return world.getBlock(x, y, z, condition);
    }

    public boolean canCover(BlockVec pos) {
        // Only original air is eligible, even after a pane has been shattered.
        return !switches.contains(pos) && !doors.containsKey(pos) && !doors.containsKey(pos.sub(0, 1, 0))
                && world.isChunkLoaded(pos) && world.getBlock(pos).isAir();
    }

    public void cover(BlockVec pos, boolean active) {
        if (!canCover(pos)) return;
        if (active) show(pos, Block.TINTED_GLASS);
        else clearSupport(pos, world.getBlock(pos));
    }

    public void power(BlockVec pos, boolean active) {
        if (!switches.contains(pos) || !world.isChunkLoaded(pos)) return;
        var base = world.getBlock(pos);
        if (base.getProperty("powered") != null) show(pos, active ? base.withProperty("powered", "true") : base);
    }

    /** Slot order breaks ties across all key types for this lock. Trial items go first. */
    static int keySlot(Cargo bag, List<String> keys) {
        int first = -1;
        for (int i = 0; i < Cargo.PACK; i++) {
            var item = bag.at(i);
            if (item == null || !keys.contains(item.id) || item.dura != null && item.dura <= 0) continue;
            if (item.isTest()) return i;
            if (first < 0) first = i;
        }
        return first;
    }

    public @Nullable String door(BlockVec clicked, Cargo bag, LootCatalog catalog) {
        BlockVec lower = doors.containsKey(clicked) ? clicked : clicked.sub(0, 1, 0).asBlockVec();
        String lock = doors.get(lower);
        if (lock == null || !world.isChunkLoaded(lower)) return null;
        var upper = lower.add(0, 1, 0).asBlockVec();
        Block bottom = getBlock(lower), top = getBlock(upper);
        if (!bottom.compare(Block.IRON_DOOR) || !top.compare(Block.IRON_DOOR)
                || !"lower".equals(bottom.getProperty("half")) || !"upper".equals(top.getProperty("half"))) return "门禁点位无效。";
        boolean open = !"true".equals(bottom.getProperty("open"));
        String message = open ? "已开门。" : "已关门。";
        if (!unlocked.contains(lower)) {
            var keys = KEYS.get(lock);
            if (keys == null) return "门被锁住了，需要对应的钥匙。";
            int slot = keySlot(bag, keys);
            if (slot < 0) return "门被锁住了，需要" + String.join("或", keys.stream().map(catalog::name).toList()) + "。";
            var item = bag.at(slot);
            String key = item.id;
            double left = (item.dura == null ? catalog.durability(key) : item.dura) - 1;
            if (left <= 0) bag.consume(slot, item, 1);
            else item.dura = left;
            unlocked.add(lower);
            open = true;
            message = "已解锁 · " + catalog.name(key) + (left <= 0 ? " 已用尽" : " 剩余 " + Math.round(left) + " 次");
        }
        show(lower, bottom.withProperty("open", Boolean.toString(open)));
        show(upper, top.withProperty("open", Boolean.toString(open)));
        world.playSound(Sound.sound(open ? SoundEvent.BLOCK_IRON_DOOR_OPEN : SoundEvent.BLOCK_IRON_DOOR_CLOSE,
                Sound.Source.BLOCK, 1f, 1f), lower.x(), lower.y(), lower.z());
        return message;
    }

    static boolean glass(Block block) {
        var id = block.key().value();
        return !block.compare(Block.TINTED_GLASS) && (id.endsWith("glass") || id.endsWith("glass_pane"));
    }

    boolean shatter(BlockVec pos) {
        var block = getBlock(pos);
        if (switches.contains(pos) || !glass(block)) return false;
        clearSupport(pos, Block.AIR);
        var center = new Pos(pos).add(.5, .5, .5);
        world.playSound(Sound.sound(SoundEvent.BLOCK_GLASS_BREAK, Sound.Source.BLOCK, 1f, 1f), center.x(), center.y(), center.z());
        var particles = new ParticlePacket(Particle.BLOCK.withBlock(block), false, false, center, new Vec(.3), 0, 20);
        for (Player player : world.getPlayers()) player.sendPacket(particles);
        return true;
    }

    /** CollisionUtils normally consults a shared chunk cache. Supply the raid's virtual blocks instead. */
    public @Nullable BlockVec first(Pos start, Vec delta) {
        var hit = CollisionUtils.handlePhysics(this, POINT, start, delta, null, true);
        if (hit.hasCollision()) for (Point point : hit.collisionShapePositions()) if (point != null) return point.asBlockVec();
        return null;
    }

    public boolean reachable(Pos eye, Pos point) {
        var delta = point.sub(eye).asVec();
        if (delta.lengthSquared() > 25) return false;
        var hit = first(eye, delta);
        return hit == null || hit.sameBlock(point);
    }

    public boolean clear(Entity from, Entity to) {
        if (changes.isEmpty()) return from.hasLineOfSight(to);
        Pos start = from.getPosition().add(0, from.getEyeHeight(), 0);
        return first(start, to.getPosition().add(0, to.getEyeHeight(), 0).sub(start).asVec()) == null;
    }

    public boolean breakFirst(Player player, double distance) {
        Pos eye = player.getPosition().add(0, player.getEyeHeight(), 0);
        var hit = first(eye, eye.direction().mul(distance));
        return hit != null && shatter(hit);
    }
}
