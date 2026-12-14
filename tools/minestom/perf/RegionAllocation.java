package net.infnetwork.snowball.craftov.minestom.world;

import com.sun.management.ThreadMXBean;
import net.kyori.adventure.nbt.BinaryTagIO;

import java.io.RandomAccessFile;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Compare the same compressed template records, excluding disk reads and packet construction. */
public final class RegionAllocation {
    private record Chunk(byte[] bytes, BinaryTagIO.Compression format) {}
    private static final ThreadMXBean MEMORY = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);

    private static List<Chunk> records(Path directory) throws Exception {
        var result = new ArrayList<Chunk>();
        try (var files = Files.list(directory)) {
            for (var file : files.filter(f -> f.toString().endsWith(".mca")).sorted().toList()) {
                try (var in = new RandomAccessFile(file.toFile(), "r")) {
                    for (int i = 0; i < 1024; i++) {
                        in.seek(i * 4L);
                        int entry = in.readInt();
                        if (entry == 0) continue;
                        in.seek((entry >>> 8) * 4096L);
                        int size = in.readInt();
                        if (size <= 1 || size > (entry & 255) * 4096 - 4) throw new IllegalStateException(file.toString());
                        var format = switch (in.readUnsignedByte()) {
                            case 1 -> BinaryTagIO.Compression.GZIP;
                            case 2 -> BinaryTagIO.Compression.ZLIB;
                            case 3 -> BinaryTagIO.Compression.NONE;
                            default -> throw new IllegalStateException(file.toString());
                        };
                        byte[] bytes = new byte[size - 1];
                        in.readFully(bytes);
                        result.add(new Chunk(bytes, format));
                    }
                }
            }
        }
        if (result.isEmpty()) throw new IllegalStateException(directory.toString());
        return result;
    }

    private static long run(List<Chunk> records, boolean baseline, RegionTags.Data[] output) throws Exception {
        long start = MEMORY.getCurrentThreadAllocatedBytes();
        var before = baseline ? new PreviousRegionTags() : null;
        var after = baseline ? null : new RegionTags();
        for (int i = 0; i < records.size(); i++) {
            var chunk = records.get(i);
            if (baseline) {
                var root = before.read(chunk.bytes, chunk.format);
                output[i] = root == null ? null : RegionTags.Data.project(root);
            } else output[i] = after.read(chunk.bytes, chunk.format);
        }
        return MEMORY.getCurrentThreadAllocatedBytes() - start;
    }

    public static void main(String[] args) throws Exception {
        if (!MEMORY.isThreadAllocatedMemoryEnabled()) throw new IllegalStateException("Missing allocation counter");
        System.out.println("template,chunks,pass,beforeBytes,afterBytes");
        try (var templates = Files.list(Path.of(args[0], "templates"))) {
            for (var template : templates.filter(Files::isDirectory).sorted().toList()) {
                var input = records(template.resolve("region"));
                var before = new RegionTags.Data[input.size()];
                var after = new RegionTags.Data[input.size()];
                for (int i = 0; i <= 6; i++) {
                    boolean oldFirst = i % 2 == 0;
                    var first = run(input, oldFirst, oldFirst ? before : after);
                    var second = run(input, !oldFirst, oldFirst ? after : before);
                    for (int j = 0; j < input.size(); j++) {
                        if (!Objects.equals(before[j], after[j])) throw new AssertionError(template + " record " + j);
                    }
                    if (i > 0) System.out.printf("%s,%d,%d,%d,%d%n", template.getFileName(), input.size(), i,
                            oldFirst ? first : second, oldFirst ? second : first);
                }
            }
        }
    }
}
