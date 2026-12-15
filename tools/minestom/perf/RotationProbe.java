import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import net.minestom.server.MinecraftServer;
import net.minestom.server.event.instance.InstanceChunkLoadEvent;
import net.minestom.server.event.instance.InstanceChunkUnloadEvent;
import net.minestom.server.event.instance.InstanceRegisterEvent;
import net.minestom.server.event.instance.InstanceUnregisterEvent;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.ChunkLoader;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;

/** Trace only the local benchmark's templates. Never pin an instance or chunk after retirement. */
public final class RotationProbe {
    // Reserve storage before admission. Formatting and region header checks happen after measurement.
    private static final int LIMIT = 32768;
    private static final AtomicInteger count = new AtomicInteger();
    private static final String[] kind = new String[LIMIT], map = new String[LIMIT];
    private static final UUID[] generation = new UUID[LIMIT];
    private static final int[] xs = new int[LIMIT], zs = new int[LIMIT];
    private static final long[] start = new long[LIMIT], finish = new long[LIMIT];

    private static final MethodHandle COPIED = copyCounter();

    // The original host has no copy API. Use the same probe binary for both builds.
    private static MethodHandle copyCounter() {
        try {
            var type = Class.forName("net.infnetwork.snowball.craftov.minestom.world.Worlds");
            return MethodHandles.publicLookup().findStatic(type, "copiedTerrain", MethodType.methodType(boolean.class, Chunk.class));
        } catch (NoSuchMethodException absent) {
            return null;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean copied(Chunk chunk) {
        try {
            return COPIED != null && (boolean) COPIED.invokeExact(chunk);
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    public static void install() throws ReflectiveOperationException {
        var template = Class.forName("net.infnetwork.snowball.craftov.minestom.world.Worlds$Template");
        var name = template.getDeclaredField("name");
        name.setAccessible(true);
        for (var instance : MinecraftServer.getInstanceManager().getInstances()) {
            if (!template.isInstance(instance)) continue;
            var base = (InstanceContainer) instance;
            // The host passes this same loader to its replacement. A UUID identifies one generation.
            base.setChunkLoader(new Loader((String) name.get(base), base.getChunkLoader()));
            mark("initial", base, 0, 0);
            for (var chunk : base.getChunks()) mark("warm", base, chunk.getChunkX(), chunk.getChunkZ());
        }
        var events = MinecraftServer.getGlobalEventHandler();
        events.addListener(InstanceRegisterEvent.class, e -> mark("begin", e.getInstance(), 0, 0));
        events.addListener(InstanceUnregisterEvent.class, e -> mark("end", e.getInstance(), 0, 0));
        events.addListener(InstanceChunkLoadEvent.class, e -> mark("loaded", e.getInstance(), e.getChunkX(), e.getChunkZ()));
        events.addListener(InstanceChunkUnloadEvent.class, e -> mark("unload", e.getInstance(), e.getChunkX(), e.getChunkZ()));
        Runtime.getRuntime().addShutdownHook(new Thread(RotationProbe::write));
    }

    private static void mark(String event, Instance instance, int x, int z) {
        if (instance instanceof InstanceContainer base && base.getChunkLoader() instanceof Loader loader) {
            long now = System.nanoTime();
            record(event, loader.name, instance.getUuid(), x, z, now, now);
        }
    }

    private static void record(String event, String name, UUID id, int x, int z, long from, long to) {
        int i = count.getAndIncrement();
        if (i >= LIMIT) return; // Never fail the workload. Reject the sample when exporting it.
        kind[i] = event;
        map[i] = name;
        generation[i] = id;
        xs[i] = x;
        zs[i] = z;
        start[i] = from;
        finish[i] = to;
    }

    private static void write() {
        int size = count.get();
        if (size > LIMIT) throw new IllegalStateException("Rotation trace overflow");
        try (var out = Files.newBufferedWriter(Path.of("rotation.log"))) {
            for (int i = 0; i < size; i++) {
                out.write(kind[i] + " " + map[i] + " " + generation[i] + " " + xs[i] + " " + zs[i]
                        + " " + start[i] + " " + finish[i] + "\n");
            }
            out.write("records " + size + "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private record Loader(String name, ChunkLoader original) implements ChunkLoader {
        @Override public Chunk loadChunk(Instance instance, int x, int z) {
            long from = System.nanoTime();
            Chunk chunk = original.loadChunk(instance, x, z);
            record("load", name, instance.getUuid(), x, z, from, System.nanoTime());
            if (copied(chunk)) mark("copied", instance, x, z);
            return chunk;
        }
        @Override public void loadInstance(Instance instance) { original.loadInstance(instance); }
        @Override public void saveInstance(Instance instance) { original.saveInstance(instance); }
        @Override public void saveChunk(Chunk chunk) { original.saveChunk(chunk); }
        @Override public void saveChunks(Collection<Chunk> chunks) { original.saveChunks(chunks); }
        @Override public boolean supportsParallelLoading() { return original.supportsParallelLoading(); }
        @Override public boolean supportsParallelSaving() { return original.supportsParallelSaving(); }
        @Override public void unloadChunk(Chunk chunk) { original.unloadChunk(chunk); }
    }
}
