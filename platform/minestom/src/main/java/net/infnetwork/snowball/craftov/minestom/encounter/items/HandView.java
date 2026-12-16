package net.infnetwork.snowball.craftov.minestom.encounter.items;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.kyori.adventure.key.Key;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.attribute.Attribute;
import net.minestom.server.entity.attribute.AttributeModifier;
import net.minestom.server.entity.attribute.AttributeOperation;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.component.CustomModelData;
import net.minestom.server.item.component.SwingAnimation;
import net.minestom.server.item.component.TooltipDisplay;
import net.minestom.server.item.component.UseCooldown;
import net.minestom.server.network.packet.server.play.BundlePacket;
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
    // Vanilla lowers the entire first-person model while its own interaction indicator
    // resets. The resource pack already supplies the animation for this slot.
    private static final Key STEADY = Key.key("craftov:hand_view");
    private @Nullable AttributeModifier steady;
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

    // The client may otherwise process the view and the slot on opposite sides of its
    // render tick. Never leave a bundle open across input processing or a server tick.
    private static final BundlePacket BOUNDARY = new BundlePacket();

    void beginFocus(ItemRecord item, int ticks, double zoom) {
        player.sendPacket(BOUNDARY);
        try {
            display(item, FOCUS);
            animate(ticks);
            focus(zoom);
        } finally {
            player.sendPacket(BOUNDARY);
        }
    }

    void show(ItemRecord item, int state) {
        if (focusedView == 0 || state == FOCUS || state == FOCUSED) {
            display(item, state);
            return;
        }
        player.sendPacket(BOUNDARY);
        try {
            release();
            animate(0);
            display(item, state);
        } finally {
            player.sendPacket(BOUNDARY);
        }
    }

    private void display(ItemRecord item, int state) {
        ItemStack current = player.getInventory().getItemStack(slot);
        if (player.getHeldSlot() != slot || !model.equals(current.get(DataComponents.ITEM_MODEL))) {
            releaseMotion();
            return;
        }
        // Item stacks are rebuilt for each counter update. Hold the modifier for this view
        // instead of removing and adding it on every stack change for every viewer.
        if (steady == null) {
            var speed = player.getAttribute(Attribute.ATTACK_SPEED);
            if (speed.modifiers().stream().noneMatch(mod -> mod.id().equals(STEADY))) {
                steady = new AttributeModifier(STEADY, 100, AttributeOperation.ADD_VALUE);
                speed.addModifier(steady);
            }
        }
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

    private void focus(double zoom) {
        if (focusedView != 0) return;
        originalView = player.getFieldViewModifier();
        // Vanilla uses (1 + movement / abilities.walkingSpeed) / 2 for its FOV multiplier.
        // Only the view modifier changes, so movement stays under the movement system's control.
        focusedView = (float) (originalView / Math.max(0.1, 2 / zoom - 1));
        player.setFieldViewModifier(focusedView);
    }

    private void release() {
        if (focusedView != 0 && player.getFieldViewModifier() == focusedView) player.setFieldViewModifier(originalView);
        focusedView = 0;
    }

    private void releaseMotion() {
        if (steady == null) return;
        var speed = player.getAttribute(Attribute.ATTACK_SPEED);
        // The current connection may have received a replacement since this view opened.
        if (speed.modifiers().stream().anyMatch(mod -> mod == steady)) speed.removeModifier(steady);
        steady = null;
    }

    void clear() {
        releaseMotion();
        if (pointer != null) pointer.clear();
        release();
        animate(0);
        if (mark >= 0 && player.getInventory().getItemStack(slot).equals(shown)) {
            player.getInventory().setItemStack(slot, base);
        }
    }
}
