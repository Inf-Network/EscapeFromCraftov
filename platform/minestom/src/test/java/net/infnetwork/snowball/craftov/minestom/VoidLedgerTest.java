package net.infnetwork.snowball.craftov.minestom;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.escort.Contracts;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.Crate;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.loot.SharedDeposit;
import net.infnetwork.snowball.craftov.minestom.trader.Letters;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.LedgerStore;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import net.minestom.server.coordinate.Pos;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

import static net.infnetwork.snowball.craftov.minestom.VoidLedgerTest.Role.*;
import static org.junit.jupiter.api.Assertions.*;

/** The same four profiles participate in an escort, a bounty and transfers in one raid. */
final class VoidLedgerTest {
    enum Role {
        CLIENT, GUARD, CARRIER, TARGET;
        final UUID id = UUID.nameUUIDFromBytes(("void-ledger-" + name()).getBytes(StandardCharsets.UTF_8));
    }

    enum Outcome {
        CLIENT_EXTRACTS(CLIENT, 25000), GUARD_PENDING(GUARD, 25000),
        CLIENT_LOST(GUARD, 7500), CLIENT_PENDING(CARRIER, 0);

        final Role collector;
        final long share;
        Outcome(Role collector, long share) { this.collector = collector; this.share = share; }
        boolean pending(Role role) { return role == GUARD || role == CLIENT && this == CLIENT_PENDING; }
        boolean lost(Role role) { return role == TARGET || role == CLIENT && this == CLIENT_LOST; }
    }

    private static final Pool POOL = new Pool("proving", "CONFIDENTIAL");
    private static final ExitLayout.Exit HOME = new ExitLayout.Exit("home", "出口", Pos.ZERO, 2,
            ExitLayout.Type.ALWAYS, 3, 0, 0, 0, "", 0, 1);
    private static final String RAID = "ledger";
    private static final long START = 300000, ENTRY = 32000, PREMIUM = 11640, COMPENSATION = 5000;
    private static final Gson JSON = new Gson();
    private static final LootCatalog ITEMS = new LootCatalog();
    private static final int HALTED = 86;

    private static Accounts open(ProfileStore store) {
        // Use the real prices and tiers. Make all eligible returns observable immediately.
        var policy = new DeploymentPolicy(ITEMS, Map.of("tiers", ContentTables.CONFIG.get("tiers"),
                "insurance", Map.of("loss-chance", 0, "return-minutes", 0)));
        return new Accounts(store, COMPENSATION, ITEMS, policy);
    }

    private static ItemRecord tagged(String id, Role role) {
        var item = ITEMS.create(id, 1);
        item.uid = role.id + "-" + id;
        return item;
    }

    private static Profile seed(Accounts accounts, Role role) {
        var p = accounts.load(role.id, role.name()).join();
        p.money = START;
        p.level = 8;
        p.tutorialDone = true;
        p.autoInsure = true;
        p.rankPoints = role == TARGET ? 5000 : 0;
        p.loadout.clear();
        p.loadout.put(7, ITEMS.create("tape", 5));
        p.loadout.put(Cargo.HEAD, tagged("helmet_5", role));
        p.loadout.put(Cargo.PACK, tagged("pack_1", role));
        p.secure.add(ITEMS.create("battery", 1));
        p.stash = new ArrayList<>(List.of(ITEMS.create("copper_coil", 2)));
        if (role == GUARD) {
            // Voiding this raid must not cancel another instance of the same item.
            var older = ITEMS.create("helmet_5", 1);
            older.uid = "older-claim";
            p.claims.add(new Profile.Claim(older, Long.MAX_VALUE));
        }
        TestContracts.prepare(p);
        accounts.attach(p);
        accounts.save(role.id, accounts.cargo(role.id, false)).join();
        return p;
    }

    private static int slotOf(Cargo bag, String id) {
        for (int slot = 0; slot < Cargo.PACK; slot++) {
            if (bag.at(slot) != null && id.equals(bag.at(slot).id)) return slot;
        }
        return fail("Missing carry item " + id);
    }

    private static void give(Cargo from, Cargo to, String id, int count) {
        var rolled = new Crate(() -> List.of(ITEMS.create(id, count)));
        var random = new Random(10);
        assertTrue(rolled.view(null, "crate", 0, random, 0).transfer(0, item -> from.accept(item, -1)));
        var crate = new Crate(List::of);
        crate.view(null, "crate", 0, random, 0);
        var box = new SharedDeposit(crate, 5);
        var cells = box.snapshot(from);
        assertFalse(crate.deposit(cells, from, 7));
        assertFalse(crate.deposit(cells, from, Cargo.HEAD));
        int slot = slotOf(from, id);
        assertTrue(crate.deposit(cells, from, slot));
        assertFalse(crate.deposit(cells, from, slot));
        assertTrue(box.natural(crate.search()).isEmpty());
        var view = crate.view(null, "crate", 0, random, 1);
        assertTrue(view.transfer(0, item -> to.accept(item, -1)));
        assertFalse(view.transfer(0, item -> fail("stale pickup")));
    }

    private static void play(Path root, Outcome outcome, @Nullable IntConsumer interrupt) throws Exception {
        var armed = new AtomicBoolean();
        var store = LedgerStore.open(root, COMPENSATION, step -> {
            if (armed.get() && interrupt != null) interrupt.accept(step);
        });
        var accounts = open(store);
        try {
            var players = new EnumMap<Role, Profile>(Role.class);
            for (var role : Role.values()) players.put(role, seed(accounts, role));
            Files.writeString(root.resolve("before.json"), JSON.toJson(players));
            assertNull(accounts.placeBounty(CLIENT.id, TARGET.id).join());
            accounts.escrow(new Contracts.Edit(CLIENT.id, CLIENT.name(), 50000, null)).join();
            var jobs = accounts.contracts();
            for (var guard : List.of(GUARD, CARRIER)) {
                assertNull(jobs.accept(guard.id, jobs.current(CLIENT.id).id(), (owner, member) -> null));
            }
            jobs.lock(RAID, List.of(CLIENT.id, GUARD.id, CARRIER.id));
            var bags = new EnumMap<Role, Cargo>(Role.class);
            for (var role : Role.values()) {
                var bag = accounts.cargo(role.id, true);
                bags.put(role, bag);
                accounts.begin(role.id, RAID, POOL, bag, role == TARGET ? 2 : 1).join();
                var deployment = players.get(role).deployment;
                assertEquals(ENTRY, deployment.entryFee);
                assertEquals(PREMIUM, deployment.premium);
                jobs.arrived(role.id, RAID);
            }
            var guard = bags.get(GUARD);
            var carrier = bags.get(CARRIER);
            give(guard, carrier, "gold_bar", 2);
            give(carrier, guard, "screws", 3);
            assertTrue(guard.move(7, 6));
            assertTrue(guard.unprotect(0));
            assertTrue(guard.protect(slotOf(guard, "screws")));
            assertEquals("screws", guard.secure().getFirst().id);
            accounts.score(GUARD.id, "searches");
            assertEquals(1, players.get(GUARD).stat("searches"));
            store.save(players.get(GUARD)).join();

            var mark = accounts.mark(TARGET.id, false, true, accounts.quote(TARGET.id, POOL.tier()).gear());
            assertEquals(30000, mark.total());
            Files.writeString(root.resolve("day"), Long.toString(mark.day()));
            var receipt = new Accounts.Receipt();
            accounts.settle(TARGET.id, RAID, null, false, false, bags.get(TARGET), null,
                    accounts.personal(TARGET.id, RAID, POOL, false, 0), 0, 100, receipt).join();
            assertEquals(2, players.get(TARGET).claims.size());
            var collector = outcome.collector;
            assertEquals(30000, accounts.collect(collector.id, RAID, mark));
            assertEquals(0, accounts.collect(collector.id, RAID, mark));
            assertEquals(30000, players.get(collector).deployment.earned);
            // Persist the provisional bounty too, so a crash must actually undo earned income.
            store.save(players.get(collector)).join();
            var helmet = receipt.remains.stream().filter(i -> i.id.equals("helmet_5")).findFirst().orElseThrow();
            assertTrue(bags.get(collector).accept(helmet, -1));
            accounts.settle(CARRIER.id, RAID, HOME, false, false, carrier).join();
            // The later placement belongs to the target even if the reserved bounty is consumed.
            assertNull(accounts.placeBounty(CARRIER.id, TARGET.id).join());
            accounts.release(CARRIER.id);
            assertEquals(RAID, players.get(GUARD).activeRaid);
            assertNull(players.get(CARRIER).activeRaid);
            assertNull(players.get(TARGET).activeRaid);
            if (outcome != Outcome.CLIENT_PENDING) {
                armed.set(true);
                var result = accounts.settle(CLIENT.id, RAID, outcome == Outcome.CLIENT_LOST ? null : HOME,
                        false, false, bags.get(CLIENT));
                // A clean stop must wait for the cross-profile save even before its callback.
                if (interrupt == null) accounts.shutdown();
                result.join();
            }
            if (interrupt != null) interrupt.accept(AFTER_WRITE);
        } finally {
            accounts.shutdown();
        }
    }

    private static final int AFTER_WRITE = -1;

    @ParameterizedTest @EnumSource(Outcome.class)
    void normalShutdown(Outcome outcome, @TempDir Path root) throws Exception {
        play(root, outcome, null);
        verifyRestarts(root, outcome);
    }

    @ParameterizedTest @EnumSource(Outcome.class)
    void abruptStop(Outcome outcome, @TempDir Path root) throws Exception {
        interrupt(root, outcome, AFTER_WRITE);
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2, 3, 4})
    void interruptCombinedCommit(int step, @TempDir Path root) throws Exception {
        interrupt(root, Outcome.CLIENT_EXTRACTS, step);
    }

    private static void interrupt(Path root, Outcome outcome, int step) throws Exception {
        var log = root.resolve("worker.log");
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.awt.headless=true", "-cp", classpath(), Worker.class.getName(),
                outcome.name(), Integer.toString(step)).directory(root.toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(child.waitFor(30, TimeUnit.SECONDS), "worker timed out");
            assertEquals(HALTED, child.exitValue(), Files.readString(log));
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor();
        }
        var instance = root.resolve("instance");
        assertEquals(step >= 0, Files.exists(instance.resolve("minestom-data/market.pending")));
        verifyRestarts(instance, outcome);
    }

    // Gradle isolates test classes and resources in the worker's application class loader.
    private static String classpath() throws Exception {
        if (!(VoidLedgerTest.class.getClassLoader() instanceof URLClassLoader loader)) return System.getProperty("java.class.path");
        var entries = new ArrayList<String>();
        for (var url : loader.getURLs()) entries.add(Path.of(url.toURI()).toString());
        return String.join(File.pathSeparator, entries);
    }

    /** Only the disposable JVM may halt. Never run shutdown hooks at a journal checkpoint. */
    static final class Worker {
        public static void main(String[] args) throws Exception {
            int cut = Integer.parseInt(args[1]);
            play(Files.createDirectory(Path.of("instance")), Outcome.valueOf(args[0]), step -> {
                if (step == cut) Runtime.getRuntime().halt(HALTED);
            });
        }
    }

    private static void verifyRestarts(Path root, Outcome outcome) throws Exception {
        var before = JsonParser.parseString(Files.readString(root.resolve("before.json"))).getAsJsonObject();
        long day = Long.parseLong(Files.readString(root.resolve("day")));
        var snapshots = new EnumMap<Role, JsonElement>(Role.class);
        boolean collected = !outcome.pending(outcome.collector);
        // Recover first, claim on the next boot, then reopen and try the same letter again.
        for (int boot = 1; boot <= 3; boot++) {
            var accounts = open(ProfileStore.open(root, COMPENSATION));
            try {
                assertFalse(Files.exists(root.resolve("minestom-data/market.pending")));
                assertTrue(accounts.contracts().listings().isEmpty());
                long total = 0;
                int settled = 0;
                var order = List.of(GUARD, CLIENT, CARRIER, TARGET);
                for (var role : boot == 1 ? order : order.reversed()) {
                    String label = outcome + " boot " + boot + " " + role;
                    var p = accounts.load(role.id, role.name()).join();
                    accounts.attach(p);
                    assertNull(p.activeRaid, label);
                    assertNull(p.deployment, label);
                    assertNull(p.luck.deployed, label);
                    assertEquals(0, p.escortEscrow, label);
                    long income = role == GUARD || role == CARRIER ? outcome.share : 0;
                    assertEquals(income, p.stat("escort_income"), label);
                    long balance = START + income;
                    if (role == CLIENT) balance -= 10000 + 2 * outcome.share;
                    if (role == CARRIER) balance -= 10000;
                    if (role == outcome.collector && collected) balance += 30000;
                    if (boot == 3 && outcome.pending(role)) balance += COMPENSATION;
                    if (!outcome.pending(role)) {
                        balance -= ENTRY + PREMIUM;
                        settled++;
                    }
                    assertEquals(balance, p.money, label);
                    assertEquals(role == TARGET ? (collected ? 10000 : 20000) : 0, p.bounty, label);
                    assertEquals(role == TARGET && collected ? day : -1, p.houseBountyDay, label);
                    total += p.money + p.bounty;
                    var start = before.getAsJsonObject(role.name());
                    verifyResult(role, p, start, outcome, boot, label);
                    verifyItems(accounts, role, p, start, outcome, boot, label);
                    if (boot > 1) assertEquals(snapshots.get(role), JSON.toJsonTree(p), label);
                    if (boot >= 2 && outcome.pending(role)) checkLetter(accounts, p, boot, label);
                    snapshots.put(role, JSON.toJsonTree(p));
                }
                long paid = boot == 3 ? (4 - settled) * COMPENSATION : 0;
                assertEquals(4 * START + (collected ? 20000 : 0) + paid - settled * (ENTRY + PREMIUM), total);
            } finally {
                accounts.shutdown();
            }
        }
    }

    private static void verifyResult(Role role, Profile p, JsonObject start, Outcome outcome, int boot, String label) {
        assertEquals(start.get("stash"), JSON.toJsonTree(p.stash), label);
        assertEquals(start.get("secure"), JSON.toJsonTree(p.secure), label);
        if (outcome.pending(role)) {
            assertEquals(start.get("loadout"), JSON.toJsonTree(p.loadout), label);
            assertEquals(1, p.mail.size(), label);
            var letter = p.mail.getFirst();
            assertEquals("服务器维护补偿", letter.title, label);
            assertEquals(COMPENSATION, letter.money, label);
            assertEquals(boot == 3, letter.claimed, label);
            assertFalse(letter.id.isBlank(), label);
            assertTrue(p.reports.isEmpty(), label);
            assertEquals(0, p.stat("raids"), label);
            assertEquals(0, p.stat("searches"), label);
            assertEquals(start.get("tasks"), JSON.toJsonTree(p.tasks), label);
        } else {
            assertTrue(p.mail.isEmpty(), label);
            assertEquals(1, p.reports.size(), label);
            assertEquals(1, p.stat("raids"), label);
            assertEquals(outcome.lost(role) ? 1 : 0, p.stat("deaths"), label);
            assertEquals(outcome.lost(role) ? 0 : 1, p.stat("extracts"), label);
        }
    }

    private static void verifyItems(Accounts accounts, Role role, Profile p, JsonObject start, Outcome outcome,
                                    int boot, String label) {
        var expected = new ArrayList<String>();
        if (outcome.lost(role)) {
            expected.add(tagged("pack_1", role).uid);
            if (role != TARGET || outcome.pending(outcome.collector)) expected.add(tagged("helmet_5", role).uid);
        }
        var lobby = accounts.cargo(role.id, false);
        assertEquals(boot == 1 ? expected.size() : 0, accounts.deliver(role.id, lobby), label);
        assertEquals(0, accounts.deliver(role.id, lobby), label);
        assertEquals(start.get("claims"), JSON.toJsonTree(p.claims), label);
        assertEquals(expected.stream().sorted().toList(), p.mailbox.stream().map(i -> i.uid).sorted().toList(), label);
        if (boot == 1 && !expected.isEmpty()) accounts.save(role.id, lobby).join();
        var inventory = new ArrayList<>(p.loadout.values());
        inventory.addAll(p.secure);
        inventory.addAll(p.stash);
        inventory.addAll(p.mailbox);
        for (var item : inventory) {
            assertNull(item.insured, label);
            assertNull(item.insuredAs, label);
            if (item.uid != null) assertEquals(1, item.amount, label);
        }
        assertEquals(role == CARRIER ? 2 : 0, units(inventory, "gold_bar"), label);
        assertEquals(0, units(inventory, "screws"), label);
        assertEquals(outcome.lost(role) ? 0 : 5, units(inventory, "tape"), label);
        if (!outcome.lost(role)) {
            expected.add(tagged("pack_1", role).uid);
            expected.add(tagged("helmet_5", role).uid);
        }
        if (role == outcome.collector && !outcome.pending(role)) expected.add(tagged("helmet_5", TARGET).uid);
        var actual = inventory.stream().filter(i -> i.uid != null).map(i -> i.uid).sorted().toList();
        assertEquals(expected.stream().sorted().toList(), actual, label);
    }

    private static void checkLetter(Accounts accounts, Profile p, int boot, String label) {
        var letters = new Letters(ITEMS);
        String id = p.mail.getFirst().id;
        if (boot == 2) {
            long balance = p.money;
            var claim = new Trade(p, draft -> letters.open(draft, id, false));
            assertTrue(claim.result().changed(), label);
            accounts.trade(p.uuid, claim).join();
            assertEquals(balance + COMPENSATION, p.money, label);
        }
        assertFalse(letters.open(p, id, false).changed(), label);
        assertFalse(letters.claimAll(p).changed(), label);
    }

    private static int units(List<ItemRecord> inventory, String id) {
        return inventory.stream().filter(item -> item.id.equals(id)).mapToInt(item -> item.amount).sum();
    }
}
