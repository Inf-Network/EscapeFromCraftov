package net.infnetwork.snowball.craftov.pack;

import kr.toxicity.hud.api.BetterHud;

/**
 * What {@link PackRebuild} needs to know about BetterHud, in a class of its own so that BetterHud's
 * API is only loaded when BetterHud is installed.
 */
final class BetterHudState {

    /** Whether BetterHud is in the middle of a reload, which turns away any other until it ends. */
    boolean reloading() {
        return BetterHud.getInstance().isOnReload();
    }
}
