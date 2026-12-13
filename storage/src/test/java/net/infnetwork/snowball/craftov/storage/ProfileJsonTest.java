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
}
