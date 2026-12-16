package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.kyori.adventure.text.Component;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.item.ItemStack;
import net.minestom.server.network.packet.server.play.SetSlotPacket;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import static net.minestom.server.utils.inventory.PlayerInventoryUtils.convertMinestomSlotToWindowSlot;

/** A single lobby try-on. The temporary model exists only in one connection's inventory packets. */
final class LookPreview {
    private static final int RAISE = 6;
    private static final short SLOT = (short) convertMinestomSlotToWindowSlot(Cargo.KNIFE);
    private final Map<Player, Trial> trials = new IdentityHashMap<>();
    private final LookInspection inspection;
    private final Predicate<Player> packed;
    private long now;

    private record Trial(Instance world, ItemStack original, byte previous, long start,
                         BooleanSupplier valid, Runnable back) {}

    LookPreview(LookInspection inspection, Predicate<Player> packed) {
        this.inspection = inspection;
        this.packed = packed;
    }

    boolean available(Player player) { return packed.test(player); }

    void start(Player player, String model, String name, BooleanSupplier valid, Runnable back) {
        if (trials.containsKey(player) || !valid.getAsBoolean() || !packed.test(player)
                || player.getOpenInventory() != null || !player.getInventory().getCursorItem().isAir()) return;
        var original = player.getInventory().getItemStack(Cargo.KNIFE);
        if (!LookInspection.MARKER.equals(original.get(DataComponents.USE_COOLDOWN))) return;
        inspection.switched(player);
        byte previous = player.getHeldSlot();
        trials.put(player, new Trial(player.getInstance(), original, previous, now + RAISE, valid, back));
        if (previous != Cargo.KNIFE) player.setHeldItemSlot((byte) Cargo.KNIFE);
        // SquadPlayer stamps the current window-zero revision. Peer equipment and all server-side
        // transfers continue to see the equipped look, including when the trial is locked.
        player.sendPacket(new SetSlotPacket(0, 0, SLOT, original.with(DataComponents.ITEM_MODEL, model)
                .withCustomName(Component.text("预览 · " + name))));
    }

    void quit(Player player) { trials.remove(player); }

    void cancel(Player player) {
        var trial = trials.remove(player);
        if (trial != null) restore(player, trial, false, true);
    }

    void switched(Player player) {
        // Both change packets can arrive before the next tick. Never overwrite the final selection.
        var trial = trials.remove(player);
        if (trial != null) restore(player, trial, false, false);
    }

    private void restore(Player player, Trial trial, boolean finished, boolean selectPrevious) {
        inspection.switched(player);
        if (!player.isOnline() || player.isRemoved() || player.getInstance() != trial.world) return;
        // Re-read the slot: the profile may have changed before an interrupted preview ended.
        player.sendPacket(new SetSlotPacket(0, 0, SLOT, player.getInventory().getItemStack(Cargo.KNIFE)));
        if (selectPrevious && player.getHeldSlot() == Cargo.KNIFE && trial.previous != Cargo.KNIFE) player.setHeldItemSlot(trial.previous);
        if (finished) trial.back.run();
    }

    void tick(long tick) {
        now = tick;
        if (trials.isEmpty()) return;
        var entries = trials.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            var player = entry.getKey();
            var trial = entry.getValue();
            boolean valid = player.isOnline() && !player.isRemoved() && player.getInstance() == trial.world
                    && player.getOpenInventory() == null && player.getHeldSlot() == Cargo.KNIFE
                    && trial.original.equals(player.getItemInMainHand()) && packed.test(player) && trial.valid.getAsBoolean();
            // Repeating F may restart the animation, but must never extend a temporary entitlement.
            boolean finished = valid && tick >= trial.start + LookInspection.LENGTH;
            if (!valid || finished) {
                entries.remove();
                restore(player, trial, finished, true);
            } else if (tick == trial.start) inspection.press(player, tick);
        }
    }
}
