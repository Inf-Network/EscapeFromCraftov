package net.infnetwork.snowball.craftov.storage;

import com.sun.management.ThreadMXBean;
import net.infnetwork.snowball.craftov.core.luck.LuckRules;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Synthetic profiles only. The shell driver compares identical workloads in separate JVMs. */
public final class ProfileAllocation {
    private static final ThreadMXBean MEMORY = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static final UUID CLIENT = new UUID(1, 1), GUARD = new UUID(1, 2);
    private static final String EXTRA = "{\"future\":[null,{\"n\":92233720368547758081,\"x\":null}]}";
    private static final int PASSES = 5;
    private static volatile Profile sink;

    private static Profile fixture(UUID id, int count, boolean extended) {
        Profile p = new Profile(id, "synthetic");
        p.money = 1_000_000;
        p.loadout.put(7, new ItemRecord("tape", 2));
        p.secure.add(new ItemRecord("battery", 1));
        if (extended) p.extraJson = EXTRA;
        for (int i = 0; i < count; i++) {
            ItemRecord item = new ItemRecord("screws", 3);
            if (extended && i % 4 == 0) {
                item = new ItemRecord("bag", 1);
                item.uid = id + "-" + i;
                var child = new ItemRecord("tape", 2);
                child.extraJson = EXTRA;
                item.contents = List.of(child);
                item.extraJson = EXTRA;
            }
            p.stash.add(item);
        }
        return p;
    }

    private static void record(String name, int pass, int ops, long bytes, int checkpoints, MessageDigest digest) {
        if (bytes <= 0) throw new AssertionError("Allocation counter unavailable");
        System.out.printf("%s,%d,%d,%d,%d,%s%n", name, pass, ops, bytes, checkpoints,
                HexFormat.of().formatHex(digest.digest()));
    }

    private static void read(String name, int count, boolean extended, int ops) throws Exception {
        String input = ProfileJson.write(fixture(CLIENT, count, extended));
        for (int i = 0; i < ops; i++) sink = ProfileJson.read(CLIENT, input);
        for (int pass = 1; pass <= PASSES; pass++) {
            var digest = MessageDigest.getInstance("SHA-256");
            long start = MEMORY.getCurrentThreadAllocatedBytes();
            for (int i = 0; i < ops; i++) sink = ProfileJson.read(CLIENT, input);
            long bytes = MEMORY.getCurrentThreadAllocatedBytes() - start;
            String output = ProfileJson.write(sink);
            if (!output.equals(input)) throw new AssertionError("Changed profile " + name);
            digest.update(output.getBytes(StandardCharsets.UTF_8));
            record(name, pass, ops, bytes, 0, digest);
        }
    }

    private static void settle() throws Exception {
        Path root = Files.createTempDirectory(Path.of("."), "synthetic-");
        var rules = new LuckRules(Map.of());
        var payment = new EscortPayment(CLIENT, 100, Map.of(GUARD, 100L));
        int[] checkpoints = {0};
        long[] worker = {0};
        int ops = 8;
        try (var store = new ProfileStore(root, 0, step -> {
            if (step != checkpoints[0]++ % 3) throw new AssertionError("Journal write order");
        })) {
            var client = store.load(CLIENT, "synthetic", p -> {
                worker[0] = Thread.currentThread().threadId();
                p.money = 1_000_000;
                p.stash = fixture(CLIENT, 64, true).stash;
            }).join();
            var guard = store.load(GUARD, "synthetic", p -> p.stash = fixture(GUARD, 64, false).stash).join();
            Path data = root.resolve("minestom-data");
            for (int pass = -1; pass <= PASSES; pass++) {
                var digest = MessageDigest.getInstance("SHA-256");
                long bytes = 0;
                checkpoints[0] = 0;
                for (int i = 0; i < ops; i++) {
                    String raid = "synthetic-" + pass + "-" + i;
                    client.money -= payment.held();
                    client.escortEscrow = payment.held();
                    RaidRecovery.begin(client, raid, "test", "NORMAL", false, 1000, 200);
                    client.deployment.time = 12345;
                    store.save(client).join();
                    client.leaveRaid();
                    client.luck.deployed = null;
                    payment.release(client);
                    long start = MEMORY.getCurrentThreadAllocatedBytes() + MEMORY.getThreadAllocatedBytes(worker[0]);
                    store.settle(client, raid, Map.of(), Map.of(), Map.of(), rules, store, Map.of(), payment).join();
                    bytes += MEMORY.getCurrentThreadAllocatedBytes() + MEMORY.getThreadAllocatedBytes(worker[0]) - start;
                    if (checkpoints[0] != 3 * (i + 1) || Files.exists(data.resolve("market.pending"))) {
                        throw new AssertionError("Incomplete transaction");
                    }
                    for (Profile player : List.of(client, guard)) {
                        byte[] raw = Files.readAllBytes(data.resolve("players/" + player.uuid + ".json"));
                        if (!ProfileJson.write(player).equals(new String(raw, StandardCharsets.UTF_8))) {
                            throw new AssertionError("Disk and live profile differ");
                        }
                        digest.update(raw);
                    }
                }
                if (pass > 0) record("settle-two", pass, ops, bytes, checkpoints[0], digest);
            }
        }
    }

    // Compare emitted bytes or checked rejection for every case, outside the measured JVMs.
    private static void corpus() {
        String start = "{\"uuid\":\"" + CLIENT + "\",";
        for (String field : List.of("money", "level", "stats", "loadout", "stash", "luck", "mail", "deployment",
                "future", "stashItem", "mailItem", "nestedAmount", "nestedFuture", "nestedMap")) {
            for (String value : List.of("null", "0", "-1", "1e2", "1.000", "true", "\"03\"", "[]", "{}",
                    "[null]", "[{}]", "9223372036854775807", "9223372036854775808", "-9223372036854775809",
                    "2147483648", "{\"1\":null,\"01\":{}}", "{\"1\":{},\"01\":null}", "{\"a\":0,\"\\u0061\":1}",
                    "{\"future\":[null,1.200e+30]}", "{\"id\":\"a\",\"amount\":null}", "{\"id\":\"c\",\"contents\":[null,{}]}")) {
                String body = switch (field) {
                    case "stashItem" -> "\"stash\":[" + value + "]";
                    case "mailItem" -> "\"mail\":[{\"items\":[" + value + "]}]";
                    case "nestedAmount" -> "\"secure\":[{\"contents\":[{\"amount\":" + value + "}]}]";
                    case "nestedFuture" -> "\"loadout\":{\"7\":{\"future\":" + value + "}}";
                    case "nestedMap" -> "\"deployment\":{\"loadout\":" + value + "}";
                    default -> "\"" + field + "\":" + value;
                };
                try {
                    System.out.println(ProfileJson.write(ProfileJson.read(CLIENT, start + body + "}")));
                } catch (IOException rejected) {
                    System.out.println("rejected");
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("corpus")) {
            corpus();
            return;
        }
        if (!MEMORY.isThreadAllocatedMemoryEnabled()) throw new IllegalStateException("No allocation counters");
        read("read-small", 0, false, 500);
        read("read-stash", 128, false, 160);
        read("read-extended", 128, true, 120);
        settle();
    }
}
