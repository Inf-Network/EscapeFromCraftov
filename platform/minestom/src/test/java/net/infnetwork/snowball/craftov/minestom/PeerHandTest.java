package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.MainHand;
import net.minestom.server.entity.Metadata;
import net.minestom.server.item.ItemAnimation;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.item.component.CustomModelData;
import net.minestom.server.item.component.Equippable;
import net.minestom.server.item.component.UseCooldown;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.LazyPacket;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.EntityEquipmentPacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.minestom.server.network.packet.server.play.SpawnEntityPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.minestom.PeerHand.Pose.*;
import static net.minestom.server.component.DataComponents.*;
import static net.minestom.server.entity.EquipmentSlot.*;
import static org.junit.jupiter.api.Assertions.*;

/** Round-trip the observer packet, including slots that are normally empty in a live raid. */
final class PeerHandTest {
    private static final InventoryIcons ICONS = new InventoryIcons(new LootCatalog());

    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static ItemStack privateItem() {
        return ItemStack.of(Material.PAPER, 27).with(ITEM_MODEL, "craftov:tape")
                .withCustomName(Component.text("private name"))
                .withLore(List.of(Component.text("单价 ◈123456 · 已投保 · private")))
                .with(CUSTOM_MODEL_DATA, new CustomModelData(List.of(17f), List.of(true),
                        List.of("one", "two", "three", "four", "five", "private"), List.of()))
                .with(ENCHANTMENT_GLINT_OVERRIDE, true);
    }

    private static ItemStack animation(int frame) {
        return privateItem().withAmount(1).with(MAX_STACK_SIZE, 1).with(MAX_DAMAGE, 5)
                .with(DAMAGE, frame).with(USE_COOLDOWN, new UseCooldown(.05f, "craftov:reload"));
    }

    private static SquadPlayer player(String name, List<SendablePacket> sent) {
        var connection = new PlayerConnection() {
            @Override public void sendPacket(SendablePacket packet) { sent.add(packet); }
            @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
        };
        var player = new SquadPlayer(connection, new GameProfile(UUID.randomUUID(), name), ICONS);
        connection.setPlayer(player);
        connection.setClientState(ConnectionState.PLAY);
        connection.setServerState(ConnectionState.PLAY);
        return player;
    }

    @Test void lateEquipmentAfterUnregisterNeverBypassesThePeerProjection() {
        var manager = MinecraftServer.getInstanceManager();
        var world = manager.createInstanceContainer();
        var sent = new ArrayList<SendablePacket>();
        var viewer = player("Observer", sent);
        var actor = player("Peer", new ArrayList<>());
        var npc = new Entity(EntityType.ARMOR_STAND);
        try {
            world.viewDistance(2);
            var pos = new Pos(.5, 65, .5);
            Transfers.load(world, pos, 3).join();
            var members = List.of(viewer.getUuid(), actor.getUuid());
            var projection = new SquadView(viewer, world, 1, members, true, true);
            viewer.view(projection);
            actor.view(new SquadView(actor, world, 1, members, true, true));
            viewer.setInstance(world, pos).join();
            actor.setInstance(world, pos.add(2, 0, 0)).join();
            npc.setInstance(world, pos.add(3, 0, 0)).join();
            int id = actor.getEntityId();
            assertSame(actor, projection.peer(id));
            var equipment = Map.of(MAIN_HAND, privateItem(), OFF_HAND, privateItem());
            var late = new EntityEquipmentPacket(id, equipment);
            var delayed = new LazyPacket(() -> late);
            sent.clear();
            viewer.sendPacket(late);
            var visible = assertInstanceOf(EntityEquipmentPacket.class, sent.getFirst());
            assertEquals(1, visible.equipments().get(OFF_HAND).amount());
            actor.remove();
            assertNull(projection.peer(id));
            assertNull(world.getEntityById(id));
            sent.clear();
            viewer.sendPacket(late);
            viewer.sendPacket(delayed);
            assertTrue(sent.isEmpty(), "unresolved direct or lazy equipment escaped");
            var self = new EntityEquipmentPacket(viewer.getEntityId(), equipment);
            var stand = new EntityEquipmentPacket(npc.getEntityId(), equipment);
            viewer.sendPacket(self);
            viewer.sendPacket(stand);
            assertEquals(List.of(self, stand), sent);
            viewer.view(null);
            sent.clear();
            viewer.sendPacket(late);
            assertTrue(sent.isEmpty(), "late equipment escaped after clearing the raid view");
        } finally {
            if (npc.getInstance() != null) npc.remove();
            if (actor.getInstance() != null) actor.remove();
            if (viewer.getInstance() != null) viewer.remove();
            manager.unregisterInstance(world);
        }
    }

    private static Map<EquipmentSlot, ItemStack> wire(EntityEquipmentPacket packet, PeerHand.Pose pose, boolean packed) {
        var result = PeerHand.equipment(packet, pose, true, packed, ICONS);
        var bytes = NetworkBuffer.resizableBuffer();
        bytes.write(EntityEquipmentPacket.SERIALIZER, result);
        bytes.readIndex(0);
        var decoded = bytes.read(EntityEquipmentPacket.SERIALIZER);
        assertEquals(packet.entityId(), decoded.entityId());
        assertEquals(packet.equipments().keySet(), decoded.equipments().keySet());
        return decoded.equipments();
    }

    @Test void allSlotsUseOnlyAppearanceEvenForOrdinaryOrVanillaStacks() {
        for (var source : List.of(privateItem(), privateItem().with(ITEM_MODEL, "minecraft:apple"))) {
            var equipment = new EnumMap<EquipmentSlot, ItemStack>(EquipmentSlot.class);
            for (var slot : EquipmentSlot.values()) equipment.put(slot, source);
            var original = new EntityEquipmentPacket(42, equipment);
            for (boolean packed : List.of(true, false)) {
                var items = wire(original, NONE, packed);
                for (var item : items.values()) {
                    assertEquals(ItemStack.of(item.material()).with(ITEM_MODEL, item.get(ITEM_MODEL)), item);
                    assertEquals(1, item.amount());
                    if (!packed) assertTrue(item.get(ITEM_MODEL).startsWith("minecraft:"));
                }
                assertSame(source, original.equipments().get(OFF_HAND));
                assertEquals(27, source.amount());
                assertFalse(source.get(LORE).isEmpty());
            }
        }
    }

    @Test void wearableRetainsOnlyAnAssetForTheMatchingSlot() {
        var privateWorn = new Equippable(HELMET, Equippable.DEFAULT_EQUIP_SOUND, "craftov:helmet_light",
                "craftov:private", null, true, true, true, true, true, Equippable.DEFAULT_SHEARING_SOUND);
        var worn = privateItem().with(EQUIPPABLE, privateWorn);
        var packet = new EntityEquipmentPacket(7, Map.of(HELMET, worn, OFF_HAND, worn, CHESTPLATE, worn));
        var packed = wire(packet, NONE, true);
        assertEquals("craftov:helmet_light", packed.get(HELMET).get(EQUIPPABLE).assetId());
        assertNull(packed.get(HELMET).get(EQUIPPABLE).cameraOverlay());
        assertNull(packed.get(OFF_HAND).get(EQUIPPABLE));
        assertNull(packed.get(CHESTPLATE).get(EQUIPPABLE));
        var plain = wire(packet, NONE, false);
        assertEquals(ItemStack.of(Material.IRON_HELMET), plain.get(HELMET));
        assertEquals(ItemStack.of(Material.IRON_CHESTPLATE), plain.get(CHESTPLATE));
        for (var item : List.of(plain.get(OFF_HAND), packed.get(OFF_HAND), packed.get(HELMET))) {
            assertEquals(1, item.amount());
            assertNull(item.get(CUSTOM_NAME));
            assertTrue(item.get(LORE, List.of()).isEmpty());
        }
    }

    @Test void activeCopiesExcludePrivateFieldsAtEveryTransition() {
        var sequence = List.of(LOW, LOW, RESTORE, RAISED, RAISED);
        for (int mark = 0; mark < sequence.size(); mark++) {
            var source = animation(mark);
            var pose = PeerHand.pose(source, false, false);
            assertEquals(sequence.get(mark), pose);
            var packet = new EntityEquipmentPacket(9, Map.of(MAIN_HAND, source, OFF_HAND, privateItem()));
            var item = wire(packet, pose, true).get(MAIN_HAND);
            assertEquals(List.of(pose != RAISED, true), item.get(CUSTOM_MODEL_DATA).flags());
            assertEquals(List.of("one", "two", "three", "four", "five"), item.get(CUSTOM_MODEL_DATA).strings());
            assertTrue(item.get(CUSTOM_MODEL_DATA).floats().isEmpty());
            assertNull(item.get(CUSTOM_NAME));
            assertTrue(item.get(LORE, List.of()).isEmpty());
            assertNull(item.get(USE_COOLDOWN));
            if (pose == RAISED) assertEquals(List.of(ItemStack.of(Material.ARROW)), item.get(CHARGED_PROJECTILES));
            else assertEquals(ItemAnimation.CROSSBOW, item.get(CONSUMABLE).animation());
            var plain = wire(packet, pose, false).get(MAIN_HAND);
            assertEquals(ItemStack.of(Material.PAPER).with(ITEM_MODEL, "minecraft:string"), plain);
            assertSame(source, packet.equipments().get(MAIN_HAND));
            assertEquals(6, source.get(CUSTOM_MODEL_DATA).strings().size());
        }
        assertEquals(NONE, PeerHand.pose(privateItem(), false, true));
        assertEquals(RAISED, PeerHand.pose(animation(0), false, true));
        assertEquals(RESTORE, PeerHand.pose(animation(2), false, true));
        assertEquals(EMPTY, PeerHand.pose(animation(3), true, true));
        var packet = new EntityEquipmentPacket(42, Map.of(MAIN_HAND, animation(3)));
        for (boolean packed : List.of(false, true)) assertTrue(wire(packet, EMPTY, packed).get(MAIN_HAND).isAir());
    }

    @Test void useOnlyChangesTwoBitsOnTheRecipientCopy() {
        for (int value = 0; value <= 255; value++) {
            var packet = new EntityMetaDataPacket(42, Map.of(PeerHand.LIVING, Metadata.Byte((byte) value),
                    0, Metadata.Byte((byte) 0x42)));
            for (var pose : PeerHand.Pose.values()) {
                var projected = PeerHand.flags(packet, pose);
                byte flags = (byte) projected.entries().get(PeerHand.LIVING).value();
                assertEquals(value & ~3, Byte.toUnsignedInt(flags) & ~3);
                assertEquals(pose == NONE ? value & 3 : pose == LOW || pose == RESTORE ? 1 : 0, flags & 3);
                assertSame(packet.entries().get(0), projected.entries().get(0));
                assertEquals((byte) value, packet.entries().get(PeerHand.LIVING).value());
            }
        }
    }

    @Test void idleArmTurnIsMirroredAndNeverRotatesTheActualPlayerOrOrdinaryItems() {
        var source = new SpawnEntityPacket(17, UUID.randomUUID(), EntityType.PLAYER,
                new Pos(13.5, 65, 92.9, 42, 0), 42, 0, Vec.ZERO);
        var starter = ItemStack.of(Material.PAPER).with(ITEM_MODEL, "craftov:k47");
        for (var side : MainHand.values()) {
            var initial = PeerHand.spawn(source, side, NONE, starter);
            assertEquals(initial, PeerHand.spawn(source, side, LOW, animation(0)));
            assertEquals(initial, PeerHand.spawn(source, side, RESTORE, animation(2)));
            assertSame(source, PeerHand.spawn(source, side, RAISED, animation(4)));
            assertSame(source, PeerHand.spawn(source, side, EMPTY, animation(0)));
            assertSame(source, PeerHand.spawn(source, side, NONE, privateItem()));
            var bytes = NetworkBuffer.resizableBuffer();
            bytes.write(SpawnEntityPacket.SERIALIZER, initial);
            bytes.readIndex(0);
            var decoded = bytes.read(SpawnEntityPacket.SERIALIZER);
            assertEquals(42, decoded.position().yaw(), 360.0 / 256);
            assertEquals(42 + (side == MainHand.RIGHT ? 1 : -1) * Math.toDegrees(.8), decoded.headRot(), 360.0 / 256);
            assertEquals(source.position(), initial.position());
            assertEquals(source.uuid(), decoded.uuid());
            assertEquals(42f, source.headRot());
        }
    }
}
