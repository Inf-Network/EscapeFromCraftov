package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class GameConfigTest {
    @TempDir Path root;
    private final Map<String, Object> defaults = ContentTables.CONFIG;

    private Map<String, Object> read(String yaml) throws IOException {
        return GameConfig.load(defaults, Files.writeString(root.resolve("game.yml"), yaml).toString());
    }

    @Test void noFileUsesTheUnchangedClasspathTableAndHostDefaults() throws Exception {
        assertSame(defaults, GameConfig.load(defaults, null));
        var local = Map.of("CRAFTOV_AUTH", "local");
        var merged = GameConfig.hostDefaults(local, defaults);
        var actual = Settings.read(merged);
        var old = Settings.read(local);
        assertEquals(old.squads(), actual.squads());
        assertEquals(old.waitSeconds(), actual.waitSeconds());
        assertEquals(old.reconnectSeconds(), actual.reconnectSeconds());
        assertEquals(old.ringRange(), actual.ringRange());
        assertEquals("5000", merged.get("CRAFTOV_VOID_MONEY"));
    }

    @ParameterizedTest @ValueSource(ints = {1, 8, 60})
    void rankGateDoesNotChangeExperienceTuning(int required) throws IOException {
        var rank = (Map<?, ?>) read("rank: {min-level: " + required + "}").get("rank");
        assertEquals(required, rank.get("min-level"));
        assertEquals(((Map<?, ?>) ContentTables.CONFIG.get("rank")).get("extract-xp"), rank.get("extract-xp"));
    }

    @Test void partialOverridesKeepSiblingsAndAreDeeplyImmutable() throws Exception {
        var config = read("""
                tutorial:
                  reward: 6543
                training: {cooldown-seconds: 0}
                range:
                  targets: {hp: 125}
                  moving-speeds: [1, 3.5, 5]
                events: {day-only-maps: []}
                starter: {money: 40000}
                """);
        var rules = new Guide(config);
        assertEquals(6543, rules.reward);
        assertTrue(rules.briefing && rules.enabled);
        assertEquals(0, rules.cooldown);
        assertEquals(200, rules.countdown);
        assertEquals(125, rules.hp);
        assertEquals(60, rules.downTicks);
        assertEquals(List.of(1.0, 3.5, 5.0), rules.speeds);
        var events = (Map<?, ?>) config.get("events");
        assertEquals(List.of(), events.get("day-only-maps"));
        assertSame(((Map<?, ?>) defaults.get("starter")).get("loadout"), ((Map<?, ?>) config.get("starter")).get("loadout"));
        assertSame(defaults.get("luck"), config.get("luck"));
        assertEquals(List.copyOf(defaults.keySet()), List.copyOf(config.keySet()));
        assertThrows(UnsupportedOperationException.class, () -> config.remove("range"));
        assertThrows(UnsupportedOperationException.class, () -> events.remove("night-chance"));
        assertThrows(UnsupportedOperationException.class, () -> ((List<?>) ((Map<?, ?>) config.get("range")).get("moving-speeds")).clear());
        assertEquals(20000, new Guide(defaults).reward);
        assertEquals(150000, ((Map<?, ?>) defaults.get("starter")).get("money"));
    }

    @Test void mergedPolicyAndGuideUseTheSameSnapshotEvenAfterTheFileChanges() throws Exception {
        var config = read("""
                insurance: {rate: 0, rarity-rate: {GOLD: 0.09}}
                tiers: {NORMAL: {entry-fee: 321}}
                tutorial: {reward: 6300}
                """);
        Files.delete(root.resolve("game.yml"));
        var insurance = (Map<?, ?>) config.get("insurance");
        assertEquals(0.0, insurance.get("rate"));
        assertEquals(Map.of("GOLD", .09, "RED", .16), insurance.get("rarity-rate"));
        assertEquals(30, insurance.get("return-minutes"));
        var p = new Profile(UUID.randomUUID(), "tester");
        var policy = new DeploymentPolicy(new LootCatalog(), config);
        assertEquals(321, policy.quote(p, "NORMAL").entry());
        assertEquals(32000, policy.quote(p, "CONFIDENTIAL").entry());
        var guide = new Guide(config);
        assertTrue(guide.advance(p, Guide.Step.values()));
        assertEquals(6300, p.money);
        assertFalse(guide.advance(p, Guide.Step.values()));
        assertEquals(6300, p.money);
    }

    @Test void explicitHostSettingsWinWithoutChangingTheInput() throws Exception {
        var config = read("""
                match: {wait-seconds: 17, max-squads: 3}
                raid: {reconnect-seconds: 42, void-compensation: {money: 0}}
                """);
        var env = Map.of("CRAFTOV_AUTH", "local", "CRAFTOV_WAIT_SECONDS", "5", "CRAFTOV_PORT", "26407");
        var merged = GameConfig.hostDefaults(env, config);
        var host = Settings.read(merged);
        assertEquals(3, host.squads());
        assertEquals(5, host.waitSeconds());
        assertEquals(42, host.reconnectSeconds());
        assertEquals(26407, host.port());
        assertEquals("0", merged.get("CRAFTOV_VOID_MONEY"));
        assertFalse(env.containsKey("CRAFTOV_RECONNECT_SECONDS"));
    }

    @ParameterizedTest @ValueSource(strings = {
            "", "# only comments", "{}", "[]", "42", "tutorial: null", "tutorial: {}", "tutorial: [reward]",
            "tutorial: {reward: 15, reward: 20}", "tutorial: {reward: 1}\ntutorial: {enabled: true}",
            "tutorial: {reward: &number 12}\ntraining: {cooldown-seconds: *number}", "tutorial: {<<: {reward: 2}}",
            "training: {enabled: true}\n---\ntraining: {enabled: false}", "tutorial: {reward: !!str 1}",
            "tutorial: {reward: '250'}", "tutorial: {reward: true}", "tutorial: {reward: -1}", "tutorial: {reward: 1.5}",
            "tutorial: {reward: 1.0}", "tutorial: {reward: 2147483648}", "tutorial: {reward: 012}",
            "tutorial: {enabled: yes}", "training: {enabled: 'false'}", "training: {cooldown-seconds: 107374183}",
            "training: {switch-countdown-seconds: 0}", "insurance: {rate: .NaN}", "insurance: {rate: .inf}",
            "insurance: {rate: 1.00000000000000000001}", "insurance: {rate: 1.0e+999}",
            "insurance: {rate: 1.01}", "insurance: {rate: -0.25}", "insurance: {rate: 1.0e-999}",
            "insurance: {rarity-rate: {GOLD: 2}}", "insurance: {rarity-rate: {BLUE: 0.1}}",
            "tiers: {NORMAL: {entry-fee: -2}}", "range: {moving-speeds: [1, 2]}", "range: {moving-speeds: [1, 2, '3']}",
            "hideout: {intel-income: [0, 1, 2, 3.5]}", "events: {day-only-maps: [null]}", "events: {night-chance: 2}",
            "market: {trade-price-min: 2.0}", "market: {virtual-max-rarity: OTHER}", "market: {sale-tax: 2}",
            "season: {id: ' '}", "season: {xp-per-tier: 0}", "stamina: {overload-kg: 10}",
            "match: {wait-seconds: 0}", "raid: {reconnect-seconds: 999}", "raid: {void-compensation: {money: -1}}",
            "security: {}", "CRAFTOV_AUTH: local", "items: {}", "starter: {stash: []}", "tiers: {NORMAL: {loot-shift: 0}}",
            "loot: {}", "luck: {}", "ai: {drop: {}}", "rank: {min-level: 0}", "rank: {min-level: 61}",
            "rank: {min-level: 3.5}", "rank: {extract-xp: 1}", "trader: {sell-multiplier: 0.7}",
            "tutorial: {rewardd: 1}", "training: {enabled: false, 5: no}", "tutorial: !bad {reward: 1}"
    }) void malformedOrUnsupportedOverridesFailClosed(String yaml) {
        var error = assertThrows(IllegalArgumentException.class, () -> read(yaml));
        assertTrue(error.getMessage().contains(GameConfig.ENV));
        assertTrue(error.getMessage().contains("game.yml"));
    }

    @ParameterizedTest @CsvSource({"0, 0", "0.5, 1.0", "1, 3", "1.0, 3.0"})
    void slideScanAcceptsZeroDefaultsAndExactLimits(String up, String drop) throws IOException {
        var config = read("slide: {step-up: " + up + ", max-drop: " + drop + "}");
        var slide = (Map<?, ?>) config.get("slide");
        assertEquals(Double.valueOf(up), slide.get("step-up"));
        assertEquals(Double.valueOf(drop), slide.get("max-drop"));
    }

    @ParameterizedTest @CsvSource({
            "step-up, -0.001", "step-up, 1.00000000000000001", "step-up, 2", "step-up, 1.0e+30",
            "max-drop, -0.001", "max-drop, 3.00000000000000001", "max-drop, 4", "max-drop, 2147483647"
    })
    void slideScanRejectsUnboundedOrRoundedValues(String field, String value) {
        var error = assertThrows(IllegalArgumentException.class, () -> read("slide: {" + field + ": " + value + "}"));
        assertTrue(error.getMessage().contains("slide." + field));
    }

    @ParameterizedTest @ValueSource(strings = {"0", "-1", "0.5", "2147483648"})
    void bountyStepRequiresAPositiveInteger(String step) {
        var error = assertThrows(IllegalArgumentException.class, () -> read("bounty: {step: " + step + "}"));
        assertTrue(error.getMessage().contains("bounty.step"));
    }

    @Test void minimumBountyStepDoesNotPreventDisablingTheChampionReward() throws IOException {
        var config = read("bounty: {step: 1, champion: 0, champion-min-value: 0}");
        assertEquals(Map.of("step", 1, "champion", 0, "champion-min-value", 0), config.get("bounty"));
    }

    @Test void aRejectedLateSectionDoesNotModifyAnyDefaults() {
        assertThrows(IllegalArgumentException.class, () -> read("tutorial: {reward: 123}\ninsurance: {rate: 1.5}"));
        assertEquals(20000, new Guide(defaults).reward);
        assertEquals(.08, ((Map<?, ?>) defaults.get("insurance")).get("rate"));
    }

    @Test void reportsFullKeyAndKeepsUnrelatedSourceTextOutOfParserDiagnostics() {
        var key = assertThrows(IllegalArgumentException.class, () -> read("tiers: {NORMAL: {entry-fees: 5}}"));
        assertTrue(key.getMessage().contains("tiers.NORMAL.entry-fees"));
        var syntax = assertThrows(IllegalArgumentException.class, () -> read("training: [fixture-text"));
        assertFalse(syntax.getMessage().contains("fixture-text"));
    }

    @Test void rejectInvalidPathsEncodingAndSize() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> GameConfig.load(defaults, "  "));
        for (var path : List.of(root, root.resolve("missing"), Files.write(root.resolve("bad"), new byte[]{(byte) 0xff}),
                Files.write(root.resolve("large"), new byte[1024 * 1024 + 1]),
                Files.createSymbolicLink(root.resolve("link"), Files.writeString(root.resolve("other"), "tutorial: {reward: 50}")))) {
            assertThrows(IllegalArgumentException.class, () -> GameConfig.load(defaults, path.toString()));
        }
    }
}
