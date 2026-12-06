package net.infnetwork.snowball.craftov.pack;

import kr.toxicity.hud.api.BetterHud;
import kr.toxicity.hud.api.plugin.ReloadState;

/**
 * What {@link PackRebuild} needs to know about BetterHud, in a class of its own so that BetterHud's
 * API is only loaded when BetterHud is installed.
 */
final class BetterHudState {

    /** Set on a thread when a BetterHud reload ran there and produced files for the pack. */
    private final ThreadLocal<Boolean> built = new ThreadLocal<>();

    BetterHudState() {
        // BetterHud runs this at the end of every reload that got going, on the thread that ran it:
        // for the reload it does inside a CraftEngine pack pass, the pass's own thread. A reload that
        // bounced off one already running never gets here. The task cannot be taken off again; after
        // a hot reload of Craftov the old one only sets a thread-local that nothing reads.
        BetterHud.getInstance().addReloadEndTask(state -> {
            if (state instanceof ReloadState.Success success && success.directory() != null) {
                built.set(Boolean.TRUE);
            }
        });
    }

    /** Whether BetterHud is in the middle of a reload, which turns away any other until it ends. */
    boolean reloading() {
        return BetterHud.getInstance().isOnReload();
    }

    /** A CraftEngine pack pass is about to reach BetterHud on this thread. */
    void passStarted() {
        built.remove();
    }

    /** Whether BetterHud handed its files to the pack pass on this thread, which is now past it. */
    boolean passMerged() {
        boolean merged = built.get() != null;
        built.remove();
        return merged;
    }
}
