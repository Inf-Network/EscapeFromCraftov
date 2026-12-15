package net.infnetwork.snowball.craftov.minestom.encounter.items;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Player;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.component.CustomModelData;
import net.minestom.server.item.component.SwingAnimation;
import net.minestom.server.item.component.TooltipDisplay;
import net.minestom.server.item.component.UseCooldown;
import net.minestom.server.network.packet.server.play.SetCooldownPacket;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** A temporary overlay on the inventory renderer's stack, scoped to one connection and slot. */
final class HandView {
    // The generated model reads the raw damage mark, then the cooldown fraction.
    static final int IDLE = 0, DRAW = 1, RESTORE = 2, FOCUS = 3, FOCUSED = 4;
    private static final String GROUP = "craftov:reload";
    private final Player player;
    private final int slot;
    private final String model;
    private final @Nullable PointerSurface pointer;
    private boolean pointerVisible;
    private ItemStack base = ItemStack.AIR;
    private ItemStack shown = ItemStack.AIR;
    private int mark = -1;
    private float originalView;
    private float focusedView;

    HandView(Player player, int slot, String model, RaidAccess access, boolean continuous) {
        pointer = continuous ? new PointerSurface(player, access) : null;
        this.player = player;
        this.slot = slot;
        this.model = model;
    }

    void point(long now) { if (pointer != null) pointer.tick(now); }

    void show(ItemRecord item, int state) {
        ItemStack current = player.getInventory().getItemStack(slot);
        if (!model.equals(current.get(DataComponents.ITEM_MODEL))) return;
        // Cargo sync may rebuild the slot during an animation. Keep the new name and lore.
        boolean available = pointer != null && pointer.enabled();
        if (!current.equals(shown)) base = current;
        else if (state == mark && pointerVisible == available) return;
        pointerVisible = available;
        mark = state;
        Map<String, String> fields = item.attach == null ? Map.of() : item.attach;
        var strings = List.of(Objects.toString(item.optic, ""), Objects.toString(fields.get("muzzle"), ""),
                Objects.toString(fields.get("grip"), ""), Objects.toString(fields.get("tactical"), ""),
                Objects.toString(fields.get("mag"), ""));
        shown = base.with(builder -> builder.maxStackSize(1)
                .set(DataComponents.MAX_DAMAGE, 5).set(DataComponents.DAMAGE, state)
                .set(DataComponents.UNBREAKABLE)
                .set(DataComponents.USE_COOLDOWN, new UseCooldown(0.05f, GROUP))
                .set(DataComponents.SWING_ANIMATION, new SwingAnimation(SwingAnimation.Type.NONE, 1))
                .set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(List.of(), List.of(), strings, List.of())));
        if (pointerVisible) {
            shown = shown.with(DataComponents.CAN_BREAK, PointerSurface.ALLOWED)
                    .with(DataComponents.TOOLTIP_DISPLAY, shown.get(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.EMPTY)
                            .without(DataComponents.CAN_BREAK));
        }
        player.getInventory().setItemStack(slot, shown);
    }

    void animate(int ticks) { player.sendPacket(new SetCooldownPacket(GROUP, ticks)); }

    void focus(double zoom) {
        if (focusedView != 0) return;
        originalView = player.getFieldViewModifier();
        // Vanilla uses (1 + movement / abilities.walkingSpeed) / 2 for its FOV multiplier.
        // Only the view modifier changes, so movement stays under the movement system's control.
        focusedView = (float) (originalView / Math.max(0.1, 2 / zoom - 1));
        player.setFieldViewModifier(focusedView);
    }

    void release() {
        if (focusedView != 0 && player.getFieldViewModifier() == focusedView) player.setFieldViewModifier(originalView);
        focusedView = 0;
    }

    void clear() {
        if (pointer != null) pointer.clear();
        release();
        animate(0);
        if (mark >= 0 && player.getInventory().getItemStack(slot).equals(shown)) {
            player.getInventory().setItemStack(slot, base);
        }
    }
}
