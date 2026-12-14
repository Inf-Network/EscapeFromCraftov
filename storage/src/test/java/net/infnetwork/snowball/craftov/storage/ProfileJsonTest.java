package net.infnetwork.snowball.craftov.storage;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class ProfileJsonTest {
    private final UUID uuid = UUID.randomUUID();

    @Test
    void opaqueFieldsFollowTheirRecordsAcrossMovesCopiesAndDeletions() throws Exception {
        String json = """
                {"uuid":"%s", "level":3, "newData":{"count":9223372036854775808, "nested":[null, {"x":null}]},
                 "stash":[{"id":"a","future":123},{"id":"b","contents":[{"id":"c","opaque":null}]}],
                 "mail":[{"title":"test","future":"unread"}], "tasks":[{"kind":"EXTRACT","weekly":true}],
                 "loadout":{"7":{"id":"bag", "opaque":false}}, "activeRaid":"old"}
                """.formatted(uuid);
        Profile profile = ProfileJson.read(uuid, json);
        profile.level++;
        profile.leaveRaid();
        profile.stash.removeFirst();
        profile.loadout.put(7, profile.stash.removeFirst().copy());
        profile.tasks.set(0, profile.tasks.getFirst().copy());
        JsonObject saved = JsonParser.parseString(ProfileJson.write(profile)).getAsJsonObject();
        assertEquals(4, saved.get("level").getAsInt());
        assertFalse(saved.has("activeRaid"));
        assertEquals(JsonParser.parseString(json).getAsJsonObject().get("newData"), saved.get("newData"));
        assertEquals("9223372036854775808", saved.getAsJsonObject("newData").get("count").getAsString());
        JsonObject bag = saved.getAsJsonObject("loadout").getAsJsonObject("7");
        assertFalse(bag.has("future"));
        assertFalse(bag.has("opaque"));
        assertTrue(bag.getAsJsonArray("contents").get(0).getAsJsonObject().get("opaque").isJsonNull());
        assertTrue(saved.getAsJsonArray("tasks").get(0).getAsJsonObject().get("weekly").getAsBoolean());
        assertEquals("unread", saved.getAsJsonArray("mail").get(0).getAsJsonObject().get("future").getAsString());
        assertFalse(new Gson().toJson(profile).contains("extraJson"));
    }

    @Test
    void oneTreeKeepsSiblingExtensionsAndKnownNullInitializersSeparate() throws IOException {
        var p = ProfileJson.read(uuid, """
                {"uuid":"%s","level":null,"future":null,"stash":[
                  {"extraJson":{"x":null},"contents":[null,{"future":[null,18446744073709551619],
                  "id":"inside","amount":null}],"id":"a","future":1.2300e+41},
                  {"id":"b","future":false,"amount":3}],
                  "mail":[{"title":null,"items":null,"opaque":null}],
                  "loadout":{"08":{"id":"bag","insuredAs":{"id":"old","future":"x"}}},
                  "deployment":{"raid":"r","loadout":null,"entryFee":9,"future":{"keep":true}}}
                """.formatted(uuid));
        assertEquals(1, p.level);
        assertEquals("{\"future\":null}", p.extraJson);
        assertEquals("{\"extraJson\":{\"x\":null},\"future\":1.2300e+41}", p.stash.get(0).extraJson);
        assertNull(p.stash.get(0).contents.get(0));
        var inner = p.stash.get(0).contents.get(1);
        assertEquals("inside", inner.id);
        assertEquals(1, inner.amount);
        assertEquals("{\"future\":[null,18446744073709551619]}", inner.extraJson);
        assertEquals("{\"future\":false}", p.stash.get(1).extraJson);
        assertEquals(3, p.stash.get(1).amount);
        assertEquals("", p.mail.getFirst().title);
        assertTrue(p.mail.getFirst().items.isEmpty());
        assertEquals("{\"opaque\":null}", p.mail.getFirst().extraJson);
        assertEquals("{\"future\":\"x\"}", p.loadout.get(8).insuredAs.extraJson);
        assertTrue(p.deployment.loadout.isEmpty());
        assertEquals(9, p.deployment.entryFee);
        assertEquals("{\"future\":{\"keep\":true}}", p.deployment.extraJson);
        var json = ProfileJson.write(p);
        assertEquals(json, ProfileJson.write(ProfileJson.read(uuid, json)));
    }

    @Test
    void nestedBadShapesAndDecodedDuplicatesStillFailTheWholeDocument() {
        for (String invalid : new String[]{"\"mail\":[1]", "\"stash\":[{\"contents\":[[]]}]",
                "\"deployment\":false", "\"mail\":[{\"items\":[{\"amount\":1e2}]}]",
                "\"stash\":[{\"contents\":[{\"opaque\":{\"k\":null,\"\\u006b\":2}}]}]",
                "\"deployment\":{\"loadout\":{\"1\":{},\"01\":null}}",
                "\"luck\":{\"raids\":[{\"pending\":{\"returns\":{\"k\":9223372036854775808}}}]}"}) {
            assertThrows(IOException.class,
                    () -> ProfileJson.read(uuid, "{\"uuid\":\"" + uuid + "\"," + invalid + "}"), invalid);
        }
    }

    @Test
    void oldPaperDefaultsAndPlainGsonStillWork() throws Exception {
        Profile p = ProfileJson.read(uuid, "{\"uuid\":\"" + uuid + "\",\"loadout\":null,\"luck\":null}");
        assertNotNull(p.luck.pity);
        assertEquals(1, p.level);
        p.loadout.put(4, new ItemRecord("bag", 1));
        assertEquals(new Gson().toJsonTree(p), JsonParser.parseString(ProfileJson.write(p)));
    }

    @Test
    void refusesBrokenJsonAndForeignProfiles() {
        for (String invalid : new String[]{"", "null", "{}", "[]", "{", "{\"uuid\":\"bad\"}",
                "{\"uuid\":\"" + UUID.randomUUID() + "\"}", "{\"uuid\":\"" + uuid + "\"} trailing"}) {
            assertThrows(IOException.class, () -> ProfileJson.read(uuid, invalid), invalid);
        }
    }

    @Test
    void exactIntegerRangesAlsoApplyInsideCollectionsAndRecords() throws IOException {
        String start = "{\"uuid\":\"" + uuid + "\",";
        for (String invalid : new String[]{"\"money\":123.75", "\"money\":18446744073709551617",
                "\"points\":-9223372036854775809", "\"level\":2147483648", "\"level\":-2147483649",
                "\"stats\":{\"raids\":2.5}", "\"luck\":{\"pity\":{\"gold\":4294967297}}",
                "\"stash\":[{\"id\":\"bag\",\"contents\":[{\"id\":\"x\",\"amount\":1.5}]}]",
                "\"deployment\":{\"raid\":\"r\",\"entryFee\":5.2}", "\"rankPoints\":[1]"}) {
            assertThrows(IOException.class, () -> ProfileJson.read(uuid, start + invalid + "}"), invalid);
        }
        Profile p = ProfileJson.read(uuid, start + """
                "money":9223372036854775807, "stats":{"net":-9223372036854775808},
                "level":2147483647, "rankPoints":-2147483648, "fovEffects":0.75,
                "loadout":{"7":{"id":"x","amount":3}}, "future":{"n":18446744073709551617}}
                """);
        assertEquals(Long.MAX_VALUE, p.money);
        assertEquals(Long.MIN_VALUE, p.stat("net"));
        assertEquals(Integer.MAX_VALUE, p.level);
        assertEquals(Integer.MIN_VALUE, p.rankPoints);
        assertEquals(0.75, p.fovEffects);
        assertEquals(3, p.loadout.get(7).amount);
        assertTrue(ProfileJson.write(p).contains("18446744073709551617"));
    }

    @Test
    void duplicateNamesAreRejectedBeforeAnyTreeCanCollapseThem() {
        String start = "{\"uuid\":\"" + uuid + "\",";
        for (String invalid : new String[]{"\"money\":1,\"money\":2", "\"money\":null,\"mon\\u0065y\":2",
                "\"loadout\":{\"7\":{\"id\":\"a\"},\"7\":{\"id\":\"b\"}}",
                "\"loadout\":{\"7\":{\"id\":\"a\"},\"07\":{\"id\":\"b\"}}",
                "\"stash\":[{\"id\":\"a\",\"id\":\"b\"}]", "\"future\":[{\"x\":null,\"x\":1}]"}) {
            assertThrows(IOException.class, () -> ProfileJson.read(uuid, start + invalid + "}"), invalid);
        }
    }

    @Test
    void oldPaperRecordsAreNormalizedBeforeRecoveryAndOnlyMigratedOnce() throws IOException {
        Profile p = ProfileJson.read(uuid, """
                {"uuid":"%s","activeRaid":"r","claims":[null,{}, {"item":null}, {"item":{"id":"old"}}],
                 "mail":[null,{"title":null,"items":null,"extra":42}],"knives":[null,"tool"],
                 "knifeSkins":{"bad":null,"tool":"blue"},"unlockedOperators":[],
                 "tutorialStep":2,"tutorialDone":true,"stats":{"extracts":1}}
                """.formatted(uuid));
        assertEquals(1, p.claims.size());
        assertEquals("old", p.claims.getFirst().item.id);
        assertEquals(1, p.mail.size());
        assertEquals("", p.mail.getFirst().title);
        assertTrue(p.mail.getFirst().items.isEmpty());
        assertEquals(new Profile().unlockedOperators, p.unlockedOperators);
        assertEquals(1, p.knives.size());
        assertEquals(1, p.knifeSkins.size());
        assertEquals(0, p.tutorialStep);
        assertEquals(27, p.tutorialMask);
        assertFalse(p.tutorialDone);
        assertTrue(RaidRecovery.voidRaid(p, 100));
        p.tutorialDone = true;
        Profile again = ProfileJson.read(uuid, ProfileJson.write(p));
        assertTrue(again.tutorialDone);
        assertEquals(27, again.tutorialMask);
        assertEquals("{\"extra\":42}", again.mail.getFirst().extraJson);
        assertFalse(RaidRecovery.voidRaid(again, 100));
    }
}
