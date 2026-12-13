package net.infnetwork.snowball.craftov.minestom.trader;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.ProfileStore;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * One lobby intent, evaluated on a disposable profile. Only these five fields are committed,
 * so the live profile retains unrelated systems' state and any opaque storage extensions.
 */
public final class Trade {
    private record State(long money, Map<String, Long> stats, Map<Integer, ItemRecord> loadout,
                         List<ItemRecord> stash, List<Profile.Mail> mail) {
        State(Profile p) { this(p.money, p.stats, p.loadout, p.stash, p.mail); }
        void apply(Profile p) {
            p.money = money;
            p.stats = stats;
            p.loadout = loadout;
            p.stash = stash;
            p.mail = mail;
        }
    }

    private final Profile owner;
    private final State before;
    private final State after;
    private final Trader.Result result;
    private boolean submitted;

    public Trade(Profile owner, Function<Profile, Trader.Result> action) {
        this.owner = owner;
        before = new State(owner);
        Profile draft = draft(owner);
        result = action.apply(draft);
        after = new State(draft);
    }

    public Trader.Result result() { return result; }

    private static Profile draft(Profile p) {
        Profile draft = new Profile(p.uuid, p.name);
        draft.money = p.money;
        draft.stats = new HashMap<>(p.stats);
        draft.stashCapacity = p.stashCapacity;
        draft.escortEscrow = p.escortEscrow;
        // Sales only remove entries. Cargo copies item trees for placement, and letter claims
        // copy their attachments. Read-only balances and limits need no extra inventory clone.
        draft.loadout = new HashMap<>(p.loadout);
        draft.stash = new ArrayList<>(p.stash);
        draft.secure = p.secure;
        draft.mailbox = p.mailbox;
        draft.claims = p.claims;
        for (var old : p.mail) {
            var mail = new Profile.Mail();
            mail.extraJson = old.extraJson;
            mail.id = old.id;
            mail.time = old.time;
            mail.title = old.title;
            mail.body = old.body;
            mail.claimed = old.claimed;
            mail.money = old.money;
            mail.items = old.items;
            draft.mail.add(mail);
        }
        return draft;
    }

    /** Called under the accounts monitor. A completion on the I/O thread takes the same lock. */
    public CompletableFuture<Void> commit(Profile p, ProfileStore store, Object monitor) {
        if (submitted || !result.changed() || owner != p || p.activeRaid != null || p.deployment != null
                || before.money != p.money || before.stats != p.stats || before.loadout != p.loadout
                || before.stash != p.stash || before.mail != p.mail) {
            return CompletableFuture.failedFuture(new IllegalStateException("Stale lobby trade"));
        }
        submitted = true;
        after.apply(p);
        try {
            return store.save(p).whenComplete((ignored, error) -> {
                if (error != null) synchronized (monitor) { before.apply(p); }
            });
        } catch (RuntimeException error) {
            before.apply(p);
            return CompletableFuture.failedFuture(error);
        }
    }
}
