package net.infnetwork.snowball.craftov.minestom.trader;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.ProfileStore;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * One lobby intent, evaluated on a disposable profile. Only the fields in State are committed,
 * so the live profile retains unrelated systems' state and any opaque storage extensions.
 */
public final class Trade {
    private record Choices(long points, Set<String> knives, @Nullable String knife, Set<String> skins,
                           Map<String, String> worn, List<Profile.Preset> presets) {
        Choices(Profile p) { this(p.points, p.knives, p.knife, p.skins, p.knifeSkins, p.presets); }
        void apply(Profile p) {
            p.points = points;
            p.knives = knives;
            p.knife = knife;
            p.skins = skins;
            p.knifeSkins = worn;
            p.presets = presets;
        }
        boolean current(Profile p) {
            return p.points == points && p.knives == knives && java.util.Objects.equals(p.knife, knife)
                    && p.skins == skins && p.knifeSkins == worn && p.presets == presets;
        }
    }

    private record State(long money, Map<String, Long> stats, Map<Integer, ItemRecord> loadout,
                         List<ItemRecord> stash, List<Profile.Mail> mail, List<ItemRecord> mailbox,
                         long taskDay, List<Profile.TaskState> tasks, String season, long seasonXp, Set<Integer> claimed,
                         Map<String, Integer> hideout, Map<String, Profile.Craft> crafts, long intelSince,
                         long intelRemainder, int stashCapacity, int secureTier, Choices choices) {
        State(Profile p) {
            this(p.money, p.stats, p.loadout, p.stash, p.mail, p.mailbox, p.taskDay, p.tasks,
                    p.seasonId, p.seasonXp, p.seasonClaimed, p.hideout, p.crafts, p.intelSince,
                    p.intelRemainder, p.stashCapacity, p.secureTier, new Choices(p));
        }
        void apply(Profile p) {
            p.money = money;
            p.stats = stats;
            p.loadout = loadout;
            p.stash = stash;
            p.mail = mail;
            p.mailbox = mailbox;
            p.taskDay = taskDay;
            p.tasks = tasks;
            p.seasonId = season;
            p.seasonXp = seasonXp;
            p.seasonClaimed = claimed;
            choices.apply(p);
            p.hideout = hideout;
            p.crafts = crafts;
            p.intelSince = intelSince;
            p.intelRemainder = intelRemainder;
            p.stashCapacity = stashCapacity;
            p.secureTier = secureTier;
        }
    }

    private final Profile owner;
    private final State before;
    private final State after;
    private volatile Trader.Result result;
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
        draft.points = p.points;
        draft.knife = p.knife;
        draft.knives = new LinkedHashSet<>(p.knives);
        draft.skins = new LinkedHashSet<>(p.skins);
        draft.knifeSkins = new HashMap<>(p.knifeSkins);
        // Presets are replaced as a whole, including on overwrite.
        draft.presets = new ArrayList<>(p.presets);
        draft.stats = new HashMap<>(p.stats);
        draft.stashCapacity = p.stashCapacity;
        draft.secureTier = p.secureTier;
        draft.hideout = new HashMap<>(p.hideout);
        // Jobs are only inserted or removed. Partial material debits replace their stack.
        draft.crafts = new HashMap<>(p.crafts);
        draft.intelSince = p.intelSince;
        draft.intelRemainder = p.intelRemainder;
        draft.escortEscrow = p.escortEscrow;
        // Entries are shared with the live profile. Sales remove them, repairs replace them
        // with copies, and Cargo copies item trees before changing their placement.
        draft.loadout = new HashMap<>(p.loadout);
        draft.stash = new ArrayList<>(p.stash);
        draft.secure = p.secure;
        // Pass items are appended, never edited in place. Task rerolls replace one record.
        draft.mailbox = new ArrayList<>(p.mailbox);
        draft.taskDay = p.taskDay;
        for (var task : p.tasks) draft.tasks.add(task == null ? null : task.copy());
        draft.seasonId = p.seasonId;
        draft.seasonXp = p.seasonXp;
        draft.seasonClaimed = new LinkedHashSet<>(p.seasonClaimed);
        draft.claims = p.claims;
        for (var old : p.mail) {
            var mail = new Profile.Mail();
            mail.extraJson = old.extraJson;
            mail.id = old.id;
            mail.time = old.time;
            mail.title = old.title;
            mail.body = old.body;
            mail.claimed = old.claimed;
            mail.escrowReviewUid = old.escrowReviewUid;
            mail.money = old.money;
            mail.items = old.items;
            draft.mail.add(mail);
        }
        return draft;
    }

    /** Called under the accounts monitor. A completion on the I/O thread takes the same lock. */
    public CompletableFuture<Void> commit(Profile p, ProfileStore store, Object monitor) {
        if (submitted || !result.needsCommit() || owner != p || p.activeRaid != null || p.deployment != null
                || !before.choices.current(p) || before.money != p.money || before.stats != p.stats || before.loadout != p.loadout
                || before.stash != p.stash || before.mail != p.mail || before.mailbox != p.mailbox
                || before.tasks != p.tasks || before.taskDay != p.taskDay || before.claimed != p.seasonClaimed
                || before.hideout != p.hideout || before.crafts != p.crafts || before.intelSince != p.intelSince
                || before.intelRemainder != p.intelRemainder
                || before.stashCapacity != p.stashCapacity || before.secureTier != p.secureTier
                || before.seasonXp != p.seasonXp || !before.season.equals(p.seasonId)) {
            return CompletableFuture.failedFuture(new IllegalStateException("Stale lobby trade"));
        }
        submitted = true;
        var check = result.marketCheck();
        if (check != null) {
            // UID-bearing attachments remain invisible until checked against the writer's
            // current market. A bulk claim may stop earlier than the lobby preview did.
            return store.saveMailWithMarket(p, monitor, (snapshot, book) -> {
                result = check.apply(snapshot, book);
                return result.changed();
            });
        }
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
