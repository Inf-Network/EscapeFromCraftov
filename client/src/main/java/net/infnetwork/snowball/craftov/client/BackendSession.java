package net.infnetwork.snowball.craftov.client;

import com.mojang.brigadier.CommandDispatcher;
import org.jspecify.annotations.Nullable;

/** A proxy can replace a backend without closing the socket or even replacing the PLAY handler. */
final class BackendSession<T> {
    final InfSession session = new InfSession();
    final HudMotion hud = new HudMotion();
    private @Nullable T owner;
    private AccountBinding account = new AccountBinding();
    private @Nullable CommandDispatcher<?> commands;
    // A generic /cv on another backend cannot stand in for Craftov's distinct names.
    private enum Entry { HIDDEN, CV, CRAFTOV }
    private Entry advertised = Entry.HIDDEN;
    private long generation;

    boolean owns(@Nullable T handler) { return handler != null && handler == owner; }
    @Nullable T owner() { return owner; }
    AccountBinding account() { return account; }
    long generation() { return generation; }

    void join(T handler) {
        // A repeated Join Game on the same handler is also a fresh PLAY session.
        if (owns(handler)) account.leaveBackend();
        else {
            account = new AccountBinding();
            advertised = Entry.HIDDEN;
        }
        owner = handler;
        clear();
    }

    // The network listener changes on reconfiguration even when the proxy sends no
    // registration payload. A transient missing player during respawn is not a switch.
    boolean playing(T handler, @Nullable Object listener, boolean connected) {
        if (!owns(handler)) return false;
        if (connected && listener == handler) return true;
        leave(handler);
        return false;
    }

    void leave(T handler) {
        if (!owns(handler)) return;
        owner = null;
        advertised = Entry.HIDDEN;
        account = new AccountBinding();
        clear();
    }

    private void clear() {
        generation++;
        commands = null;
        session.reset();
        hud.reset();
    }

    boolean hello(int version, CommandDispatcher<?> tree) {
        if (owner == null) return false;
        // A delayed hello followed by a state must not revive a withdrawn backend. The
        // original protocol has no nonce, so wait for a matching tree and a fresh hello.
        // A forwarded account or direct competition challenge can precede hello.
        clear();
        if (!matches(tree) || !session.hello(version)) {
            account.leaveBackend();
            return false;
        }
        account.backendReady();
        commands = tree;
        return true;
    }

    /** Command trees can revoke a handshake, never grant one. An initially filtered tree
     * is valid. Remember previously observed entries until the PLAY handler changes. */
    void observe(CommandDispatcher<?> tree) {
        if (!session.negotiated() || tree == commands) return;
        commands = tree;
        if (!matches(tree)) {
            account.leaveBackend();
            clear();
        }
    }

    private boolean matches(CommandDispatcher<?> tree) {
        var root = tree.getRoot();
        if (root.getChild("craftov") != null || root.getChild("sdz") != null) {
            advertised = Entry.CRAFTOV;
            return true;
        }
        if (advertised == Entry.CRAFTOV) return false;
        if (root.getChild("cv") == null) return advertised == Entry.HIDDEN;
        advertised = Entry.CV;
        return true;
    }

    boolean editorActive(long opened) {
        return generation == opened && session.phase() != null && hud.enabled();
    }
}
