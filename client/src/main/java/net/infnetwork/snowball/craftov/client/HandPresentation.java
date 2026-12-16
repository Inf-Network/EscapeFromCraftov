package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.client.mixin.HandLayers;
import net.infnetwork.snowball.craftov.client.mixin.HandTransform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomModelData;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/** Animate the selected Craftov model using the currently loaded pack's two display poses. */
final class HandPresentation {
    private static final Identifier GROUP = Identifier.fromNamespaceAndPath("craftov", "reload");
    private final FocusMotion motion;
    private @Nullable Identifier model;
    private @Nullable CustomModelData detail;
    private @Nullable ItemTransform rest, raised;
    private @Nullable ItemStack closeModel;
    private int slot;
    private boolean left;
    private long renderTime;

    HandPresentation(FocusMotion motion) { this.motion = motion; }

    void clear() {
        motion.clear();
        model = null;
        detail = null;
        rest = raised = null;
        closeModel = null;
        renderTime = 0;
    }

    int selectedSlot(Minecraft game) {
        if (model == null || game.player == null || game.screen != null || game.getOverlay() != null
                || game.player.isSpectator() || game.player.getInventory().getSelectedSlot() != slot) return -1;
        var stack = game.player.getMainHandItem();
        return model.equals(stack.get(DataComponents.ITEM_MODEL)) && eligible(stack.getDamageValue())
                && Objects.equals(detail, stack.get(DataComponents.CUSTOM_MODEL_DATA)) ? slot : -1;
    }

    void tick(Minecraft game, float previousView, long now) {
        var player = game.player;
        if (player == null || game.screen != null || player.isSpectator() || game.getOverlay() != null) {
            clear();
            return;
        }
        ItemStack stack = player.getMainHandItem();
        int current = player.getInventory().getSelectedSlot();
        var id = stack.get(DataComponents.ITEM_MODEL);
        var data = stack.get(DataComponents.CUSTOM_MODEL_DATA);
        var group = stack.get(DataComponents.USE_COOLDOWN);
        int mark = stack.getDamageValue();
        if (current > 1 || id == null || !id.getNamespace().equals("craftov") || group == null
                || !GROUP.equals(group.cooldownGroup().orElse(null)) || data == null || data.strings().size() != 5
                || stack.getMaxDamage() != 5 || !(mark == 0 || mark == 3 || mark == 4)) {
            clear();
            return;
        }
        boolean mirrored = player.getMainArm() == HumanoidArm.LEFT;
        if (current != slot || !id.equals(model) || mirrored != left || !data.equals(detail)) {
            clear();
            // Magnified views use a full-screen overlay, not two poses of one body.
            String variant = Objects.toString(data.getString(0), "");
            if (!(variant.isEmpty() || variant.equals("optic_reddot") || variant.equals("optic_holo"))
                    || id.getPath().equals("awr") || id.getPath().equals("dm14")) return;
            var resource = Identifier.fromNamespaceAndPath("craftov", "models/item/gun_ads/" + id.getPath()
                    + (variant.isEmpty() ? "" : "__" + variant) + ".json");
            if (game.getResourceManager().getResource(resource).isEmpty()) return;
            slot = current;
            model = id;
            detail = data;
            left = mirrored;
        }
        int ticks = 3;
        if (mark == 3) {
            var cooldowns = player.getCooldowns();
            float remaining = cooldowns.getCooldownPercent(stack, 0);
            float step = remaining - cooldowns.getCooldownPercent(stack, 1);
            if (step > 0) ticks = Math.round(remaining / step);
        }
        motion.sample(mark != 0, ticks, previousView, now);
    }

    float frame(float target, long now) {
        renderTime = now;
        return motion.frame(target, now);
    }

    void apply(LocalPlayer player, ItemStack stack, ItemDisplayContext context, ItemModelResolver resolver,
               ItemStackRenderState state) {
        if (model == null || renderTime == 0 || left != context.leftHand() || !context.firstPerson()
                || slot != player.getInventory().getSelectedSlot() || !model.equals(stack.get(DataComponents.ITEM_MODEL))
                || !Objects.equals(detail, stack.get(DataComponents.CUSTOM_MODEL_DATA))) return;
        // The inventory can already have the next pose while the renderer still owns
        // the previous one. Only bridge changes of the pose mark on this same model.
        var held = player.getMainHandItem();
        if (!model.equals(held.get(DataComponents.ITEM_MODEL))
                || !Objects.equals(detail, held.get(DataComponents.CUSTOM_MODEL_DATA))) return;
        int mark = stack.getDamageValue();
        int current = held.getDamageValue();
        if (!eligible(mark) || !eligible(current)) return;
        // The cooldown is global to the display group. Between the inventory update and
        // the next hand tick, the stale idle model would interpret a rise as a flash.
        if (mark == 0 && current == 3) {
            resolver.updateForTopItem(state, held, context, player.level(), player, player.getId() + context.ordinal());
            mark = current;
        }
        if (!motion.moving(renderTime) && mark != 3) return;
        if (mark == 0 && player.getCooldowns().isOnCooldown(stack)) return;
        var layers = (HandLayers) state;
        if (layers.infClient$count() != 1) return;
        if (rest == null || raised == null) {
            // Resolve only at transition start. Never edit the live stack or the player's timers.
            var sample = stack.copy();
            sample.remove(DataComponents.USE_COOLDOWN);
            rest = endpoint(resolver, player, context, sample, 0);
            raised = endpoint(resolver, player, context, sample, 4);
            closeModel = sample;
            if (rest == null || raised == null || rest.equals(raised)) {
                clear();
                return;
            }
        }
        float t = motion.pose(renderTime);
        // The normal mesh contains extra geometry behind the hand. Use the pack's
        // cropped mesh until the camera is well clear on the way out.
        if (mark == 0 && t > .01f && closeModel != null) {
            resolver.updateForTopItem(state, closeModel, context, player.level(), player, player.getId() + context.ordinal());
            if (layers.infClient$count() != 1) return;
        }
        var transform = new ItemTransform(lerp(rest.rotation(), raised.rotation(), t),
                lerp(rest.translation(), raised.translation(), t), lerp(rest.scale(), raised.scale(), t));
        layers.infClient$layers()[0].setTransform(transform);
    }

    private static boolean eligible(int mark) { return mark == 0 || mark == 3 || mark == 4; }

    private static @Nullable ItemTransform endpoint(ItemModelResolver resolver, LocalPlayer player,
                                                    ItemDisplayContext context, ItemStack sample, int mark) {
        sample.set(DataComponents.DAMAGE, mark);
        var state = new ItemStackRenderState();
        resolver.updateForTopItem(state, sample, context, player.level(), player, player.getId() + context.ordinal());
        var layers = (HandLayers) state;
        return layers.infClient$count() == 1 ? ((HandTransform) layers.infClient$layers()[0]).infClient$transform() : null;
    }

    private static Vector3f lerp(Vector3fc a, Vector3fc b, float t) {
        return new Vector3f(a).lerp(b, t);
    }
}
