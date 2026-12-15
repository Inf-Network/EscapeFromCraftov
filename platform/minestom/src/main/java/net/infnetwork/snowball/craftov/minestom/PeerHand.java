package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.MainHand;
import net.minestom.server.entity.Metadata;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.item.ItemAnimation;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.item.component.Consumable;
import net.minestom.server.item.component.CustomModelData;
import net.minestom.server.item.component.Equippable;
import net.minestom.server.network.packet.server.play.EntityEquipmentPacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.minestom.server.network.packet.server.play.SpawnEntityPacket;
import net.minestom.server.sound.SoundEvent;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static net.minestom.server.component.DataComponents.*;

/** Vanilla arm poses for other players. Only the outgoing equipment copy carries the animation. */
final class PeerHand {
    static final int LIVING = MetadataDef.LivingEntity.LIVING_ENTITY_FLAGS.index();
    private static final Consumable LOW_USE = new Consumable(3600f, ItemAnimation.CROSSBOW,
            SoundEvent.INTENTIONALLY_EMPTY, false, List.of());
    private static final List<ItemStack> RAISED_MODEL = List.of(ItemStack.of(Material.ARROW));
    private static final float ARM_TURN = (float) Math.toDegrees(.8);

    enum Pose {
        NONE, LOW, RAISED, RESTORE, EMPTY;

        byte flags(byte original) {
            if (this == NONE) return original;
            return (byte) ((original & ~3) | (this == LOW || this == RESTORE ? 1 : 0));
        }
    }

    private PeerHand() {}

    // 1.21.11 seeds a remote avatar's torso from the spawn head byte. The low-use animation
    // turns the dominant arm inward by 0.8 radians. Counter that turn at rest, leaving the
    // actual yaw/pitch alone. Minestom follows spawn with the real head look in the same batch.
    static SpawnEntityPacket spawn(SpawnEntityPacket packet, MainHand side, Pose pose, ItemStack item) {
        if (pose != Pose.LOW && pose != Pose.RESTORE && !(pose == Pose.NONE && beforeHandView(item))) return packet;
        float torso = packet.position().yaw() + (side == MainHand.RIGHT ? ARM_TURN : -ARM_TURN);
        return new SpawnEntityPacket(packet.entityId(), packet.uuid(), packet.type(), packet.position(),
                torso, packet.data(), packet.velocity());
    }

    private static boolean beforeHandView(ItemStack item) {
        // On first deployment the model is already equipped, but the first action tick can be later.
        String model = item.get(ITEM_MODEL);
        if (model == null || !model.startsWith("craftov:") || item.has(USE_COOLDOWN)) return false;
        var table = (Map<?, ?>) ContentTables.ITEMS.get("items");
        return table.get(model.substring("craftov:".length())) instanceof Map<?, ?> row && row.containsKey("gun");
    }

    static Pose pose(ItemStack item, boolean down, boolean recent) {
        if (down) return Pose.EMPTY;
        // Only HandView creates this combination. A menu icon or lobby stack is never a stance.
        var cooldown = item.get(USE_COOLDOWN);
        var model = item.get(ITEM_MODEL);
        if (cooldown == null || !"craftov:reload".equals(cooldown.cooldownGroup())
                || model == null || !model.startsWith("craftov:") || item.get(MAX_DAMAGE, 0) != 5
                || !item.has(CUSTOM_MODEL_DATA)) return Pose.NONE;
        return switch (item.get(DAMAGE, 0)) {
            case 0 -> recent ? Pose.RAISED : Pose.LOW;
            case 1 -> Pose.LOW;
            case 2 -> Pose.RESTORE;
            case 3, 4 -> Pose.RAISED;
            default -> Pose.NONE;
        };
    }

    // Never forward an inventory stack, even between two animation frames. Only the visible
    // material, model, wearable asset and the five HandView model selectors are public.
    private static ItemStack icon(EquipmentSlot slot, ItemStack real, Pose pose, boolean crouched,
                                  boolean packed, InventoryIcons icons) {
        if (real.isAir() || slot == EquipmentSlot.MAIN_HAND && pose == Pose.EMPTY) return ItemStack.AIR;
        var model = real.get(ITEM_MODEL);
        var base = ItemStack.of(real.material());
        if (model == null) return base;
        if (!packed) {
            if (model.startsWith("craftov:")) {
                return switch (slot) {
                    case HELMET -> ItemStack.of(Material.IRON_HELMET);
                    case CHESTPLATE -> ItemStack.of(Material.IRON_CHESTPLATE);
                    case LEGGINGS -> ItemStack.of(Material.LEATHER_LEGGINGS);
                    case BOOTS -> ItemStack.of(Material.LEATHER_BOOTS);
                    default -> icons.project(ItemStack.of(Material.PAPER).with(ITEM_MODEL, model));
                };
            }
            return model.startsWith("minecraft:") ? base.with(ITEM_MODEL, model) : base;
        }
        base = base.with(ITEM_MODEL, model);
        if (EquipmentSlot.armors().contains(slot)) {
            var worn = real.get(EQUIPPABLE);
            if (worn != null && worn.slot() == slot && worn.assetId() != null) {
                base = base.with(EQUIPPABLE, new Equippable(slot, Equippable.DEFAULT_EQUIP_SOUND,
                        worn.assetId(), null, null, false, false, false, false, false, Equippable.DEFAULT_SHEARING_SOUND));
            }
        }
        if (slot != EquipmentSlot.MAIN_HAND || pose == Pose.NONE) return base;
        boolean low = pose != Pose.RAISED;
        var data = real.get(CUSTOM_MODEL_DATA);
        if (data == null) return base;
        var selectors = data.strings().subList(0, Math.min(5, data.strings().size()));
        var flags = new CustomModelData(List.of(), List.of(low, crouched), selectors, List.of());
        var icon = ItemStack.of(low ? Material.PAPER : Material.CROSSBOW).with(ITEM_MODEL, model)
                .with(CUSTOM_MODEL_DATA, flags);
        return low ? icon.with(CONSUMABLE, LOW_USE) : icon.with(CHARGED_PROJECTILES, RAISED_MODEL);
    }

    static EntityEquipmentPacket equipment(EntityEquipmentPacket packet, Pose pose, boolean crouched,
                                            boolean packed, InventoryIcons icons) {
        var copy = new EnumMap<EquipmentSlot, ItemStack>(EquipmentSlot.class);
        for (var entry : packet.equipments().entrySet()) {
            copy.put(entry.getKey(), icon(entry.getKey(), entry.getValue(), pose, crouched, packed, icons));
        }
        return new EntityEquipmentPacket(packet.entityId(), copy);
    }

    static EntityMetaDataPacket flags(EntityMetaDataPacket packet, Pose pose) {
        var entry = packet.entries().get(LIVING);
        if (entry == null || pose == Pose.NONE) return packet;
        byte original = (byte) entry.value();
        byte shown = pose.flags(original);
        if (shown == original) return packet;
        var copy = new HashMap<>(packet.entries());
        copy.put(LIVING, Metadata.Byte(shown));
        return new EntityMetaDataPacket(packet.entityId(), copy);
    }

    static EntityMetaDataPacket flags(int id, byte flags) {
        return new EntityMetaDataPacket(id, Map.of(LIVING, Metadata.Byte(flags)));
    }
}
