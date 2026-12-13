package net.infnetwork.snowball.craftov.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.profile.ProfileRecord;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Paper's field names and defaults, plus lossless round trips for newer profile records. */
final class ProfileJson implements TypeAdapterFactory {
    private static final Gson GSON = new GsonBuilder().setStrictness(Strictness.STRICT)
            .disableHtmlEscaping().registerTypeAdapterFactory(new ProfileJson()).create();

    private ProfileJson() {
    }

    static Profile read(UUID uuid, String json) throws IOException {
        try {
            Profile profile = GSON.fromJson(json, Profile.class);
            if (profile == null || !uuid.equals(profile.uuid)) {
                throw new IOException("Missing or mismatched profile UUID: " + uuid);
            }
            return profile;
        } catch (JsonParseException | IllegalStateException ex) {
            throw new IOException("Invalid profile: " + uuid, ex);
        }
    }

    static String write(ProfileRecord record) {
        return GSON.toJson(record);
    }

    @Override
    public <T> @Nullable TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
        if (!ProfileRecord.class.isAssignableFrom(type.getRawType())) return null;
        TypeAdapter<T> delegate = gson.getDelegateAdapter(this, type);
        TypeAdapter<JsonElement> tree = gson.getAdapter(JsonElement.class);
        // All stored fields are public. In particular a currently null field is still known:
        // clearing deployment or a removed attachment must never resurrect its old value.
        Set<String> known = new HashSet<>();
        for (Field field : type.getRawType().getFields()) {
            if (!Modifier.isTransient(field.getModifiers()) && !Modifier.isStatic(field.getModifiers())) {
                known.add(field.getName());
            }
        }
        return new TypeAdapter<T>() {
            @Override
            public T read(JsonReader in) throws IOException {
                JsonObject fields = tree.read(in).getAsJsonObject();
                JsonObject extra = new JsonObject();
                fields.entrySet().removeIf(entry -> {
                    if (known.contains(entry.getKey())) {
                        // Older saves sometimes used null for an empty collection. Keep its initializer.
                        return entry.getValue().isJsonNull();
                    }
                    extra.add(entry.getKey(), entry.getValue());
                    return true;
                });
                T value = delegate.fromJsonTree(fields);
                if (!extra.isEmpty()) ((ProfileRecord) value).extraJson = extra.toString();
                return value;
            }

            @Override
            public void write(JsonWriter out, T value) throws IOException {
                String extra = ((ProfileRecord) value).extraJson;
                if (extra == null) {
                    // A parent with extensions may be building a tree, whose writer normally
                    // includes nulls. Keep ordinary fields identical to Paper in either case.
                    boolean nulls = out.getSerializeNulls();
                    out.setSerializeNulls(false);
                    try {
                        delegate.write(out, value);
                    } finally {
                        out.setSerializeNulls(nulls);
                    }
                    return;
                }
                JsonObject fields = delegate.toJsonTree(value).getAsJsonObject();
                fields.entrySet().removeIf(entry -> entry.getValue().isJsonNull());
                JsonParser.parseString(extra).getAsJsonObject().entrySet().forEach(entry -> {
                    if (!known.contains(entry.getKey())) fields.add(entry.getKey(), entry.getValue());
                });
                // Preserve explicit nulls in opaque extensions, including inside nested objects.
                boolean nulls = out.getSerializeNulls();
                out.setSerializeNulls(true);
                try {
                    tree.write(out, fields);
                } finally {
                    out.setSerializeNulls(nulls);
                }
            }
        }.nullSafe();
    }
}
