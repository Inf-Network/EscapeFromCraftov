import java.nio.file.Path;
import java.util.TreeMap;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordingFile;

/** Print sampled allocation weights for one local trace interval without exporting stack traces. */
public final class RotationAllocation {
    private static String category(RecordedStackTrace stack) {
        if (stack == null) return "unknown";
        for (var frame : stack.getFrames()) {
            var method = frame.getMethod();
            String type = method.getType().getName();
            if (type.endsWith(".world.RegionTags")) return "NBT";
            if (type.endsWith(".world.Terrain")) return switch (method.getName()) {
                case "decode" -> "palette";
                case "loadChunk" -> "chunk";
                default -> "region";
            };
            if (type.endsWith(".world.Terrain$StaticChunk")) return "chunk";
            if (type.endsWith(".InstanceContainer") && method.getName().contains("unloadChunk")) return "unload";
            if (type.endsWith(".world.Worlds$Template")) return "template";
        }
        return "other";
    }

    public static void main(String[] args) throws Exception {
        long from = Long.parseLong(args[0]), to = Long.parseLong(args[1]);
        var samples = new TreeMap<String, long[]>();
        try (var recording = new RecordingFile(Path.of("rotation.jfr"))) {
            while (recording.hasMoreEvents()) {
                var event = recording.readEvent();
                if (!event.getEventType().getName().equals("jdk.ObjectAllocationSample")) continue;
                long timestamp = event.getStartTime().toEpochMilli();
                if (timestamp < from || timestamp >= to) continue;
                long[] totals = samples.computeIfAbsent(category(event.getStackTrace()), ignored -> new long[2]);
                totals[0]++;
                totals[1] += event.getLong("weight");
            }
        }
        if (samples.isEmpty()) throw new IllegalStateException("No allocation samples during rotation");
        for (var entry : samples.entrySet()) {
            var values = entry.getValue();
            System.out.println(entry.getKey() + " " + values[0] + " " + values[1]);
        }
    }
}
