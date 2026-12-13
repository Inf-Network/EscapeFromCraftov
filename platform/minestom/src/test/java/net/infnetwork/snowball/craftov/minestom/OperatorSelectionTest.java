package net.infnetwork.snowball.craftov.minestom;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

final class OperatorSelectionTest {
    @Test void fallbackNeverGrantsAnUnlockOrReplacesUnknownData() {
        var p = new Profile();
        p.operator = "future";
        assertEquals(Operator.VANGUARD, Operator.chosen(p));
        p.unlockedOperators = Set.of("future", "recon");
        assertEquals(Operator.RECON, Operator.chosen(p));
        p.unlockedOperators = Set.of("future");
        assertNull(Operator.chosen(p));
        assertEquals("future", p.operator);
        assertNull(Operator.find("other"));
        assertEquals(Operator.MEDIC, Operator.find("白鸮"));
        assertTrue(new PanelLayout("operator").width() > 0);
    }

    @Test void originalPackMapsAllOperatorCardsAndSkillSounds() throws IOException {
        var file = Path.of("../../build/minestom/pack/craftov.zip");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isRegularFile(file));
        try (var pack = new ZipFile(file.toFile())) {
            var glyphs = new HashMap<String, String>();
            for (var entry : json(pack, "font/panel.json").getAsJsonArray("providers")) {
                var font = entry.getAsJsonObject();
                if (!font.has("file")) continue;
                glyphs.put(font.get("file").getAsString(), font.getAsJsonArray("chars").get(0).getAsString());
            }
            var sounds = json(pack, "sounds.json");
            try (var input = getClass().getResourceAsStream("/content/ui/operator.json")) {
                assertNotNull(input);
                var tiles = JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8))
                        .getAsJsonObject().getAsJsonObject("tiles");
                for (var op : Operator.values()) {
                    assertTrue(sounds.has(op.sound.substring("craftov:".length())));
                    for (String style : List.of("normal", "next", "dim")) {
                        String path = "font/panel/operator_" + op.id + "_" + style + ".png";
                        assertNotNull(pack.getEntry("assets/craftov/textures/" + path));
                        assertEquals(tiles.getAsJsonObject(op.id).get(style).getAsString(), glyphs.get("craftov:" + path));
                    }
                }
            }
        }
    }

    private static JsonObject json(ZipFile pack, String path) throws IOException {
        try (var input = pack.getInputStream(pack.getEntry("assets/craftov/" + path))) {
            return JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    @Test void selectionIsLobbyOnlyDurableAndReversibleOnFailure(@TempDir Path root) throws Exception {
        var accounts = new Accounts(root, 5000, new LootCatalog());
        var id = UUID.randomUUID();
        try {
            var p = accounts.load(id, "Example").join();
            accounts.attach(p);
            p.unlockedOperators = Set.of("future", "recon", "medic");
            p.operator = "future";
            assertThrows(CompletionException.class, () -> accounts.select(id, Operator.VANGUARD).join());
            p.activeRaid = "raid";
            assertThrows(CompletionException.class, () -> accounts.select(id, Operator.MEDIC).join());
            p.activeRaid = null;
            assertEquals("future", p.operator);
            accounts.select(id, Operator.RECON).join();
            var file = root.resolve("minestom-data/players/" + id + ".json");
            var bytes = Files.readAllBytes(file);
            var journal = Files.createFile(Path.of(file + ".unsaved"));
            assertThrows(CompletionException.class, () -> accounts.select(id, Operator.MEDIC).join());
            assertEquals("recon", p.operator);
            assertArrayEquals(bytes, Files.readAllBytes(file));
            Files.delete(journal);
            accounts.select(id, Operator.RECON).join();
            accounts.release(id);
            var reopened = accounts.load(id, "Example").join();
            assertEquals("recon", reopened.operator);
            assertEquals(p.unlockedOperators, reopened.unlockedOperators);
        } finally {
            accounts.shutdown();
        }
    }
}
