package net.infnetwork.snowball.craftov.pack;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.jspecify.annotations.Nullable;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rebuilds CraftEngine's resource pack after Craftov installed new files, at a moment when the pack
 * can come out whole (#208).
 *
 * <p>BetterHud adds the HUD to CraftEngine's pack from inside CraftEngine's own pack pass (its
 * {@code AsyncResourcePackCacheEvent}), by running a full BetterHud reload right there. CraftEngine
 * runs one such pass by itself a moment after every start, in the background, to cache its assets,
 * and BetterHud's reload inside it takes a few seconds. A rebuild started in the meantime went wrong
 * both ways on the test server: its own BetterHud reload bounced off the one still running
 * ("BetterHud is still on reload!"), so the new pack had no HUD and players saw rows of empty boxes
 * where the HUD and compass belong; and the two passes filled CraftEngine's asset cache at the same
 * time, which threw and left no new pack at all. So the rebuild waits until that start-up pass, and
 * any other pack pass under way, is over and BetterHud is idle. Then it checks that BetterHud really
 * made it into the new pack, and rebuilds once more when it did not (someone may have reloaded
 * BetterHud just then).
 *
 * <p>CraftEngine is only a soft dependency, so its event is reached by name.
 */
final class PackRebuild implements Listener {

    private static final String CACHE_EVENT = "net.momirealms.craftengine.bukkit.api.event.AsyncResourcePackCacheEvent";
    /** The call CraftEngine runs its start-up asset pass in; a rebuild runs its pass in another. */
    private static final String STARTUP_PASS = "initCachedAssets";
    /** How long the rebuild waits for CraftEngine and BetterHud before it goes anyway. */
    private static final long WAIT_MILLIS = 60_000L;
    /** Rebuilds in all, when BetterHud keeps missing the pack. */
    private static final int ATTEMPTS = 2;

    private final Plugin plugin;
    private final @Nullable BetterHudState hud;
    /** Whether CraftEngine's pack passes can be watched at all. */
    private final boolean watching;
    /**
     * Enabled while the server starts, so CraftEngine's start-up pass is still to come. Enabled on a
     * running server (a hot reload), that pass is long over and there is nothing to wait for.
     */
    private final boolean atStartup;
    /** CraftEngine pack passes seen getting as far as BetterHud, some maybe still under way. */
    private final Set<Pass> passes = ConcurrentHashMap.newKeySet();
    private volatile boolean startupSeen;
    /** Set from asking for a rebuild until its pack pass has got past BetterHud. */
    private volatile boolean awaiting;
    private int attempts;
    private boolean toldWaiting;

    PackRebuild(Plugin plugin, boolean betterHud) {
        this.plugin = plugin;
        this.hud = betterHud ? betterHud(plugin) : null;
        Plugin craftEngine = Bukkit.getPluginManager().getPlugin("CraftEngine");
        this.watching = craftEngine != null && listen(craftEngine);
        this.atStartup = watching && Bukkit.getCurrentTick() <= 0;
    }

    private static @Nullable BetterHudState betterHud(Plugin plugin) {
        try {
            BetterHudState state = new BetterHudState();
            state.reloading();
            return state;
        } catch (Throwable ex) {
            plugin.getLogger().warning("Cannot tell when BetterHud is reloading (" + ex + "): rebuilding the pack without waiting for it.");
            return null;
        }
    }

    /** Watches CraftEngine's pack passes; false when its event is not where it used to be. */
    private boolean listen(Plugin craftEngine) {
        try {
            Class<? extends Event> type = Class.forName(CACHE_EVENT, false, craftEngine.getClass().getClassLoader())
                    .asSubclass(Event.class);
            PluginManager plugins = Bukkit.getPluginManager();
            // Around BetterHud's own handler, which runs its reload for the pass at NORMAL.
            plugins.registerEvent(type, this, EventPriority.LOWEST, (listener, event) -> {
                if (type.isInstance(event) && hud != null) {
                    hud.passStarted();
                }
            }, plugin);
            plugins.registerEvent(type, this, EventPriority.MONITOR, (listener, event) -> {
                if (type.isInstance(event)) {
                    passBeyondBetterHud();
                }
            }, plugin);
            return true;
        } catch (ReflectiveOperationException | ClassCastException | LinkageError ex) {
            plugin.getLogger().warning("Cannot watch CraftEngine's pack passes (" + ex
                    + "): rebuilding the pack without waiting for them.");
            return false;
        }
    }

    /** On CraftEngine's worker thread, partway through one of its pack passes. */
    private void passBeyondBetterHud() {
        boolean merged = hud == null || hud.passMerged();
        Pass pass = Pass.current();
        if (pass != null) {
            passes.add(pass);
        }
        if (pass != null && pass.method().equals(STARTUP_PASS)) {
            startupSeen = true;
        } else if (awaiting) {
            awaiting = false;
            if (!merged) {
                Bukkit.getScheduler().runTask(plugin, this::missed);
            }
        }
    }

    /** The rebuild Craftov asked for went out without BetterHud's files. */
    private void missed() {
        if (attempts < ATTEMPTS) {
            plugin.getLogger().warning("BetterHud did not make it into the rebuilt resource pack, rebuilding it once more...");
            request();
        } else {
            plugin.getLogger().warning("BetterHud is still missing from the resource pack, so players see the HUD and compass "
                    + "as rows of empty boxes. Run /ce reload all once the server has settled.");
        }
    }

    /** Rebuilds the pack as soon as nothing that would spoil it is running. */
    void request() {
        toldWaiting = false;
        long deadline = System.currentTimeMillis() + WAIT_MILLIS;
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            String busy = busy();
            if (busy != null && System.currentTimeMillis() < deadline) {
                if (!toldWaiting) {
                    toldWaiting = true;
                    plugin.getLogger().info("Craftov resources updated, waiting for " + busy
                            + " before rebuilding the CraftEngine resource pack...");
                }
                return;
            }
            task.cancel();
            if (busy != null) {
                plugin.getLogger().warning("Still waiting for " + busy + " after " + WAIT_MILLIS / 1000
                        + " s, rebuilding the CraftEngine resource pack anyway.");
            }
            plugin.getLogger().info("Craftov resources updated, rebuilding the CraftEngine resource pack...");
            attempts++;
            awaiting = watching;
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "ce reload all");
        }, 40L, 10L);
    }

    /** What the rebuild still has to wait for, or null when it can go. */
    private @Nullable String busy() {
        if (atStartup && !startupSeen) {
            return "CraftEngine's start-up asset pass";
        }
        // A pass reaches BetterHud first and only then reads every asset into CraftEngine's cache,
        // the part another pass must not overlap, so it counts until its thread has left it.
        passes.removeIf(pass -> !pass.running());
        if (!passes.isEmpty()) {
            return passes.stream().anyMatch(pass -> pass.method().equals(STARTUP_PASS))
                    ? "CraftEngine's start-up asset pass" : "CraftEngine's current pack build";
        }
        if (hud != null && hud.reloading()) {
            return "BetterHud to finish reloading";
        }
        return null;
    }

    /** A CraftEngine pack pass: its thread, and the outermost CraftEngine pack call it runs in. */
    private record Pass(Thread thread, String owner, String method) {

        /** The pass this thread is in, from inside it; null when its stack shows no CraftEngine pack code. */
        static @Nullable Pass current() {
            Thread thread = Thread.currentThread();
            StackTraceElement outermost = null;
            for (StackTraceElement frame : thread.getStackTrace()) {
                String name = frame.getClassName();
                if (name.startsWith("net.momirealms.craftengine.") && name.contains(".pack.")) {
                    outermost = frame;
                }
            }
            return outermost == null ? null : new Pass(thread, outermost.getClassName(), outermost.getMethodName());
        }

        /** Whether the thread is still inside the call the pass runs in. */
        boolean running() {
            for (StackTraceElement frame : thread.getStackTrace()) {
                if (frame.getMethodName().equals(method) && frame.getClassName().equals(owner)) {
                    return true;
                }
            }
            return false;
        }
    }
}
