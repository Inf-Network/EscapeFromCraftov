package net.infnetwork.snowball.craftov.minestom;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** TrChat frames. Bound open assemblies, payload size and lifetime even on a broken proxy. */
final class ChannelCodec {
    private static final Gson GSON = new Gson();
    private static final int CHUNK = 30000;
    private record Frame(String uid, int index, int total, String data) {}
    private record Assembly(long created, String[] slots) {}
    private final Map<UUID, Assembly> fragments = new HashMap<>();
    private final Map<UUID, Long> completed = new HashMap<>();

    static List<byte[]> encode(String... fields) {
        var data = Base64.getEncoder().encodeToString(GSON.toJson(fields).getBytes(StandardCharsets.UTF_8));
        int count = Math.ceilDiv(data.length(), CHUNK);
        if (count > 16) throw new IllegalArgumentException("Chat payload too large");
        String id = UUID.randomUUID().toString();
        List<byte[]> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String slice = data.substring(i * CHUNK, Math.min((i + 1) * CHUNK, data.length()));
            out.add(GSON.toJson(new Frame(id, i + 1, count, slice)).getBytes(StandardCharsets.UTF_8));
        }
        return out;
    }

    @Nullable List<String> accept(byte[] bytes, long now) {
        if (bytes.length < 1 || bytes.length > 32767) return null;
        try {
            var frame = GSON.fromJson(new String(bytes, StandardCharsets.UTF_8), Frame.class);
            if (frame == null || frame.uid == null || frame.data == null || frame.data.length() > CHUNK
                    || frame.total < 1 || frame.total > 16 || frame.index < 1 || frame.index > frame.total) return null;
            UUID id = UUID.fromString(frame.uid);
            fragments.values().removeIf(a -> now - a.created > TimeUnit.SECONDS.toNanos(10));
            completed.values().removeIf(t -> now - t > TimeUnit.SECONDS.toNanos(10));
            if (completed.containsKey(id) || completed.size() >= 1024 || fragments.size() >= 32 && !fragments.containsKey(id)) return null;
            var parts = fragments.computeIfAbsent(id, ignored -> new Assembly(now, new String[frame.total])).slots;
            if (parts.length != frame.total || parts[frame.index - 1] != null) return null;
            parts[frame.index - 1] = frame.data;
            for (String part : parts) if (part == null) return null;
            fragments.remove(id);
            String raw = new String(Base64.getDecoder().decode(String.join("", parts)), StandardCharsets.UTF_8);
            var array = JsonParser.parseString(raw).getAsJsonArray();
            if (array.isEmpty() || array.size() > 16) return null;
            List<String> fields = new ArrayList<>();
            for (JsonElement field : array) fields.add(field.getAsString());
            completed.put(id, now);
            return fields;
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    static String serialize(Component component) { return GsonComponentSerializer.gson().serialize(component); }
    static Component render(String encoded, String fallback) {
        try {
            return GsonComponentSerializer.gson().deserialize(encoded);
        } catch (RuntimeException invalid) {
            return Component.text(fallback);
        }
    }
}
