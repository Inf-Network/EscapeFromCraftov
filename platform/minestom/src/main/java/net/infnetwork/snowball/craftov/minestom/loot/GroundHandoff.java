package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.ItemEntity;
import net.minestom.server.entity.Metadata;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.entity.Player;
import net.minestom.server.event.EventListener;
import net.minestom.server.event.item.PickupItemEvent;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.CollectItemPacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/** A raid's public ground stacks. Only the tick thread transfers ownership between records and bags. */
public final class GroundHandoff {
    private static final System.Logger LOG = System.getLogger(GroundHandoff.class.getName());
    private static final int DELAY = 20, LIFETIME = 6000;
    // Whole packs survive until raid close. Refuse additional drops rather than evicting an earlier one.
    private static final int MAX_PACKS = 128;
    private final EventListener<PickupItemEvent> listener = EventListener.of(PickupItemEvent.class, this::pickup);
    private final RaidAccess access;
    private final Consumer<Runnable> next;
    private final UnaryOperator<ItemStack> vanilla;
    private final Predicate<Player> loaded;
    private final Map<Drop, Parcel> ground = new IdentityHashMap<>();
    private final Map<UUID, Long> hints = new HashMap<>();
    private long now;
    private boolean closed;

    private record Parcel(ItemRecord stock, long created, @Nullable GroundPack pack) {}

    // Vanilla merging or collection would silently discard the server-side source of a stack.
    private static final class Drop extends ItemEntity {
        private static final int ITEM = MetadataDef.ItemEntity.ITEM.index();
        private final ItemStack custom;
        private final Predicate<Player> loaded;

        Drop(ItemStack plain, ItemStack custom, Predicate<Player> loaded) {
            // All shared spawn metadata stays vanilla, including after a partial pickup.
            super(plain);
            this.custom = custom;
            this.loaded = loaded;
            setPickable(false);
            setMergeable(false);
        }

        @Override public void updateNewViewer(Player viewer) {
            super.updateNewViewer(viewer);
            if (loaded.test(viewer)) show(viewer, true);
        }

        @Override public void sendPacketToViewersAndSelf(SendablePacket packet) {
            if (packet instanceof EntityMetaDataPacket data && data.entries().containsKey(ITEM)) {
                // Project before Minestom can cache one shared quantity update for all viewers.
                var entries = new HashMap<>(data.entries());
                entries.put(ITEM, Metadata.ItemStack(custom.withAmount(getItemStack().amount())));
                var packed = new EntityMetaDataPacket(getEntityId(), entries);
                for (var viewer : getViewers()) viewer.sendPacket(loaded.test(viewer) ? packed : data);
            } else super.sendPacketToViewersAndSelf(packet);
        }

        private void show(Player viewer, boolean packed) {
            var plain = getItemStack();
            var item = packed ? custom.withAmount(plain.amount()) : plain;
            viewer.sendPacket(new EntityMetaDataPacket(getEntityId(), Map.of(ITEM, Metadata.ItemStack(item))));
        }
    }

    public GroundHandoff(RaidAccess access, Consumer<Runnable> next, UnaryOperator<ItemStack> vanilla,
                         Predicate<Player> loaded) {
        this.access = access;
        this.next = next;
        this.vanilla = vanilla;
        this.loaded = loaded;
        access.world().eventNode().addListener(listener);
    }

    public void packChanged(Player viewer) {
        if (closed || viewer.getInstance() != access.world()) return;
        for (var drop : ground.keySet()) {
            if (!drop.isRemoved() && drop.isViewer(viewer)) drop.show(viewer, loaded.test(viewer));
        }
    }

    private @Nullable Cargo inventory(Player player) {
        if (closed || player.getInstance() != access.world() || !access.active(player) || access.downed(player.getUuid())
                || player.getOpenInventory() != null || !player.getInventory().getCursorItem().isAir()
                || !access.inside(player.getPosition())) return null;
        return access.inventory(player.getUuid());
    }

    public static boolean transferable(Cargo bag, int slot) {
        return bag.shareable(slot, bag.at(slot));
    }

    public void drop(Player player, int slot, boolean all) {
        Cargo bag = inventory(player);
        if (bag == null) return;
        var item = bag.at(slot);
        if (item == null) return;
        if (!transferable(bag, slot) || !all && item.amount > 1 && item.dura != null) {
            player.sendMessage("只能丢下本局新取得、可转交的普通物资。出发存量和受保护物资不可丢弃。");
            return;
        }
        int before = item.amount;
        ItemRecord stock = item.copy();
        if (!all) stock.amount = 1;
        spawn(player, bag, stock, null, () -> bag.shareable(slot, item) && item.amount == before
                && stock.id.equals(item.id) && Objects.equals(stock.dura, item.dura)
                && bag.consume(slot, item, stock.amount));
    }

    public void dropPack(Player player, GroundPack pack) {
        var bag = inventory(player);
        if (bag == null || !pack.matches(bag)) {
            player.sendMessage("无法卸包，状态或物资已变化，请重新查看物品栏。");
            return;
        }
        if (ground.values().stream().filter(parcel -> parcel.pack != null).count() >= MAX_PACKS) {
            player.sendMessage("场内落地背包已达上限，请先取回已有的背包。");
            return;
        }
        spawn(player, bag, pack.shell(), pack, () -> pack.detach(bag));
    }

    private void spawn(Player player, Cargo bag, ItemRecord stock, @Nullable GroundPack pack, BooleanSupplier debit) {
        var catalog = access.catalog();
        var icon = ItemStack.builder(Material.PAPER).maxStackSize(catalog.stack(stock.id)).amount(stock.amount)
                .set(DataComponents.ITEM_MODEL, catalog.model(stock.id)).customName(Component.text(catalog.name(stock.id))).build();
        Drop drop = new Drop(vanilla.apply(icon), icon, loaded);
        // Publish an inert entity first. A cancelled or delayed registration must leave the bag intact.
        var at = player.getPosition().add(0, pack == null ? player.getEyeHeight() - .3 : .2, 0);
        if (pack != null) drop.setNoGravity(true);
        boolean committed = false;
        boolean pending = false;
        try {
            if (!access.world().isChunkLoaded(at)) return;
            var added = drop.setInstance(access.world(), at);
            if (added == null) return;
            if (!added.isDone()) {
                pending = true;
                added.whenComplete((unused, error) -> next.accept(drop::remove));
                return;
            }
            added.getNow(null);
            if (drop.isRemoved() || access.world().getEntityById(drop.getEntityId()) != drop) return;
            if (pack == null) drop.setVelocity(at.direction().mul(6).add(0, 2, 0));
            if (inventory(player) != bag || !debit.getAsBoolean()) return;
            ground.put(drop, new Parcel(stock, now, pack));
            committed = true;
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.WARNING, "Cannot spawn ground handoff", error);
        } finally {
            if (!committed) {
                if (!pending && drop.getChunk() != null && !drop.isRemoved()) drop.remove();
                player.sendMessage(pack == null ? "当前位置无法丢下物资，物品仍在原格。"
                        : "无法卸包，请检查位置、试用品、格位和重复编号。背包未转移。");
            }
        }
        access.sync(player);
        if (pack != null) {
            player.sendMessage("已卸下背包 · 内含 " + pack.size() + " 组 · " + (pack.shared() ? "本局其他玩家也可拾取" : "仅本人可取回")
                    + "。空背包位潜行拾取，留在地上的物品不会随你撤离。");
        } else player.sendMessage("已丢下「" + catalog.name(stock.id) + "」×" + stock.amount + "，本局其他玩家也可拾取。");
    }

    private void pickup(PickupItemEvent event) {
        if (!(event.getItemEntity() instanceof Drop drop)) return;
        event.setCancelled(true);
        if (event.getLivingEntity() instanceof Player p) next.accept(() -> take(p, drop));
    }

    private void take(Player player, Drop drop) {
        Parcel parcel = ground.get(drop);
        if (parcel == null || drop.isRemoved() || !drop.isPickable() || drop.getInstance() != access.world()
                || !player.getBoundingBox().growSymmetrically(1, .5, 1).intersectEntity(player.getPosition(), drop)) return;
        Cargo bag = inventory(player);
        if (bag == null) return;
        var blocks = access.blocks();
        if (blocks != null && !blocks.reachable(player.getPosition().add(0, player.getEyeHeight(), 0),
                drop.getPosition().add(0, .125, 0))) return;
        if (parcel.pack != null) {
            var pack = parcel.pack;
            if (!player.isSneaking()) return;
            if (!pack.shared() && !bag.ownsPack(pack)) {
                hint(player, "此背包含受保护物资，仅卸下者可取回。");
                return;
            }
            if (!pack.equip(bag)) {
                hint(player, "背包位或物资编号冲突，无法整包拾取。");
                return;
            }
            ground.remove(drop);
            drop.sendPacketToViewers(new CollectItemPacket(drop.getEntityId(), player.getEntityId(), 1));
            drop.remove();
            access.sync(player);
            player.sendMessage("已拾取并穿戴背包 · 内含 " + pack.size() + " 组。");
            return;
        }
        ItemRecord stock = parcel.stock();
        int taken = bag.pickUp(stock, player.getHeldSlot());
        if (taken == 0) {
            hint(player, "没有合适的空位，物资仍在地上。");
            return;
        }
        // No callbacks before the debit. Another queued contact can take only the remainder.
        stock.amount -= taken;
        if (stock.amount == 0) {
            ground.remove(drop);
            drop.sendPacketToViewers(new CollectItemPacket(drop.getEntityId(), player.getEntityId(), taken));
            drop.remove();
        } else drop.setItemStack(drop.getItemStack().withAmount(stock.amount));
        access.sync(player);
        player.sendMessage("已拾取「" + access.catalog().name(stock.id) + "」×" + taken
                + (stock.amount > 0 ? "，地面还剩 " + stock.amount + " 件。" : "。"));
        player.playSound(Sound.sound(Key.key("minecraft:entity.item.pickup"), Sound.Source.PLAYER, .2f, 1.5f));
    }

    private void hint(Player player, String message) {
        if (now >= hints.getOrDefault(player.getUuid(), 0L)) {
            hints.put(player.getUuid(), now + 40);
            player.sendMessage(message);
        }
    }

    public void tick(long now) {
        this.now = now;
        ground.entrySet().removeIf(entry -> {
            var drop = entry.getKey();
            if (drop.isRemoved()) return true;
            long age = now - entry.getValue().created();
            if (entry.getValue().pack == null && (age >= LIFETIME || drop.getPosition().y() < -32)) {
                drop.remove();
                return true;
            }
            if (age >= DELAY && !drop.isPickable()) drop.setPickable(true);
            return false;
        });
    }

    public void close() {
        if (closed) return;
        closed = true;
        access.world().eventNode().removeListener(listener);
        for (var drop : ground.keySet()) if (!drop.isRemoved()) drop.remove();
        ground.clear();
        hints.clear();
    }
}
