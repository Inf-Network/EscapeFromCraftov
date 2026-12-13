package net.infnetwork.snowball.craftov.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.profile.ProfileRecord;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** Paper's field names and defaults, plus lossless round trips for newer profile records. */
final class ProfileJson implements TypeAdapterFactory {
    private static final TypeAdapter<Integer> INT = integer(Integer::valueOf);
    private static final TypeAdapter<Long> LONG = integer(Long::valueOf);
    private static final Gson GSON = new GsonBuilder().setStrictness(Strictness.STRICT)
            .registerTypeAdapter(int.class, INT).registerTypeAdapter(Integer.class, INT)
            .registerTypeAdapter(long.class, LONG).registerTypeAdapter(Long.class, LONG)
            .disableHtmlEscaping().registerTypeAdapterFactory(new ProfileJson()).create();

    private ProfileJson() {
    }

    static <T> T document(String json, Class<T> type) throws IOException {
        try (var in = new ProfileReader(json)) {
            T result = GSON.fromJson(in, type);
            if (result == null || in.peek() != JsonToken.END_DOCUMENT) throw new IOException("Invalid market document");
            return result;
        } catch (RuntimeException ex) {
            throw new IOException("Invalid " + type.getSimpleName(), ex);
        }
    }

    static Profile read(UUID uuid, String json) throws IOException {
        try (var in = new ProfileReader(json)) {
            Profile profile = GSON.fromJson(in, Profile.class);
            if (profile == null || !uuid.equals(profile.uuid)) {
                throw new IOException("Missing or mismatched profile UUID: " + uuid);
            }
            if (in.peek() != JsonToken.END_DOCUMENT) throw new IOException("Trailing data in profile: " + uuid);
            PaperDefaults.normalize(profile);
            return profile;
        } catch (JsonParseException | IllegalStateException | IllegalArgumentException ex) {
            throw new IOException("Invalid profile: " + uuid, ex);
        }
    }

    // Tree readers coerce decimal and oversized numbers through Number.intValue/longValue.
    // Parse the original digits instead, including Paper's string keys for integer slot maps.
    private static <N extends Number> TypeAdapter<N> integer(Function<String, N> parse) {
        return new TypeAdapter<N>() {
            @Override
            public N read(JsonReader in) throws IOException {
                return parse.apply(in.nextString());
            }

            @Override
            public void write(JsonWriter out, N value) throws IOException {
                out.value(value);
            }
        }.nullSafe();
    }

    // Check decoded names as the tree is built. Once a JsonObject exists duplicate keys are lost.
    private static final class ProfileReader extends JsonReader {
        private final ArrayDeque<Set<String>> names = new ArrayDeque<>();

        private ProfileReader(String json) {
            super(new StringReader(json));
            setStrictness(Strictness.STRICT);
        }

        @Override
        public void beginObject() throws IOException {
            super.beginObject();
            names.push(new HashSet<>());
        }

        @Override
        public String nextName() throws IOException {
            String name = super.nextName();
            if (!names.element().add(name)) throw new IOException("Duplicate profile key at " + getPath());
            return name;
        }

        @Override
        public void endObject() throws IOException {
            super.endObject();
            names.pop();
        }
    }

    static String write(ProfileRecord record) {
        return GSON.toJson(record);
    }

    // Key order is insignificant, but order in arrays and exact digits in opaque data matter.
    // JsonPrimitive.equals can compare distinct large numbers as equal via doubleValue().
    static String comparisonKey(ProfileRecord record) {
        return ordered(GSON.toJsonTree(record)).toString();
    }

    private static JsonElement ordered(JsonElement value) {
        if (value instanceof JsonObject object) {
            JsonObject result = new JsonObject();
            object.keySet().stream().sorted().forEach(key -> result.add(key, ordered(object.get(key))));
            return result;
        }
        if (value instanceof JsonArray array) {
            JsonArray result = new JsonArray(array.size());
            for (JsonElement element : array) result.add(ordered(element));
            return result;
        }
        return value;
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
