package net.infnetwork.snowball.craftov.minestom.encounter.items;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.hud.HandProgress;
import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EquipmentSlotGroup;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.attribute.Attribute;
import net.minestom.server.entity.attribute.AttributeModifier;
import net.minestom.server.entity.attribute.AttributeOperation;
import net.minestom.server.instance.Instance;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.item.component.AttributeList;
import net.minestom.server.item.component.SwingAnimation;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.BundlePacket;
import net.minestom.server.network.packet.server.play.PlayerAbilitiesPacket;
import net.minestom.server.network.packet.server.play.SetCooldownPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the tick-thread contract and vanilla components without opening any sockets. */
final class ItemActionsTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final ItemRules RULES = new ItemRules();

    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private final UUID id = UUID.randomUUID();
    private final List<String> changes = new ArrayList<>();
    private final List<SetCooldownPacket> animations = new ArrayList<>();
    private final List<String> strips = new ArrayList<>();
    private final Player player = new Player(new PlayerConnection() {
        @Override public void sendPacket(SendablePacket packet) {
            if (packet instanceof BundlePacket) changes.add("boundary");
            if (packet instanceof PlayerAbilitiesPacket) changes.add("view");
            if (packet instanceof SetCooldownPacket cooldown) {
                changes.add("timer");
                animations.add(cooldown);
            }
        }
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    }, new GameProfile(id, "ItemTest")) {
        @Override public void sendActionBar(Component line) {
            strips.add(PlainTextComponentSerializer.plainText().serialize(line));
        }
    };
    private final Profile profile = new Profile(id, "ItemTest");
    private final TestAccess access = new TestAccess();
    private final ItemActions actions = new ItemActions(access);
    private final Cargo bag;
    private final ItemRecord item;
    private final ItemRules.Skill skill;

    ItemActionsTest() {
        player.getPlayerConnection().setPlayer(player);
        CATALOG.starter(profile);
        bag = new Cargo(CATALOG, profile, true);
        item = bag.at(0);
        skill = RULES.skill(item.id);
        access.sync(player);
        access.syncs = 0;
    }

    private final class TestAccess implements RaidAccess {
        boolean active = true;
        boolean pointer;
        @Override public boolean pointerEnabled(Player p) { return pointer && p == player; }
        boolean down;
        boolean rushing;
        @Override public boolean rushing(UUID id) { return rushing; }
        int casts;
        int syncs;
        int hints;
        double points;
        double range;

        @Override public Instance world() { throw new AssertionError("No world lookup"); }
        @Override public String map() { return "proving"; }
        @Override public String tier() { return "NORMAL"; }
        @Override public LootCatalog catalog() { return CATALOG; }
        @Override public Collection<Player> players() { return List.of(player); }
        @Override public boolean active(Player user) { return active && user == player; }
        @Override public boolean allies(UUID first, UUID second) { throw new AssertionError(); }
        @Override public Cargo inventory(UUID uuid) { return id.equals(uuid) ? bag : null; }
        @Override public boolean downed(UUID uuid) { return down; }
        @Override public void itemHintSent(Player user) {
            assertSame(player, user);
            assertEquals(++hints, strips.size(), "notify only after sending exactly one action bar");
        }
        @Override public void sync(Player user) {
            syncs++;
            for (int slot = 0; slot < 2; slot++) {
                ItemRecord record = bag.at(slot);
                user.getInventory().setItemStack(slot, record == null ? ItemStack.AIR : ItemStack.of(Material.PAPER)
                        .with(DataComponents.ITEM_MODEL, CATALOG.model(record.id))
                        .withCustomName(Component.text(CATALOG.name(record.id))));
            }
        }
        @Override public void cast(Player user, double points, double range) {
            assertSame(player, user);
            casts++;
            this.points = points;
            this.range = range;
        }
        @Override public void hit(Player victim, UUID source, double points, String cause) { fail(); }
        @Override public void defeated(Player user, Entity npc) { fail(); }
        @Override public void eliminated(UUID id, UUID source, String cause) { fail(); }
    }

    private ItemStack held() { return player.getInventory().getItemStack(player.getHeldSlot()); }

    private void ready() {
        actions.tick(0);
        assertEquals(HandView.DRAW, held().get(DataComponents.DAMAGE));
        actions.tick(100);
        assertEquals(HandView.IDLE, held().get(DataComponents.DAMAGE));
    }

    @Test void audioVariantFollowsOnlyTheCurrentItemTableEntry() {
        assertFalse(RULES.quietAudio(item));
        item.attach = Map.of("grip", "att_suppressor");
        assertFalse(RULES.quietAudio(item));
        item.attach = Map.of("muzzle", "unknown");
        assertFalse(RULES.quietAudio(item));
        item.attach = Map.of("muzzle", "att_suppressor");
        assertTrue(RULES.quietAudio(item));
        item.attach = Map.of();
        assertFalse(RULES.quietAudio(item));
    }

    @Test void latePackAcknowledgementCanAddAndRevokeTheTemporaryHint() {
        var view = new HandView(player, 0, CATALOG.model(item.id), access, true);
        ItemStack before = held();
        view.show(item, HandView.IDLE);
        assertFalse(held().has(DataComponents.CAN_BREAK));
        access.pointer = true;
        view.show(item, HandView.IDLE);
        assertEquals(PointerSurface.ALLOWED, held().get(DataComponents.CAN_BREAK));
        assertTrue(held().get(DataComponents.TOOLTIP_DISPLAY).hiddenComponents().contains(DataComponents.CAN_BREAK));
        access.pointer = false;
        view.show(item, HandView.IDLE);
        assertFalse(held().has(DataComponents.CAN_BREAK));
        view.clear();
        assertEquals(before, held());
    }

    @Test void fullAndUnavailableHintsNotifyWithOrWithoutThePack() {
        ready();
        for (boolean packed : List.of(false, true)) {
            access.pointer = packed;
            item.ammo = skill.capacity();
            assertTrue(actions.dropKey(player));
            item.ammo = 0;
            bag.at(9).test = false;
            assertTrue(actions.primary(player));
            bag.at(9).test = true;
            assertTrue(actions.primary(player));
            assertTrue(actions.dropKey(player));
        }
        assertEquals(List.of("已补满", "物资已用尽 · 按 Q 补充", "没有可用的补充物资", "没有可用的补充物资",
                "已补满", "没有可用的补充物资"), strips);
        assertEquals(strips.size(), access.hints);
    }

    @Test void onlyVisibleStartAndCompletionMessagesNotifyEvenWhenAnActionIsCancelled() {
        ready();
        item.ammo--;
        access.pointer = true;
        assertTrue(actions.dropKey(player));
        assertEquals(0, access.hints, "a graphical start has no action bar");
        assertTrue(bag.move(9, 11));
        access.pointer = false;
        actions.tick(250);
        assertEquals(0, access.syncs);
        assertEquals(1, access.hints);
        assertTrue(actions.dropKey(player));
        assertTrue(actions.dropKey(player));
        assertEquals(2, access.hints, "a busy repeat is silent");
        actions.tick(500);
        assertEquals(List.of("物资位置已变化，补充取消", "补充中", "已补充 1 份物资"), strips);
        assertEquals(strips.size(), access.hints);
    }

    @Test void aSingleInputNeverCreatesAnAutomaticTimer() {
        ready();
        assertTrue(RULES.continuous(item.id));
        assertFalse(RULES.continuous("p18"));
        assertFalse(RULES.continuous("unknown"));
        assertTrue(actions.primary(player));
        int remaining = item.ammo;
        for (int i = 101; i <= 201; i++) actions.tick(i);
        assertEquals(remaining, item.ammo);
        assertEquals(1, access.casts);
        assertFalse(held().has(DataComponents.CAN_BREAK));
    }

    @Test void spendsOncePerAcceptedInputAndNeverCastsOnEmpty() {
        int initial = item.ammo;
        actions.tick(0);
        assertTrue(actions.primary(player));
        assertEquals(0, access.casts);
        actions.tick(skill.drawTicks());
        assertTrue(actions.primary(player));
        assertTrue(actions.primary(player));
        assertEquals(1, access.casts);
        assertEquals(1, access.syncs);
        assertEquals(initial - 1, item.ammo);
        assertEquals(skill.points(), access.points);
        assertEquals(skill.range(), access.range);
        assertEquals(initial, profile.loadout.get(0).ammo);
        actions.tick(skill.drawTicks() + skill.interval());
        actions.primary(player);
        assertEquals(2, access.casts);
        item.ammo = 0;
        actions.tick(200);
        actions.primary(player);
        assertEquals(2, access.casts);
        assertEquals(0, item.ammo);
    }

    @Test void vanillaHandMotionIsSuppressedOnlyWhileTheOverlayOwnsTheSlot() {
        player.getInventory().addViewer(player);
        var existing = new AttributeList.Modifier(Attribute.ATTACK_SPEED,
                new AttributeModifier("test:existing", 2, AttributeOperation.ADD_VALUE), EquipmentSlotGroup.MAIN_HAND);
        var original = held().with(DataComponents.ATTRIBUTE_MODIFIERS, new AttributeList(existing));
        player.getInventory().setItemStack(0, original);
        double baseline = player.getAttributeValue(Attribute.ATTACK_SPEED);
        var view = new HandView(player, 0, CATALOG.model(item.id), access, true);
        for (int state : List.of(HandView.IDLE, HandView.FOCUS, HandView.FOCUSED, HandView.RESTORE, HandView.IDLE)) {
            view.show(item, state);
            var fields = held().get(DataComponents.ATTRIBUTE_MODIFIERS).modifiers();
            assertEquals(List.of(existing), fields);
            assertEquals(baseline + 100, player.getAttributeValue(Attribute.ATTACK_SPEED));
        }
        view.clear();
        assertEquals(original, held());
        assertEquals(baseline, player.getAttributeValue(Attribute.ATTACK_SPEED));
    }

    @Test void rebuildingAndReplacingTheSlotReleasesTheTemporaryView() {
        player.getInventory().addViewer(player);
        double baseline = player.getAttributeValue(Attribute.ATTACK_SPEED);
        ready();
        assertEquals(baseline + 100, player.getAttributeValue(Attribute.ATTACK_SPEED));
        access.sync(player);
        actions.tick(101);
        assertEquals(baseline + 100, player.getAttributeValue(Attribute.ATTACK_SPEED));
        var replacement = ItemStack.of(Material.COMPASS);
        player.getInventory().setItemStack(0, replacement);
        actions.switched(player);
        assertEquals(replacement, held());
        assertEquals(baseline, player.getAttributeValue(Attribute.ATTACK_SPEED));
    }

    @Test void switchingBothHandsAndAnOrdinarySlotReleasesTheView() {
        player.getInventory().addViewer(player);
        double baseline = player.getAttributeValue(Attribute.ATTACK_SPEED);
        ready();
        long tick = 101;
        for (int slot : List.of(1, 4, 0)) {
            player.setHeldItemSlot((byte) slot);
            actions.switched(player);
            assertEquals(baseline, player.getAttributeValue(Attribute.ATTACK_SPEED));
            actions.tick(tick++);
            assertEquals(baseline + (slot == 4 ? 0 : 100), player.getAttributeValue(Attribute.ATTACK_SPEED));
        }
        actions.close();
        assertEquals(baseline, player.getAttributeValue(Attribute.ATTACK_SPEED));
    }

    @Test void handViewDoesNotOverwriteOrRemoveAnUnrelatedModifier() {
        var speed = player.getAttribute(Attribute.ATTACK_SPEED);
        var existing = new AttributeModifier("craftov:hand_view", 2, AttributeOperation.ADD_VALUE);
        speed.addModifier(existing);
        ready();
        actions.remove(id);
        assertTrue(speed.modifiers().contains(existing));
        speed.removeModifier(existing);
        actions.tick(101);
        speed.addModifier(existing);
        actions.close();
        assertTrue(speed.modifiers().contains(existing));
    }

    @Test void focusAndReturnEachEmitOneClosedBundleWithinTheTick() {
        ready();
        changes.clear();
        actions.secondary(player);
        assertEquals(List.of("boundary", "timer", "view", "boundary"), changes);
        changes.clear();
        actions.release(player);
        actions.release(player);
        assertTrue(changes.isEmpty());
        actions.tick(101);
        actions.tick(102);
        assertEquals(List.of("boundary", "view", "timer", "boundary"), changes);
        assertEquals(HandView.IDLE, held().get(DataComponents.DAMAGE));
    }

    @Test void releaseKeepsQueuedInputIdentityUntilTheSameTicksDisplayPass() {
        ready();
        actions.secondary(player);
        ItemStack queued = player.getItemInMainHand();
        actions.release(player);
        assertFalse(actions.focusing(player));
        // Game.process still has this exact pre-release reference for subsequent inputs.
        assertSame(queued, player.getItemInMainHand());
        assertTrue(actions.secondary(player));
        assertTrue(actions.focusing(player));
        actions.tick(101);
        assertEquals(HandView.FOCUS, held().get(DataComponents.DAMAGE));
    }

    @Test void appliesModelFieldsAndRestoresTheExactOriginalView() {
        item.optic = "blue";
        item.attach = Map.of("grip", "tile");
        ItemStack original = held();
        player.setFieldViewModifier(0.12f);
        ready();
        assertEquals(original.get(DataComponents.CUSTOM_NAME), held().get(DataComponents.CUSTOM_NAME));
        assertEquals(List.of("blue", "", "tile", "", ""), held().get(DataComponents.CUSTOM_MODEL_DATA).strings());
        assertEquals(5, held().get(DataComponents.MAX_DAMAGE));
        assertTrue(held().has(DataComponents.UNBREAKABLE));
        assertEquals(SwingAnimation.Type.NONE, held().get(DataComponents.SWING_ANIMATION).type());
        assertEquals("craftov:reload", held().get(DataComponents.USE_COOLDOWN).cooldownGroup());
        assertTrue(actions.secondary(player));
        assertEquals(HandView.FOCUS, held().get(DataComponents.DAMAGE));
        float focused = player.getFieldViewModifier();
        assertTrue(focused > 0.12f);
        for (int i = 1; i <= skill.focusTicks(); i++) {
            actions.tick(100 + i);
            actions.secondary(player);
        }
        assertEquals(HandView.FOCUSED, held().get(DataComponents.DAMAGE));
        assertEquals(focused, player.getFieldViewModifier());
        actions.release(player);
        actions.tick(101 + skill.focusTicks());
        assertEquals(0.12f, player.getFieldViewModifier());
        assertEquals(HandView.IDLE, held().get(DataComponents.DAMAGE));
        actions.secondary(player);
        actions.tick(200);
        assertEquals(0.12f, player.getFieldViewModifier());
        actions.remove(id);
        assertEquals(original, held());
        assertEquals(new SetCooldownPacket("craftov:reload", 0), animations.getLast());
    }

    @Test void progressFollowsTheConfirmedActionAndNeverSpendsOrFinishesIt() {
        actions.tick(0);
        assertEquals(HandProgress.draw(0, skill.drawTicks(), 0), actions.progress(player));
        actions.tick(100);
        assertSame(HandProgress.IDLE, actions.progress(player));
        item.ammo -= 1;
        int original = bag.at(9).amount;
        access.rushing = true;
        assertTrue(actions.dropKey(player));
        access.rushing = false;
        int duration = animations.getLast().cooldownTicks();
        for (int elapsed = 0; elapsed < duration; elapsed++) {
            actions.tick(100 + elapsed);
            assertEquals(HandProgress.restore(100, 100 + duration, 100 + elapsed), actions.progress(player));
            assertEquals(original, bag.at(9).amount);
        }
        actions.tick(100 + duration);
        assertSame(HandProgress.IDLE, actions.progress(player));
        assertEquals(original - 1, bag.at(9).amount);
    }

    @Test void changingSlotsOrOpeningAMenuClearsTheCurrentProgress() {
        ready();
        item.ammo -= 1;
        assertTrue(actions.dropKey(player));
        assertNotSame(HandProgress.IDLE, actions.progress(player));
        actions.switched(player);
        assertSame(HandProgress.IDLE, actions.progress(player));
        actions.tick(180);
        actions.tick(220);
        assertTrue(actions.dropKey(player));
        player.openInventory(new Inventory(InventoryType.CHEST_1_ROW, "状态"));
        assertSame(HandProgress.IDLE, actions.progress(player));
        actions.tick(221);
        player.closeInventory();
        assertSame(HandProgress.IDLE, actions.progress(player));
        assertEquals(skill.capacity() - 1, item.ammo);
    }

    @Test void rushShortensAnActionOnceAndCannotChangeItsDeadlineLater() {
        ready();
        item.ammo -= 1;
        access.rushing = true;
        assertTrue(actions.dropKey(player));
        access.rushing = false;
        int ticks = Math.round(skill.restoreTicks() * .7f);
        assertEquals(ticks, animations.getLast().cooldownTicks());
        actions.tick(99 + ticks);
        assertEquals(skill.capacity() - 1, item.ammo);
        actions.tick(100 + ticks);
        assertEquals(skill.capacity(), item.ammo);
    }

    @Test void delayedRefillUsesExactRecordsOnceAcrossMultipleCells() {
        ready();
        item.ammo -= 4;
        // Keep the first stack in a pocket, ahead of the second in the rig.
        ItemRecord second = bag.at(9);
        second.amount = 5;
        assertTrue(bag.accept(new ItemRecord(second.id, 1), 9));
        ItemRecord first = bag.at(5);
        assertTrue(actions.dropKey(player));
        assertEquals(HandView.RESTORE, held().get(DataComponents.DAMAGE));
        assertEquals(skill.restoreTicks(), animations.getLast().cooldownTicks());
        actions.tick(99 + skill.restoreTicks());
        assertTrue(actions.dropKey(player));
        assertTrue(actions.primary(player));
        assertEquals(0, access.casts);
        assertEquals(1, first.amount);
        assertEquals(5, second.amount);
        actions.tick(100 + skill.restoreTicks());
        actions.tick(100 + skill.restoreTicks());
        assertEquals(1, access.syncs);
        assertEquals(skill.capacity(), item.ammo);
        assertEquals(2, second.amount);
        assertNull(bag.at(5));
        assertEquals(HandView.IDLE, held().get(DataComponents.DAMAGE));
        actions.dropKey(player);
        actions.tick(300);
        assertEquals(2, second.amount);
    }

    @Test void previewKeepsThePreviousTypeAndDoesNotConsumeAnAlternative() {
        ready();
        var original = bag.at(9);
        original.amount = 7;
        var alternative = new ItemRecord("ammo_762_bp", 3);
        assertTrue(bag.accept(alternative, 9));
        assertEquals(alternative.id, bag.at(5).id);
        item.ammo = 0;
        assertEquals(7, ItemActions.readout(item, bag).reserve());
        assertEquals(7, original.amount);
        assertEquals(3, bag.at(5).amount);
        original.test = true;
        assertEquals(3, ItemActions.readout(item, bag).reserve());
        item.ammo = 1;
        assertEquals(0, ItemActions.readout(item, bag).reserve());
        item.ammo = 0;
        item.ammoType = null;
        assertEquals(3, ItemActions.readout(item, bag).reserve());
        assertTrue(actions.dropKey(player));
        actions.tick(300);
        assertEquals(3, item.ammo);
        assertEquals(alternative.id, item.ammoType);
        assertEquals(0, ItemActions.readout(item, bag).reserve());
        assertEquals(7, original.amount);
    }

    @Test void trialAndOrdinarySuppliesStaySeparate() {
        ready();
        item.ammo = 0;
        ItemRecord first = bag.at(9);
        first.test = true;
        int count = first.amount;
        actions.dropKey(player);
        actions.tick(200);
        assertEquals(0, item.ammo);
        assertEquals(count, first.amount);
        item.test = true;
        actions.dropKey(player);
        actions.tick(300);
        assertEquals(skill.capacity(), item.ammo);
        assertEquals(count - skill.capacity(), first.amount);
        assertTrue(item.isTest());
    }

    @Test void movingTheSourceOrSwitchingTheHeldItemCancelsPendingWork() {
        ready();
        item.ammo = 0;
        ItemRecord original = bag.at(9);
        int count = original.amount;
        actions.dropKey(player);
        assertTrue(bag.move(9, 11));
        actions.tick(250);
        assertEquals(0, item.ammo);
        assertEquals(count, original.amount);
        actions.dropKey(player);
        player.setHeldItemSlot((byte) 1);
        actions.tick(500);
        assertEquals(0, item.ammo);
        assertEquals(count, original.amount);
        assertEquals(HandView.DRAW, held().get(DataComponents.DAMAGE));
    }

    @Test void inactiveAndDownedPlayersCannotSpendAndMenusCancelFocus() {
        ready();
        float fov = player.getFieldViewModifier();
        actions.secondary(player);
        player.openInventory(new Inventory(InventoryType.CHEST_1_ROW, "物资"));
        actions.tick(101);
        assertEquals(fov, player.getFieldViewModifier());
        assertFalse(actions.primary(player));
        player.closeInventory();
        access.down = true;
        assertFalse(actions.dropKey(player));
        assertFalse(actions.secondary(player));
        access.down = false;
        access.active = false;
        assertFalse(actions.primary(player));
        assertEquals(0, access.casts);
        assertEquals(0, access.syncs);
    }

    @Test void switchingAwayAndBackBetweenTicksCancelsRefillWithoutSpending() {
        ready();
        item.ammo = 0;
        int before = bag.at(9).amount;
        assertTrue(actions.dropKey(player));
        assertEquals(HandView.RESTORE, held().get(DataComponents.DAMAGE));
        // Both slot events can arrive on the game thread after the original slot is visible again.
        player.setHeldItemSlot((byte) 1);
        player.setHeldItemSlot((byte) 0);
        actions.switched(player);
        actions.switched(player);
        assertEquals(new SetCooldownPacket("craftov:reload", 0), animations.getLast());
        actions.tick(101);
        assertEquals(HandView.DRAW, held().get(DataComponents.DAMAGE));
        actions.tick(300);
        assertEquals(0, item.ammo);
        assertEquals(before, bag.at(9).amount);
        assertEquals(0, access.syncs);
        assertTrue(actions.dropKey(player));
        actions.tick(500);
        assertEquals(skill.capacity(), item.ammo);
        assertEquals(before - skill.capacity(), bag.at(9).amount);
        assertEquals(1, access.syncs);
    }

    @Test void rapidSwitchRestoresViewAndDoesNotResumeFocus() {
        ready();
        float initial = player.getFieldViewModifier();
        actions.secondary(player);
        assertNotEquals(initial, player.getFieldViewModifier());
        player.setHeldItemSlot((byte) 1);
        actions.switched(player);
        assertEquals(initial, player.getFieldViewModifier());
        player.setHeldItemSlot((byte) 0);
        actions.switched(player);
        actions.tick(101);
        actions.tick(101 + skill.drawTicks());
        assertEquals(HandView.IDLE, held().get(DataComponents.DAMAGE));
        assertEquals(initial, player.getFieldViewModifier());
    }

    // With a shorter interval the draw animation alone could mask a lost deadline.
    private ItemRecord longCooldownSample() {
        return CATALOG.roll("test_weapons", "NORMAL", 0, new Random(281)).stream()
                .filter(record -> record.ammo != null && record.ammo >= 2)
                .filter(record -> RULES.skill(record.id).interval() > RULES.skill(record.id).drawTicks())
                .findFirst().orElseThrow();
    }

    @Test void rapidSwitchCannotShortenACooldownLongerThanTheDrawAnimation() {
        ItemRecord sample = longCooldownSample();
        assertTrue(bag.move(0, 18));
        assertTrue(bag.accept(sample, -1));
        access.sync(player);
        ItemRecord active = bag.at(0);
        ItemRules.Skill rule = RULES.skill(active.id);
        int initial = active.ammo;
        ready();
        assertTrue(actions.primary(player));
        assertEquals(1, access.casts);
        player.setHeldItemSlot((byte) 1);
        actions.switched(player);
        player.setHeldItemSlot((byte) 0);
        actions.switched(player);
        actions.tick(100);
        actions.tick(100 + rule.interval() - 1);
        assertEquals(HandView.IDLE, held().get(DataComponents.DAMAGE));
        assertTrue(actions.primary(player));
        assertEquals(1, access.casts);
        assertEquals(initial - 1, active.ammo);
        actions.tick(100 + rule.interval());
        assertTrue(actions.primary(player));
        assertEquals(2, access.casts);
        assertEquals(initial - 2, active.ammo);
    }

    @Test void cooldownDoesNotBlockADifferentInstanceOfTheSameItemType() {
        ItemRecord sample = longCooldownSample();
        ItemRecord twin = sample.copy();
        twin.uid = UUID.randomUUID().toString();
        assertTrue(bag.move(0, 18));
        assertTrue(bag.move(1, 19));
        assertTrue(bag.accept(sample, -1));
        assertTrue(bag.accept(twin, -1));
        access.sync(player);
        ready();
        actions.primary(player);
        assertEquals(1, access.casts);
        actions.switched(player);
        player.setHeldItemSlot((byte) 1);
        actions.tick(100);
        actions.tick(100 + RULES.skill(sample.id).drawTicks());
        actions.primary(player);
        assertEquals(2, access.casts);
        assertEquals(sample.ammo - 1, bag.at(0).ammo);
        assertEquals(twin.ammo - 1, bag.at(1).ammo);
    }

    @Test void unsupportedInputsPassThroughAndNeverConsumeMedicalSupplies() {
        ready();
        actions.secondary(player);
        player.setHeldItemSlot((byte) 4);
        ItemRecord other = bag.at(4);
        int amount = other.amount;
        assertFalse(actions.primary(player));
        assertFalse(actions.secondary(player));
        assertFalse(actions.dropKey(player));
        assertEquals(0.1f, player.getFieldViewModifier());
        assertEquals(amount, other.amount);
        assertEquals(0, access.casts);
        assertEquals(0, access.syncs);
    }

    @Test void losingControlOrDisconnectingDuringARefillNeverDebitsTheBag() {
        ready();
        item.ammo = 0;
        int stored = bag.at(9).amount;
        actions.dropKey(player);
        access.down = true;
        actions.tick(400);
        assertEquals(stored, bag.at(9).amount);
        access.down = false;
        actions.tick(401);
        actions.tick(500);
        actions.dropKey(player);
        actions.remove(id);
        actions.tick(700);
        assertEquals(stored, bag.at(9).amount);
        assertEquals(0, item.ammo);
        assertEquals(0, access.syncs);
    }

    @Test void syncRebuildsTheOverlayButCleanupRespectsANewerViewOwner() {
        ready();
        actions.secondary(player);
        access.sync(player);
        actions.tick(101);
        assertEquals(HandView.FOCUS, held().get(DataComponents.DAMAGE));
        player.setFieldViewModifier(0.15f);
        actions.remove(id);
        assertEquals(0.15f, player.getFieldViewModifier());
    }

    @Test void cleanupNeverResurrectsAnOldIconOrKeepsTheView() {
        ready();
        float fov = player.getFieldViewModifier();
        actions.secondary(player);
        ItemStack replacement = ItemStack.of(Material.APPLE);
        player.getInventory().setItemStack(0, replacement);
        actions.close();
        actions.close();
        assertEquals(fov, player.getFieldViewModifier());
        assertEquals(replacement, held());
        assertFalse(actions.primary(player));
        assertFalse(actions.secondary(player));
        assertFalse(actions.dropKey(player));
    }
}
