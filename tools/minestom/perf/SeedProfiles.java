import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.storage.ProfileStore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Prepare only a fresh benchmark directory, in a separate JVM before the measured host starts. */
public final class SeedProfiles {
    public static void main(String[] args) throws Exception {
        Path home = Path.of("").toRealPath();
        if (!home.getFileName().toString().startsWith("raid-") || Files.exists(home.resolve("minestom-data"))
                || (args.length != 1 && args.length != 2) || !args[0].matches("load[0-9a-f]{8}")) throw new IllegalArgumentException("Not a fresh run");
        int rounds = args.length == 2 ? Integer.parseInt(args[1]) : 3;
        if (rounds < 1 || rounds > 60) throw new IllegalArgumentException("Bad round count");
        var catalog = new LootCatalog();
        String item = "quantum_cpu";
        if (catalog.value(item) < 250_000) throw new IllegalStateException("Fixture no longer qualifies");
        try (var store = ProfileStore.open(home, 0)) {
            for (int i = 0; i < 8; i++) {
                String name = args[0] + i;
                UUID id = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
                store.load(id, name, p -> {
                    catalog.starter(p);
                    p.money = Math.max(1_000_000, rounds * 43_000);
                    if (p.loadout.putIfAbsent(5, new ItemRecord(item, 1)) != null) throw new IllegalStateException("Pocket occupied");
                    // A voluntary exit loses the loadout. Pick up each replacement via the real stash menu.
                    for (int j = 1; j < rounds; j++) p.stash.addFirst(new ItemRecord(item, 1));
                    new Cargo(catalog, p, false).saveLobby(p);
                }).join();
            }
        }
        System.out.println(catalog.value(item));
    }
}
