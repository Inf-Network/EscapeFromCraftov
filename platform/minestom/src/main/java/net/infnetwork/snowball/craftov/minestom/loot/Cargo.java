package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.economy.Capacity;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.cosmetic.Looks;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog.Category;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * A player's authoritative carry cells, in Paper slot order. All edits run on the game tick.
 * The client sees icons only. A raid works on a detached copy until a single settlement.
 */
public final class Cargo {
    public static final int KNIFE = 2, TERMINAL = 8, PACK = 36, RIG = 37, ARMOR = 38, HEAD = 39;
    private final LootCatalog catalog;
    private final TreeMap<Integer, ItemRecord> slots = new TreeMap<>();
    private final List<ItemRecord> secure = new ArrayList<>();
    private final List<ItemRecord> stash = new ArrayList<>();
    private final List<ItemRecord> mailbox = new ArrayList<>();
    // Protected returns survive a loss, unlike ordinary overflow from the raid's carry cells.
    // Keep them on the detached bag until settlement so voiding needs no compensating write.
    private final List<ItemRecord> secureReturns = new ArrayList<>();
    // Ownership remains with the same seat across disconnects. These cells are never cargo at extraction.
    private final Set<GroundPack> privatePacks = new HashSet<>();
    private final int stashLimit;
    private final int secureLimit;
    private final Looks.Display look;
    private final Set<String> unlocked = new HashSet<>();
    private final boolean raid;
    private @Nullable String policy;
    private final long initialGear;
    private final long initialSecure;
    private final @Nullable Map<String, Long> protectedStock;

    public Cargo(LootCatalog catalog, Profile p, boolean raid) {
        this(catalog, p, raid, Looks.STANDARD.display(p, catalog));
    }

    public static Cargo practice(LootCatalog catalog, Looks.Display look) {
        return new Cargo(catalog, new Profile(), true, look);
    }

    private Cargo(LootCatalog catalog, Profile p, boolean raid, Looks.Display display) {
        this.catalog = catalog;
        this.raid = raid;
        stashLimit = p.stashCapacity;
        secureLimit = Capacity.secureSlots(p.secureTier);
        unlocked.addAll(p.knives);
        if (!raid) {
            copyHome(p.stash, stash);
            copyHome(p.mailbox, mailbox);
        }
        copyHome(p.secure, secure);
        p.loadout.forEach((slot, item) -> {
            ItemRecord kept = persistent(item);
            if (kept != null) slots.put(slot, kept);
        });
        look = display;
        normalize();
        // A void can restore both halves of the departure snapshot after another player has
        // already extracted. Slots and stack identities can change, so reserve quantities.
        protectedStock = raid && p.uuid != null ? new HashMap<>() : null;
        if (protectedStock != null) {
            for (var item : slots.values()) reserveStock(item);
            for (var item : secure) reserveStock(item);
        }
        initialGear = raid ? appraisal(slots.values()) : 0;
        initialSecure = raid ? appraisal(secure) : 0;
    }

    public boolean inRaid() { return raid; }

    /** Only a paid raid copy receives a policy. Never infer the owner from gear picked up later. */
    public void insure(UUID owner, String round, Predicate<ItemRecord> eligible) {
        if (!raid) throw new IllegalStateException("Only deployed cargo can be insured");
        policy = owner + ":" + round;
        for (int slot = 0; slot <= HEAD; slot++) {
            var item = at(slot);
            if (item == null || !eligible.test(item)) continue;
            var original = item.copy();
            original.contents = null;
            original.uninsure();
            item.insured = policy;
            item.insuredAs = original;
        }
    }

    public boolean insured(ItemRecord item) {
        var original = item.insuredAs;
        return policy != null && policy.equals(item.insured) && !item.isTest() && original != null
                && item.id != null && item.id.equals(original.id) && Objects.equals(item.uid, original.uid);
    }

    public String knife() { return look.form(); }
    public Looks.Display look() { return look; }
    /** Apply the game wear to the raid copy only. A void raid restores the pre-deployment copy. */
    public void wearArmor(double points, double factor) {
        if (!raid || points <= 0 || !Double.isFinite(points) || factor <= 0 || !Double.isFinite(factor)) return;
        var item = at(ARMOR);
        if (item == null || catalog.category(item.id) != Category.ARMOR) return;
        double before = item.dura == null ? catalog.durability(item.id) : item.dura;
        if (before > 0) item.dura = Math.max(0, before - points * catalog.armorWear() * factor);
    }

    public @Nullable ItemRecord at(int slot) { return slots.get(slot); }

    private void reserveStock(ItemRecord item) {
        if (item.amount > 0) protectedStock.merge(item.id, (long) item.amount, Math::addExact);
        if (item.hasContents()) item.contents.forEach(this::reserveStock);
    }

    /** A public handoff cannot settle an insurance ticket, a private UID or a deployment debt. */
    private boolean ordinary(ItemRecord item) {
        if (item.id == null || !catalog.known(item.id) || item.amount < 1 || item.amount > catalog.stack(item.id)
                || item.uid != null || item.insured != null || item.insuredAs != null || item.extraJson != null
                || item.isKit() || item.isTest() || item.hasContents() || hasAdditions(item)) return false;
        if (item.dura != null && (!Double.isFinite(item.dura) || item.dura < 0 || item.dura > catalog.durability(item.id))) return false;
        return catalog.category(item.id) != Category.WEAPON && catalog.category(item.id) != Category.MELEE;
    }

    /** The virtual cursor represents at most one ordinary, unbound stack. */
    boolean draggable(ItemRecord item) {
        return raid && ordinary(item) && divisible(item) && catalog.stack(item.id) > 1
                && catalog.durability(item.id) == 0 && item.amount <= 99 && wear(item) < 0;
    }

    boolean shareable(int slot, ItemRecord item) {
        if (protectedStock == null || slot < 0 || slot >= PACK || item == null || at(slot) != item
                || !ordinary(item) || !fits(slot, item)) return false;
        long reserved = protectedStock.getOrDefault(item.id, 0L);
        if (reserved == 0) return true;
        // No substitution of a lower-condition item, free supply, trial or insured stack.
        if (!divisible(item) || catalog.durability(item.id) > 0) return false;
        for (var other : slots.values()) {
            if (other != item && canMerge(item, other) && ordinary(other)) reserved -= other.amount;
        }
        for (var other : secure) {
            if (canMerge(item, other) && ordinary(other)) reserved -= other.amount;
        }
        return reserved <= 0;
    }

    public @Nullable GroundPack wornPack() {
        return protectedStock != null && at(PACK) != null ? new GroundPack(this) : null;
    }

    // Several individually eligible stacks might rely on one another to satisfy the same
    // departure reserve. Require zero debt for each id in the entire outgoing parcel.
    boolean publicPackItem(ItemRecord item) {
        return protectedStock != null && ordinary(item) && !protectedStock.containsKey(item.id);
    }

    boolean leavePack(GroundPack pack) {
        if (protectedStock == null || !pack.matches(this) || !validCarriers(PACK, -1, -1)) return false;
        var ids = new HashSet<String>();
        secureReturns.forEach(item -> rememberIds(item, ids));
        privatePacks.forEach(other -> other.forEach(item -> rememberIds(item, ids)));
        var worn = slots.subMap(18, true, PACK, true);
        for (var item : worn.values()) {
            if (!validTree(item, ids) || pack.shared() && !publicPackItem(item)) return false;
        }
        if (!pack.shared()) privatePacks.add(pack);
        worn.clear();
        return true;
    }

    boolean ownsPack(GroundPack pack) { return privatePacks.contains(pack); }

    boolean receivePack(GroundPack pack, Map<Integer, CrateKeys.Cell> cells) {
        if (protectedStock == null || !pack.shared() && !ownsPack(pack)
                || !slots.subMap(18, true, PACK, true).isEmpty()) return false;
        var ids = new HashSet<String>();
        slots.values().forEach(item -> rememberIds(item, ids));
        secure.forEach(item -> rememberIds(item, ids));
        mailbox().forEach(item -> rememberIds(item, ids));
        for (var cell : cells.values()) {
            var item = cell.record();
            if (item == null || !cell.matches(item) || !validTree(item, ids)) return false;
        }
        // The original legal slot layout was checked at removal. Preserve gaps and identities.
        cells.forEach((slot, cell) -> slots.put(slot, cell.record()));
        privatePacks.remove(pack);
        return true;
    }

    /** Settlement can insure abandoned gear without also publishing it in the player's remains. */
    public List<ItemRecord> abandonedGear() {
        if (privatePacks.isEmpty()) return List.of();
        var records = new ArrayList<ItemRecord>();
        privatePacks.forEach(pack -> pack.forEach(item -> records.add(item.copy())));
        return records;
    }

    public List<ItemRecord> stash() { return List.copyOf(stash); }
    public List<ItemRecord> secure() { return List.copyOf(secure); }
    public List<ItemRecord> mailbox() {
        if (secureReturns.isEmpty()) return List.copyOf(mailbox);
        var all = new ArrayList<>(mailbox);
        all.addAll(secureReturns);
        return List.copyOf(all);
    }
    public void arrival(ItemRecord item) {
        if (raid) throw new IllegalStateException("Cannot deliver in raid");
        mailbox.add(item.copy());
    }
    public int stashLimit() { return stashLimit; }
    public int secureLimit() { return secureLimit; }
    public int secureUsed() {
        long cells = 0;
        for (var item : secure) {
            if (item.amount > catalog.stack(item.id) && catalog.known(item.id)) {
                // An old quantity may exceed today's stack size and even overflow int cell math.
                int size = catalog.secureCells(new ItemRecord(item.id, 1));
                cells += (long) size * Math.ceilDiv(item.amount, catalog.secureStack(item.id));
            } else cells += catalog.secureCells(item);
            if (cells >= Integer.MAX_VALUE) return Integer.MAX_VALUE;
        }
        return (int) cells;
    }
    public int stashUsed() { return stash.stream().mapToInt(ItemRecord::footprint).sum(); }
    public int used() { return slots.headMap(PACK).size(); }
    public int capacity() { return 7 + capacity(RIG) + capacity(PACK); }

    public boolean packed(int slot) {
        if (slot != PACK && slot != RIG) return false;
        return !slots.subMap(slot == RIG ? 9 : 18, slot == RIG ? 18 : PACK).isEmpty();
    }

    public int capacity(int slot) {
        ItemRecord item = slots.get(slot);
        if (item == null || wear(item) != slot) return 0;
        return Math.clamp(catalog.slots(item.id), 0, slot == RIG ? 9 : 18);
    }

    private int wear(ItemRecord item) {
        return switch (catalog.category(item.id)) {
            case HELMET -> HEAD;
            case ARMOR -> ARMOR;
            case RIG -> RIG;
            case BACKPACK -> PACK;
            default -> -1;
        };
    }

    public boolean unlocked(int slot) {
        if (slot < 0 || slot > HEAD || slot == KNIFE || slot == TERMINAL) return false;
        if (slot < 9 || slot >= PACK) return true;
        return slot < 18 ? slot < 9 + capacity(RIG) : slot < 18 + capacity(PACK);
    }

    private boolean fits(int slot, ItemRecord item) {
        if (!unlocked(slot) || !catalog.known(item.id) || item.amount < 1 || item.amount > catalog.stack(item.id)) return false;
        Category category = catalog.category(item.id);
        if (category == Category.MELEE) return false;
        if (slot >= PACK) return slot == wear(item);
        if (slot < 2) return category == Category.WEAPON;
        return slot >= 18 || (category != Category.WEAPON && wear(item) < 0);
    }

    /** Keep legal positions stable before routing legacy items, including the old slot-2 starter. */
    private void normalize() {
        List<ItemRecord> displaced = new ArrayList<>();
        for (int slot : List.copyOf(slots.keySet()).reversed()) {
            ItemRecord item = slots.get(slot);
            if (!fits(slot, item)) displaced.add(slots.remove(slot));
            else if (slot >= PACK && item.hasContents()) {
                displaced.addAll(item.contents);
                item.contents = null;
            }
        }
        for (ItemRecord item : displaced) {
            if (!accept(item, -1)) mailbox.add(item);
        }
    }

    private void copyHome(List<ItemRecord> source, List<ItemRecord> dest) {
        for (ItemRecord item : source) {
            ItemRecord kept = persistent(item);
            if (kept != null) dest.add(kept);
        }
    }

    private @Nullable ItemRecord persistent(ItemRecord item) {
        if (item.isTest()) return null;
        if (catalog.category(item.id) == Category.MELEE) {
            // Legacy physical knives represent an unlock. Never turn a trial item into one.
            if (!item.id.equals("knife_starter")) unlocked.add(item.id);
            return null;
        }
        ItemRecord kept = item.copy();
        kept.uninsure();
        if (kept.hasContents()) {
            kept.contents = new ArrayList<>();
            copyHome(item.contents, kept.contents);
            if (kept.contents.isEmpty()) kept.contents = null;
        }
        return kept;
    }

    private List<Integer> route(ItemRecord item, int held) {
        List<Integer> result = new ArrayList<>();
        int wear = wear(item);
        if (wear >= 0 && !slots.containsKey(wear)) result.add(wear);
        Category category = catalog.category(item.id);
        // Common supplies prefer pockets, then rig. Other small items fill the pack first.
        int[] starts = quick(category) ? new int[]{3, 9, 18} : new int[]{0, 18, 9, 3};
        for (int start : starts) {
            int end = switch (start) { case 0 -> 2; case 3 -> 8; case 9 -> 18; default -> 36; };
            for (int i = start; i < end; i++) if (i != held && fits(i, item)) result.add(i);
        }
        if (!slots.containsKey(held) && fits(held, item)) result.add(held);
        return result;
    }

    /** Respect the requested position first, then route old layouts through normal carry rules. */
    public boolean placePreset(int slot, ItemRecord item) {
        if (raid || item.isTest() || item.hasContents() || !unlocked(slot)) return false;
        // Presets validate UIDs but may already have cut a portion from an untagged record.
        // Even a one-unit portion can carry the entire additive value of its source.
        if (item.uid == null && (hasAdditions(item) || item.dura != null && catalog.stack(item.id) > 1)) return false;
        if (!slots.containsKey(slot) && fits(slot, item)) {
            slots.put(slot, item.copy());
            return true;
        }
        return accept(item, -1);
    }

    /** A failed pickup must not partially top up the player while leaving the whole stack in the crate. */
    public boolean accept(ItemRecord source, int held) {
        return carry(source, held, Remainder.REJECT) > 0;
    }

    /** Trader deliveries use open carry cells first, then one stash cell for any remainder. */
    public boolean deliver(ItemRecord source) {
        return !raid && catalog.category(source.id) != Category.MELEE && carry(source, -1, Remainder.STASH) > 0;
    }

    private enum Remainder { REJECT, STASH, PARTIAL }

    private static boolean hasAdditions(ItemRecord item) {
        return item.ammo != null || item.ammoType != null || item.optic != null
                || item.attach != null && !item.attach.isEmpty();
    }

    // Copying a record to split its amount can also duplicate an identity or a one-off value.
    // Unknown extensions cannot safely be assumed to apply to every unit in the stack.
    public static boolean divisible(ItemRecord item) {
        return item.uid == null && !hasAdditions(item) && item.dura == null && !item.hasContents()
                && item.insured == null && item.insuredAs == null && item.extraJson == null;
    }

    static boolean canMerge(ItemRecord a, ItemRecord b) {
        return a.amount > 0 && b.amount > 0 && divisible(a) && divisible(b) && a.stacksWith(b);
    }

    private boolean quarantined(ItemRecord item) {
        return item.amount <= 0 || item.amount > catalog.stack(item.id) && !divisible(item);
    }

    /** A search click may fill a partial carry stack. The crate owns the original record
     * and removes exactly the number of units committed here. */
    int pickUp(ItemRecord source, int held) {
        return raid && !conflictingUid(source.uid) ? carry(source, held, Remainder.PARTIAL) : 0;
    }

    /** Only the requested carry cell participates. A partial merge leaves the rest in the crate. */
    record KeyMove(int count, ItemRecord carried, @Nullable ItemRecord returned) {}

    /** Plan an exact carry destination before the crate commits its side of the transfer. */
    @Nullable KeyMove planCell(int key, ItemRecord source, int amount, boolean acceptsHandoff) {
        if (!raid || key < 0 || key >= PACK || !fits(key, source) || source.hasContents()
                || amount < 1 || amount > source.amount || amount < source.amount && !divisible(source)) return null;
        if (source.uid != null && (source.amount != 1 || conflictingUid(source.uid))) return null;
        var old = slots.get(key);
        if (old == null) {
            var carried = source.copy();
            carried.amount = amount;
            return new KeyMove(amount, carried, null);
        }
        if (canMerge(old, source) && old.amount < catalog.stack(old.id)) {
            int moved = Math.min(amount, catalog.stack(old.id) - old.amount);
            var combined = old.copy();
            combined.amount += moved;
            return new KeyMove(moved, combined, null);
        }
        if (amount != source.amount || !acceptsHandoff || !shareable(key, old)) return null;
        return new KeyMove(source.amount, source.copy(), old.copy());
    }

    int applyKey(int key, KeyMove move) {
        slots.put(key, move.carried());
        return move.count();
    }

    /** A partial cursor move may fill an empty cell or top up a compatible stack, never swap. */
    boolean placeCarry(int from, int to, int amount) {
        var item = at(from);
        if (!raid || from == to || from < 0 || from >= PACK || to < 0 || to >= PACK
                || item == null || item.hasContents() || !fits(from, item) || !fits(to, item)
                || amount < 1 || amount > item.amount) return false;
        var old = at(to);
        if (old != null && (old.hasContents() || !fits(to, old))) return false;
        if (amount == item.amount) return move(from, to);
        if (!divisible(item) || old != null && !canMerge(item, old)) return false;
        int filled = old == null ? 0 : old.amount;
        int moved = Math.min(amount, catalog.stack(item.id) - filled);
        if (moved <= 0) return false;
        var part = item.copy();
        part.amount = filled + moved;
        if (!consume(from, item, moved)) return false;
        slots.put(to, part);
        return true;
    }

    /** Vanilla number keys exchange the two player cells, even for compatible stacks. */
    boolean swapKey(int from, int key) {
        if (!raid || from < 0 || from >= PACK || key < 0 || key > 8 || from == key
                || !unlocked(from) || !unlocked(key)) return false;
        var a = slots.get(from);
        var b = slots.get(key);
        if (a == null && b == null || a != null && (a.hasContents() || !fits(key, a))
                || b != null && (b.hasContents() || !fits(from, b))) return false;
        if (b == null) slots.remove(from); else slots.put(from, b);
        if (a == null) slots.remove(key); else slots.put(key, a);
        return true;
    }

    /** Stage merges before committing. A partial source keeps its own unaccepted units. */
    private int carry(ItemRecord source, int held, Remainder remainder) {
        return carry(source, held, remainder, slots);
    }

    // A stash trade has the same checked slot layout but its own copy-on-write map.
    private int carry(ItemRecord source, int held, Remainder remainder, Map<Integer, ItemRecord> destination) {
        if (!catalog.known(source.id) || source.amount < 1 || source.amount > catalog.stack(source.id)
                || (!raid && source.isTest()) || source.hasContents()) return 0;
        List<Integer> route = route(source, held);
        var changes = new TreeMap<Integer, ItemRecord>();
        ItemRecord rest = source.copy();
        for (int target : route) {
            ItemRecord old = destination.get(target);
            if (old == null || !canMerge(old, rest)) continue;
            int amount = Math.min(catalog.stack(rest.id) - old.amount, rest.amount);
            if (amount <= 0) continue;
            ItemRecord merged = old.copy();
            merged.amount += amount;
            rest.amount -= amount;
            changes.put(target, merged);
            if (rest.amount == 0) break;
        }
        int moved = source.amount;
        if (rest.amount > 0) {
            int target = route.stream().filter(slot -> !destination.containsKey(slot)).findFirst().orElse(-1);
            if (target >= 0) changes.put(target, rest);
            else if (remainder == Remainder.STASH && stashUsed() < stashLimit) stash.add(rest);
            else if (remainder == Remainder.PARTIAL) moved -= rest.amount;
            else return 0;
        }
        destination.putAll(changes);
        return moved;
    }

    /** Moving a worn container also moves its open cells, with no hidden second copy. */
    /** Only consume from the exact slot the action started with, never from a replacement stack. */
    public boolean consume(int slot, ItemRecord expected, int amount) {
        if (amount <= 0 || slot < 0 || slot >= PACK || expected == null || expected != at(slot)
                || expected.amount < amount) return false;
        if (amount == expected.amount) remove(slot);
        else expected.amount -= amount;
        return true;
    }

    private @Nullable ItemRecord remove(int slot) {
        ItemRecord item = slots.remove(slot);
        if (item != null && (slot == PACK || slot == RIG)) {
            List<ItemRecord> packed = new ArrayList<>();
            int start = slot == RIG ? 9 : 18;
            for (int i = start; i < (slot == RIG ? 18 : 36); i++) {
                ItemRecord child = slots.remove(i);
                if (child != null) packed.add(child);
            }
            item = item.copy();
            item.contents = packed.isEmpty() ? null : packed;
        }
        return item;
    }

    private boolean put(int slot, @Nullable ItemRecord item) {
        if (item == null) return true;
        if (!fits(slot, item)) return false;
        // Contents can only be unpacked into the matching carrier's own cells.
        if (item.hasContents() && (slot != RIG && slot != PACK || item.contents.size() > catalog.slots(item.id))) return false;
        if (!item.hasContents()) {
            slots.put(slot, item);
            return true;
        }
        ItemRecord worn = item.copy();
        worn.contents = null;
        slots.put(slot, worn);
        int target = slot == RIG ? 9 : 18;
        for (ItemRecord child : item.contents) {
            if (target >= (slot == RIG ? 18 : PACK) || !fits(target, child) || slots.containsKey(target)) return false;
            slots.put(target++, child);
        }
        return true;
    }

    public boolean move(int from, int to) {
        if (from == to || !unlocked(from) || !unlocked(to) || !slots.containsKey(from)) return false;
        // A pack cannot be moved into a cell that disappears when it is removed.
        if ((from == PACK && to >= 18 && to < PACK) || (to == PACK && from >= 18 && from < PACK)
                || (from == RIG && to >= 9 && to < 18) || (to == RIG && from >= 9 && from < 18)) return false;
        if (!raid) {
            if ((from == PACK || from == RIG) && !validCarriers(from, -1, to)) return false;
            if ((to == PACK || to == RIG) && !validCarriers(to, -1, from)) return false;
        }
        var before = new TreeMap<>(slots);
        ItemRecord a = remove(from);
        ItemRecord b = remove(to);
        if (b != null && canMerge(a, b) && b.amount < catalog.stack(a.id)) {
            int count = Math.min(a.amount, catalog.stack(a.id) - b.amount);
            ItemRecord merged = b.copy();
            merged.amount += count;
            slots.put(to, merged);
            if (count < a.amount) {
                ItemRecord left = a.copy();
                left.amount -= count;
                slots.put(from, left);
            }
            return true;
        }
        if (put(to, a) && put(from, b)) return true;
        slots.clear();
        slots.putAll(before);
        return false;
    }

    private static boolean quick(Category category) {
        return category == Category.AMMO || category == Category.MEDICAL || category == Category.THROWABLE;
    }

    /** Repack just the open cells. A rejected layout leaves even partially merged stacks intact. */
    public int tidy() {
        var cells = slots.subMap(9, PACK);
        var merged = new ArrayList<ItemRecord>();
        // Read each category's preferred zone first. Otherwise equal stacks that overflow into
        // the rig would swap places on every click, including individually numbered records.
        for (boolean preferred : new boolean[]{true, false}) {
            for (var entry : cells.entrySet()) {
                var item = entry.getValue();
                boolean inRig = entry.getKey() < 18;
                boolean inPreferredZone = inRig == quick(catalog.category(item.id));
                if (inPreferredZone != preferred) continue;
                if (!fits(entry.getKey(), item)) return -1;
                if (!divisible(item)) {
                    merged.add(item);
                    continue;
                }
                var left = item.copy();
                merge(merged, left);
                if (left.amount > 0) merged.add(left.amount == item.amount ? item : left);
            }
        }
        try {
            merged.sort(Comparator.comparing((ItemRecord item) -> catalog.category(item.id))
                    .thenComparing(item -> LootCatalog.Rarity.valueOf(catalog.quality(item.id)), Comparator.reverseOrder())
                    .thenComparing(Comparator.comparingLong(catalog::gearValue).reversed()));
        } catch (ArithmeticException invalid) {
            return -1;
        }
        var ordered = new TreeMap<Integer, ItemRecord>();
        for (var item : merged) {
            int target = route(item, -1).stream().filter(i -> i >= 9 && i < PACK && !ordered.containsKey(i))
                    .findFirst().orElse(-1);
            if (target < 0) return -1;
            ordered.put(target, item);
        }
        int freed = cells.size() - ordered.size();
        cells.clear();
        cells.putAll(ordered);
        return freed;
    }

    public record Deposit(int moved, int remaining) {}

    /** Shift matches the displayed item id, but only compatible records can share a stack.
     * Work in slot order, stopping at the first remainder. Worn containers stay equipped. */
    public Deposit depositCarry(int slot, boolean matching) {
        var selected = slots.get(slot);
        if (raid || slot < 0 || slot >= PACK || selected == null || !fits(slot, selected)) return new Deposit(0, 0);
        var source = new TreeMap<Integer, ItemRecord>();
        var ids = new HashSet<String>();
        for (var item : stash) rememberIds(item, ids);
        for (var item : secure) rememberIds(item, ids);
        for (var item : mailbox) rememberIds(item, ids);
        slots.forEach((key, item) -> {
            if (key == slot || matching && key < PACK && selected.id.equals(item.id)) source.put(key, item);
            else rememberIds(item, ids);
        });
        int total = 0;
        for (var entry : source.entrySet()) {
            var item = entry.getValue();
            if (!fits(entry.getKey(), item) || !claimable(item, ids)) return new Deposit(0, 0);
            total += item.amount;
        }
        var updated = new ArrayList<>(stash);
        var carried = new TreeMap<>(slots);
        long space = (long) stashLimit - stashUsed();
        int moved = 0;
        for (var entry : source.entrySet()) {
            var item = entry.getValue();
            var left = item.copy();
            merge(updated, left);
            int footprint = left.amount > 0 ? left.footprint() : 0;
            if (footprint > 0 && footprint > space) {
                // Even a full stash can accept the top-up. Leave the rest in its own cell.
                if (left.amount != item.amount) carried.put(entry.getKey(), left);
                moved += item.amount - left.amount;
                break;
            }
            if (left.amount > 0) {
                updated.add(left);
                space -= footprint;
            }
            carried.remove(entry.getKey());
            moved += item.amount;
        }
        if (moved > 0) {
            slots.clear();
            slots.putAll(carried);
            stash.clear();
            stash.addAll(updated);
        }
        return new Deposit(moved, total - moved);
    }

    public boolean deposit(int slot) {
        if (slot < PACK) return depositCarry(slot, false).moved() > 0;
        if (raid || !slots.containsKey(slot)) return false;
        if ((slot == PACK || slot == RIG) && !validCarriers(slot, -1, -1)) return false;
        var before = new TreeMap<>(slots);
        ItemRecord record = remove(slot);
        if (store(record, -1)) return true;
        slots.putAll(before);
        return false;
    }

    /** The outgoing stash stack frees its cells in the same transaction as a gear swap. */
    private boolean store(ItemRecord item, int replace) {
        if (quarantined(item)) return false;
        int available = stashLimit - stashUsed() + (replace < 0 ? 0 : stash.get(replace).footprint());
        ItemRecord left = item.copy();
        var updated = new ArrayList<>(stash);
        if (replace >= 0) updated.remove(replace);
        merge(updated, left);
        if (left.amount > 0) {
            if (left.footprint() > available) return false;
            updated.add(left);
        }
        stash.clear();
        stash.addAll(updated);
        return true;
    }

    // The stash may be a shallow transaction draft. Replace records instead of editing shared stacks.
    private void merge(List<ItemRecord> updated, ItemRecord left) {
        for (int i = 0; i < updated.size(); i++) {
            ItemRecord old = updated.get(i);
            if (!canMerge(old, left)) continue;
            int count = Math.min(left.amount, catalog.stack(left.id) - old.amount);
            if (count <= 0) continue;
            ItemRecord merged = old.copy();
            merged.amount += count;
            updated.set(i, merged);
            left.amount -= count;
            if (left.amount == 0) break;
        }
    }

    // Check both trees before packing removes any cells. The incoming and outgoing IDs must
    // be distinct from each other and from items which will stay in their existing stores.
    private boolean validCarriers(int slot, int incoming, int otherSlot) {
        var ids = new HashSet<String>();
        int start = slot == RIG ? 9 : 18;
        int end = slot == RIG ? 18 : PACK;
        for (var entry : slots.entrySet()) {
            int key = entry.getKey();
            if (key != slot && key != otherSlot && (key < start || key >= end)) rememberIds(entry.getValue(), ids);
        }
        for (int i = 0; i < stash.size(); i++) if (i != incoming) rememberIds(stash.get(i), ids);
        for (var item : secure) rememberIds(item, ids);
        for (var item : mailbox) rememberIds(item, ids);
        if (incoming >= 0 && !validTree(stash.get(incoming), ids)) return false;
        if (otherSlot >= 0 && slots.containsKey(otherSlot) && !validTree(slots.get(otherSlot), ids)) return false;
        var worn = slots.get(slot);
        if (worn != null && (worn.hasContents() || !fits(slot, worn) || !validTree(worn, ids))) return false;
        for (var entry : slots.subMap(start, end).entrySet()) {
            if (!fits(entry.getKey(), entry.getValue()) || !validTree(entry.getValue(), ids)) return false;
        }
        return true;
    }

    private boolean validTree(ItemRecord item, Set<String> ids) {
        if (item.id == null || !catalog.known(item.id) || item.isTest() || item.amount < 1 || item.amount > catalog.stack(item.id)
                || item.uid != null && (item.uid.isBlank() || !ids.add(item.uid))) return false;
        if (!item.hasContents()) return true;
        int carrier = wear(item);
        if (carrier != PACK && carrier != RIG || item.contents.size() > Math.min(catalog.slots(item.id), carrier == RIG ? 9 : 18)) {
            return false;
        }
        // A stored inner container keeps its own capacity and zone rules, independent of
        // the equipment currently worn by the player.
        for (var child : item.contents) {
            if (!validTree(child, ids) || carrier == RIG && (wear(child) >= 0 || catalog.category(child.id) == Category.WEAPON)) {
                return false;
            }
        }
        return true;
    }

    /** A stash click may split only an ordinary, unbound stack. Keep legacy oversized
     * records eligible, but never move more than one legal stack per click. */
    public boolean canSplitStash(ItemRecord item) {
        return !raid && item.amount > 1 && item.id != null && catalog.known(item.id) && catalog.stack(item.id) > 1
                && wear(item) < 0 && !item.isKit() && !item.isTest() && divisible(item);
    }

    /** Apply only the selected stash debit and the matching carry credits to a private
     * lobby trade draft. All unselected records stay untouched, even on legacy profiles. */
    public int withdrawStack(Profile draft, int index) {
        if (raid || draft.activeRaid != null || draft.deployment != null || index < 0 || index >= draft.stash.size()) return 0;
        if (!canSplitStash(draft.stash.get(index))) return 0;
        return withdrawUnits(draft.stash, draft.loadout, index);
    }

    private int withdrawUnits(List<ItemRecord> stock, Map<Integer, ItemRecord> destination, int index) {
        var item = stock.get(index);
        ItemRecord part = item.copy();
        part.amount = Math.min(part.amount, catalog.stack(item.id));
        int moved = carry(part, -1, canSplitStash(item) ? Remainder.PARTIAL : Remainder.REJECT, destination);
        if (moved == 0) return 0;
        if (moved == item.amount) stock.remove(index);
        else {
            ItemRecord left = item.copy();
            left.amount -= moved;
            stock.set(index, left);
        }
        return moved;
    }

    public boolean withdraw(int index, boolean equip) {
        if (raid || index < 0 || index >= stash.size()) return false;
        ItemRecord item = stash.get(index);
        if (quarantined(item)) return false;
        int slot = wear(item);
        if ((slot == PACK || slot == RIG) && !validCarriers(slot, index, -1)) return false;
        if (slot >= 0 && (equip || item.hasContents() || !slots.containsKey(slot))) {
            var before = new TreeMap<>(slots);
            ItemRecord old = remove(slot);
            if (!put(slot, item) || (old != null && !store(old, index))) {
                slots.clear();
                slots.putAll(before);
                return false;
            }
            if (old == null) stash.remove(index);
            return true;
        }
        return withdrawUnits(stash, slots, index) > 0 || slot >= 0 && !equip && withdraw(index, true);
    }

    public enum MailStop { NONE, FULL, INVALID }
    public record MailClaim(int claimed, int remaining, MailStop stop) {}

    public boolean claim(int index) {
        return moveMail(stash, mailbox, slots.values(), secure, index).claimed() == 1;
    }

    /** A null index requests the oldest possible prefix. Only the two draft lists are changed. */
    public MailClaim claimMailbox(Profile draft, @Nullable Integer index) {
        if (draft.activeRaid != null || draft.deployment != null || draft.stashCapacity != stashLimit) {
            return new MailClaim(0, draft.mailbox.size(), MailStop.INVALID);
        }
        return moveMail(draft.stash, draft.mailbox, draft.loadout.values(), draft.secure, index);
    }

    private MailClaim moveMail(List<ItemRecord> target, List<ItemRecord> source, Iterable<ItemRecord> loadout,
                               List<ItemRecord> secured, @Nullable Integer index) {
        if (raid || index != null && (index < 0 || index >= source.size())) {
            return new MailClaim(0, source.size(), MailStop.INVALID);
        }
        int first = index == null ? 0 : index;
        int end = index == null ? source.size() : first + 1;
        int moved = 0;
        MailStop stop = MailStop.NONE;
        // An earlier delivery can leave the stash between claims. Rebuild ownership
        // from the same snapshot as the mailbox, including worn gear and packed items.
        var uids = new HashSet<String>();
        for (var stored : target) rememberIds(stored, uids);
        for (var carried : loadout) rememberIds(carried, uids);
        for (var kept : secured) rememberIds(kept, uids);
        for (int i = first; i < end; i++) {
            ItemRecord item = source.get(i);
            if (!claimable(item, uids)) {
                stop = MailStop.INVALID;
                break;
            }
            if (!storeMail(target, item, index == null)) {
                stop = MailStop.FULL;
                break;
            }
            moved++;
        }
        if (moved != 0) source.subList(first, first + moved).clear();
        return new MailClaim(moved, source.size(), stop);
    }

    private static void rememberIds(ItemRecord item, Set<String> uids) {
        if (item.uid != null) uids.add(item.uid);
        if (item.hasContents()) for (var child : item.contents) rememberIds(child, uids);
    }

    private boolean claimable(ItemRecord item, Set<String> uids) {
        if (item == null || item.id == null || item.id.isBlank() || item.amount <= 0 || item.isTest()
                || item.uid != null && !uids.add(item.uid)) return false;
        // Unknown ids have no reliable stack limit. Keep the complete opaque record like Paper.
        if (catalog.known(item.id) && quarantined(item)) return false;
        if (item.hasContents()) for (var child : item.contents) if (!claimable(child, uids)) return false;
        return true;
    }

    /** Do not commit even the top-ups unless the complete original mailbox entry fits. */
    private boolean storeMail(List<ItemRecord> target, ItemRecord item, boolean bulk) {
        long available = stashLimit - target.stream().mapToLong(ItemRecord::footprint).sum();
        // Paper checks the original footprint before bulk delivery. A single click can
        // still fill an existing stack without needing another cell, as before.
        if (available < 0 || bulk && item.footprint() > available) return false;
        if (!catalog.known(item.id) || !divisible(item)) {
            if (item.footprint() > available) return false;
            target.add(item.copy());
            return true;
        }
        var updated = new ArrayList<>(target);
        ItemRecord left = item.copy();
        merge(updated, left);
        int max = catalog.stack(item.id);
        // Check even very large legacy quantities before allocating any split records.
        if (Math.ceilDiv(left.amount, max) > Math.min(available, Capacity.MAX_STASH)) return false;
        while (left.amount > 0) {
            ItemRecord part = left.copy();
            part.amount = Math.min(left.amount, max);
            updated.add(part);
            left.amount -= part.amount;
        }
        target.clear();
        target.addAll(updated);
        return true;
    }

    public boolean protect(int slot) {
        ItemRecord item = slots.get(slot);
        if (item == null) return false;
        int moved = storeSecure(item);
        if (moved == 0) return false;
        if (moved == item.amount) slots.remove(slot);
        else {
            ItemRecord remaining = item.copy();
            remaining.amount -= moved;
            slots.put(slot, remaining);
        }
        return true;
    }

    /**
     * Commit the destination side of a validated, revealed raid pickup. The caller must
     * consume exactly the returned quantity from the same offer on this game tick. The
     * source is never mutated or retained. Zero leaves both sides unchanged.
     */
    public int protectFromCrate(@Nullable ItemRecord source) {
        if (!raid || source == null || conflictingUid(source.uid)) return 0;
        return storeSecure(source);
    }

    // Check external pickups before any destination changes. A private pack still owns its
    // identifiers until retrieved or settled, including gear that may be returned by insurance.
    private boolean conflictingUid(@Nullable String uid) {
        if (uid == null) return false;
        if (uid.isBlank() || containsUid(secure, uid) || containsUid(slots.values(), uid)
                || containsUid(mailbox, uid) || containsUid(secureReturns, uid)) return true;
        for (var pack : privatePacks) if (pack.containsUid(uid)) return true;
        return false;
    }

    static boolean containsUid(ItemRecord record, String uid) {
        return uid.equals(record.uid) || record.hasContents() && containsUid(record.contents, uid);
    }

    private static boolean containsUid(Iterable<ItemRecord> records, String uid) {
        for (ItemRecord record : records) if (containsUid(record, uid)) return true;
        return false;
    }

    private int storeSecure(ItemRecord item) {
        if (item.id == null || !catalog.known(item.id) || item.amount <= 0 || item.isTest() || item.hasContents()
                || wear(item) >= 0 || catalog.category(item.id) == Category.WEAPON
                || catalog.category(item.id) == Category.MELEE) return 0;
        int free = secureLimit - secureUsed();
        if (free < 0) return 0;
        // Paper fills paid-for cells first, then starts one record per secure stack.
        int unit = catalog.secureStack(item.id);
        int max = catalog.stack(item.id);
        // Even an untagged singleton must not become multiple independent items.
        if (item.amount > unit && (max == 1 || !divisible(item))) return 0;
        int left = item.amount;
        for (int i = 0; i < secure.size() && left > 0; i++) {
            ItemRecord held = secure.get(i);
            if (!canMerge(held, item)) continue;
            int room = Math.min(max, Math.ceilDiv(held.amount, unit) * unit) - held.amount;
            if (room <= 0) continue;
            ItemRecord merged = held.copy();
            merged.amount += Math.min(left, room);
            left -= merged.amount - held.amount;
            secure.set(i, merged);
        }
        while (left > 0 && free > 0) {
            ItemRecord part = item.copy();
            part.amount = Math.min(left, unit);
            int cells = catalog.secureCells(part);
            if (cells > free) break;
            secure.add(part);
            free -= cells;
            left -= part.amount;
        }
        return item.amount - left;
    }

    public boolean unprotect(int index) {
        return index >= 0 && index < secure.size() && unprotect(index, secure.get(index));
    }

    /** An unknown or indivisible legacy record cannot be rebuilt as a normal carried stack. */
    public boolean secureToMailbox(ItemRecord item) {
        return !catalog.known(item.id) || item.hasContents() || quarantined(item);
    }

    /** Bind the click to the displayed record, including after a partial take or index shift. */
    public boolean unprotect(int index, ItemRecord expected) {
        if (index < 0 || index >= secure.size() || secure.get(index) != expected || expected.isTest()) return false;
        if (secureToMailbox(expected)) {
            (raid ? secureReturns : mailbox).add(expected.copy());
            secure.remove(index);
            return true;
        }
        ItemRecord stack = expected.copy();
        stack.amount = Math.min(expected.amount, catalog.stack(expected.id));
        int moved = carry(stack, -1, Remainder.PARTIAL);
        if (moved == 0) return false;
        if (moved == expected.amount) secure.remove(index);
        else {
            ItemRecord left = expected.copy();
            left.amount -= moved;
            secure.set(index, left);
        }
        return true;
    }

    public void saveLobby(Profile p) {
        if (raid || p.activeRaid != null) throw new IllegalStateException("Cannot save a raid as a lobby loadout");
        p.knives.addAll(unlocked);
        p.loadout = new TreeMap<>(slots);
        p.secure = new ArrayList<>(secure);
        p.stash = new ArrayList<>(stash);
        p.mailbox = new ArrayList<>(mailbox);
    }

    /** Match the departure valuation without including the stash, mailbox or secure slots. */
    public long equippedValue() { return appraisal(slots.values()); }

    private long appraisal(Iterable<ItemRecord> records) {
        long value = 0;
        for (ItemRecord item : records) value = Math.addExact(value, catalog.gearValue(item));
        return value;
    }

    /** The safe container contributes to profit but is neither qualifying gear nor a death loss. */
    public record Haul(long gear, long profit, long lost) {
        /** A loss affects ranking but never takes back value credited for earlier raids. */
        public long extractedValue() { return Math.max(0, profit); }
    }

    public Haul settle(Profile p, boolean extracted) {
        return settle(p, extracted, () -> 0L);
    }

    /** Value foreign gear only after routing overflow, before any profit consumer sees the haul. */
    public Haul settle(Profile p, boolean extracted, java.util.function.LongSupplier handed) {
        if (!raid || p.activeRaid == null) throw new IllegalStateException("No active deployment");
        p.secure = new ArrayList<>();
        copyHome(secure, p.secure);
        copyHome(secureReturns, p.mailbox);
        p.loadout = new TreeMap<>();
        long profit = 0;
        if (extracted) {
            // Removing a borrowed carrier may leave real items in now locked slots.
            slots.values().removeIf(ItemRecord::isTest);
            normalize();
            slots.forEach((slot, item) -> p.loadout.put(slot, persistent(item)));
            copyHome(mailbox, p.mailbox);
            p.addStat("extracts", 1);
            long out = Math.addExact(appraisal(p.loadout.values()), appraisal(p.secure));
            long kept = Math.subtractExact(Math.addExact(out, appraisal(mailbox())), handed.getAsLong());
            profit = Math.subtractExact(kept, Math.addExact(initialGear, initialSecure));
        } else p.addStat("deaths", 1);
        var haul = new Haul(initialGear, profit, extracted ? 0 : appraisal(slots.values()));
        if (extracted) p.addStat("extracted_value", haul.extractedValue());
        p.luck.deployed = null;
        p.leaveRaid();
        return haul;
    }
}
