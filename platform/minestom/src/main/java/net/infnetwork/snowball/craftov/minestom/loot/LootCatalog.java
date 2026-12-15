package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.core.luck.LuckRules;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.random.RandomGenerator;

/** Shared container rolls and one-time starter supplies from the bundled Paper tables. */
public final class LootCatalog {
    /** Display and interaction dimensions from the same definition used to roll the contents. */
    public record Container(String name, String model, float width, float height, float scale) {}

    // Paper weights use EnumMap iteration order even when the YAML lists categories differently.
    public enum Category {
        WEAPON, AMMO, HELMET, ARMOR, RIG, BACKPACK, MEDICAL, THROWABLE, KEY, VALUABLE,
        COLLECTIBLE, SPECIAL, ATTACHMENT, MELEE
    }

    enum Rarity { WHITE, GREEN, BLUE, PURPLE, GOLD, RED }

    private record Item(String id, String name, String model, long value, int stack, Category category,
                        Rarity rarity, int slots, int size, int secureStack, double durability, @Nullable String equipment, @Nullable String group, int capacity) {
        ItemRecord create(int amount, @Nullable String fill) {
            ItemRecord record = new ItemRecord(id, Math.clamp(amount, 1, stack));
            if (durability > 0) record.dura = durability;
            if (group != null) {
                // Identity is independent of the loot RNG, as in Paper's ItemFactory.
                record.uid = UUID.randomUUID().toString();
                record.ammo = fill == null ? 0 : capacity;
                record.ammoType = fill;
            }
            return record;
        }
    }

    private record Table(Container display, int cells, int min, int max, Map<Category, Double> categories,
                         Map<Rarity, Double> rarities, List<Item> samples, boolean jackpots) {}

    private final Map<String, Item> items = new LinkedHashMap<>();
    private final Map<String, List<String>> fills = new HashMap<>();
    private final Map<String, List<String>> guardSupplies = new HashMap<>();
    private final Map<Category, Map<Rarity, List<Item>>> stock = new EnumMap<>(Category.class);
    private final Map<String, Double> jackpots = new LinkedHashMap<>();
    private final Map<String, Table> containers = new HashMap<>();
    private final Map<String, Integer> shifts = new HashMap<>();
    private final Map<Integer, String> loadout = new LinkedHashMap<>();
    private final List<String> stash;
    private final List<String> shop;
    private final List<String> kit;
    private final long money;
    private final Map<String, Integer> grades = new HashMap<>();
    private final double armorWear;
    private final LuckRules luck;
    private final Map<Rarity, Integer> searchTimes = new EnumMap<>(Rarity.class);

    public LootCatalog() {
        Map<String, Object> loot = read("loot.yml");
        Map<String, Object> definitions = section(ContentTables.ITEMS, "items");
        section(loot, "jackpots").forEach((id, chance) -> {
            if (definitions.containsKey(id)) jackpots.put(id, Math.max(0, ((Number) chance).doubleValue()));
        });
        for (String id : definitions.keySet()) addItem(id, section(definitions, id));
        // Sort a separate copy for NPC grade selection. The crate roll order is unchanged.
        fills.forEach((group, ids) -> guardSupplies.put(group, ids.stream().sorted(java.util.Comparator.comparingInt(id ->
                number(section(section(definitions, id), "ammo"), "pen", 0).intValue())).toList()));
        // Missing rarities only inherit from below. Empty lower tiers must stay empty.
        for (Category category : Category.values()) {
            var pool = stock.computeIfAbsent(category, ignored -> new EnumMap<>(Rarity.class));
            List<Item> lower = List.of();
            for (Rarity rarity : Rarity.values()) {
                lower = pool.getOrDefault(rarity, lower);
                pool.put(rarity, lower);
            }
        }
        Map<String, Object> tables = section(loot, "containers");
        for (String id : tables.keySet()) containers.put(id, table(id, section(tables, id)));
        if (items.isEmpty() || containers.isEmpty()) throw new IllegalArgumentException("Missing items or containers");

        Map<String, Object> config = ContentTables.CONFIG;
        // The current encounter model reports only damage that reached the player's health pool.
        armorWear = number(section(section(config, "combat"), "armor"), "wear-penetrated", .3).doubleValue();
        var seconds = section(section(config, "search"), "seconds");
        for (var rarity : Rarity.values()) {
            searchTimes.put(rarity, (int) Math.round(number(seconds, rarity.name(), .6).doubleValue() * 1000));
        }
        luck = new LuckRules(section(config, "luck"));
        Rarity ceiling = Rarity.valueOf(key(section(config, "trader").getOrDefault("max-rarity", "PURPLE")));
        shop = items.values().stream().filter(item -> item.category != Category.MELEE && item.rarity.compareTo(ceiling) <= 0)
                .filter(item -> !Boolean.FALSE.equals(section(definitions, item.id).get("tradeable")))
                .map(Item::id).toList();
        kit = list(section(config, "free-kit"), "items").stream().map(Object::toString).toList();
        Map<String, Object> tiers = section(config, "tiers");
        for (String id : tiers.keySet()) {
            shifts.put(id.toUpperCase(Locale.ROOT), number(section(tiers, id), "loot-shift", 0).intValue());
        }
        Map<String, Object> starter = section(config, "starter");
        money = number(starter, "money", 150_000).longValue();
        section(starter, "loadout").forEach((slot, raw) -> loadout.put(Integer.parseInt(slot), raw.toString()));
        stash = list(starter, "stash").stream().map(Object::toString).toList();
    }

    public @Nullable Container container(String id) {
        Table table = containers.get(id);
        return table == null ? null : table.display;
    }

    public void forEachModel(java.util.function.BiConsumer<String, Category> visitor) {
        items.values().forEach(item -> visitor.accept(item.model, item.category));
    }

    public boolean backpackModel(@Nullable String model) {
        return model != null && items.values().stream().anyMatch(item -> item.category == Category.BACKPACK && item.model.equals(model));
    }

    public boolean known(String id) { return items.containsKey(id); }
    public boolean hasUnknownContents(ItemRecord item) {
        if (!item.hasContents()) return false;
        for (var child : item.contents) {
            if (child == null || child.id == null || !known(child.id) || hasUnknownContents(child)) return true;
        }
        return false;
    }
    public String name(String id) { return known(id) ? items.get(id).name : id; }
    public String model(String id) { return known(id) ? items.get(id).model : "minecraft:paper"; }
    public long value(String id) { return known(id) ? items.get(id).value : 0; }

    /** Item appraisal for the carry display, including the contents of packed containers. */
    public long carriedValue(ItemRecord record) {
        return stackValue(record, false);
    }

    /** Paper's deployment value counts worn condition and fitted parts, but no trial items or knives. */
    public long gearValue(ItemRecord record) {
        return stackValue(record, true);
    }

    long stackValue(ItemRecord record, boolean deployment) {
        Item item = items.get(record.id);
        if (item == null || record.isTest() || deployment && item.category == Category.MELEE) return 0;
        double price = item.value;
        if (item.durability > 0 && record.dura != null) {
            double fraction = Math.clamp(record.dura / item.durability, 0, 1);
            price *= item.category == Category.MEDICAL || item.category == Category.KEY
                    ? Math.max(0.1, fraction) : 0.25 + 0.75 * fraction;
        }
        long total = Math.multiplyExact(Math.round(price), Math.max(1, record.amount));
        if (record.ammo != null && record.ammo > 0 && record.ammoType != null) {
            total = Math.addExact(total, Math.multiplyExact(value(record.ammoType), record.ammo));
        }
        if (record.optic != null) total = Math.addExact(total, value(record.optic));
        if (record.attach != null) for (String id : record.attach.values()) total = Math.addExact(total, value(id));
        if (record.contents != null) for (ItemRecord child : record.contents) total = Math.addExact(total, stackValue(child, deployment));
        return total;
    }

    int searchTime(ItemRecord item) {
        return searchTimes.get(known(item.id) ? items.get(item.id).rarity : Rarity.WHITE);
    }

    public String quality(String id) { return known(id) ? items.get(id).rarity.name() : "WHITE"; }
    double armorWear() { return armorWear; }
    public int grade(@Nullable ItemRecord item) { return item == null ? 0 : grades.getOrDefault(item.id, 0); }
    public double durability(String id) { return known(id) ? items.get(id).durability : 0; }
    public int stack(String id) { return known(id) ? items.get(id).stack : 1; }

    public Category category(String id) { return known(id) ? items.get(id).category : Category.SPECIAL; }
    public @Nullable String equipment(String id) { return known(id) ? items.get(id).equipment : null; }
    public int slots(String id) { return known(id) ? items.get(id).slots : 0; }
    public int secureStack(String id) { return known(id) ? items.get(id).secureStack : 1; }
    public int secureCells(ItemRecord item) {
        Item def = items.get(item.id);
        return def == null ? 1 : def.size * Math.max(1, Math.ceilDiv(item.amount, def.secureStack));
    }

    public List<String> shop() { return shop; }
    public ItemRecord create(String id, int amount) { return items.get(id).create(amount, null); }

    /** Build fresh instances on every grant. Starter gear does not carry the free-kit flag. */
    public List<ItemRecord> freeKit() {
        List<ItemRecord> result = new ArrayList<>();
        for (String raw : kit) {
            ItemRecord item = supply(raw);
            if (item == null || category(item.id) == Category.MELEE) continue;
            item.kit = true;
            result.add(item);
        }
        return result;
    }

    /** Call on the profile owner's thread and save the flag with the items. */
    public void starter(Profile p) {
        if (p.receivedStarter) return;
        loadout.forEach((slot, raw) -> {
            ItemRecord item = supply(raw);
            if (item != null) p.loadout.put(slot, item);
        });
        for (String raw : stash) {
            ItemRecord item = supply(raw);
            if (item != null) p.stash.add(item);
        }
        p.money = money;
        p.receivedStarter = true;
    }

    private @Nullable ItemRecord supply(String raw) {
        String[] parts = raw.split(":");
        Item item = items.get(parts[0]);
        if (item == null) return null;
        return item.create(parts.length > 1 ? Integer.parseInt(parts[1]) : 1, parts.length > 2 ? parts[2] : null);
    }

    /** Roll once per container. Personal luck is separate from its shared contents. */
    public List<ItemRecord> roll(String container, String tier, int zone, RandomGenerator random) {
        Table table = containers.get(container);
        List<ItemRecord> out = new ArrayList<>();
        if (table == null) return out;
        if (!table.samples.isEmpty()) {
            for (Item item : table.samples) {
                List<String> options = fills.getOrDefault(item.group, List.of());
                ItemRecord sample = item.create(item.category == Category.AMMO ? item.stack : 1,
                        options.isEmpty() ? null : options.getFirst());
                sample.test = true;
                out.add(sample);
            }
            return out;
        }
        int shift = shifts.getOrDefault(tier.toUpperCase(Locale.ROOT), 0) + zone;
        int count = table.min + random.nextInt(Math.max(1, table.max - table.min + 1));
        if (shift > 1) count += random.nextInt(2);
        Map<Rarity, Double> weights = shifted(table, shift);
        for (int i = 0; i < count; i++) {
            Category category = weighted(table.categories, random);
            Rarity rarity = weighted(weights, random);
            if (category == null || rarity == null) continue;
            List<Item> choices = stock.get(category).get(rarity);
            if (!choices.isEmpty()) out.add(drop(choices.get(random.nextInt(choices.size())), random));
        }
        if (table.jackpots) {
            jackpots.forEach((id, chance) -> {
                if (random.nextDouble() < chance) out.add(drop(items.get(id), random));
            });
        }
        return out;
    }

    /** Paper's NPC inventory is virtual here. Roll it once when the resident is retired. */
    public List<ItemRecord> guardLoot(String kind, int grade, int baseGrade, String tier, RandomGenerator rng) {
        boolean boss = kind.equals("boss");
        List<String> pool = switch (kind) {
            case "boss" -> List.of("kl7", "scr");
            case "sniper" -> grade >= 2 ? List.of("dm14", "awr") : List.of("dm14");
            case "shield" -> grade >= 2 ? List.of("d50", "p18") : List.of("p18");
            default -> switch (grade) {
                case 0 -> List.of("p18", "sv9", "r12", "k47", "sv9");
                case 1 -> List.of("k47", "m4c", "sv9", "r12", "k47");
                case 2 -> List.of("m4c", "scr", "v57", "kl7", "dm14");
                default -> List.of("scr", "kl7", "m4c", "v57");
            };
        };
        var out = new ArrayList<ItemRecord>();
        var config = section(section(ContentTables.CONFIG, "ai"), "drop");
        var chances = list(config, "gun-chance");
        double chance = chances.isEmpty() ? .6 : ((Number) chances.get(Math.min(baseGrade, chances.size() - 1))).doubleValue();
        Item main = items.get(pool.get(rng.nextInt(pool.size())));
        if (main != null) {
            var options = guardSupplies.getOrDefault(main.group, List.of());
            String supply = options.isEmpty() ? null : options.get(boss ? options.size() - 1
                    : Math.clamp(grade - 1 + rng.nextInt(2), 0, options.size() - 1));
            if (boss || rng.nextDouble() < chance) {
                var item = main.create(1, supply);
                item.ammo = rng.nextInt(main.capacity / 2 + 1);
                out.add(item);
            }
            if (supply != null) out.add(create(supply, rng.nextInt(10, 40)));
        }
        int level = Math.clamp((boss ? 5 : grade + (kind.equals("operator") ? 2 : 1)) + rng.nextInt(-1, 2), 0, 6);
        if (level > 0) {
            var wear = list(config, "armor-durability");
            double low = wear.isEmpty() ? .3 : ((Number) wear.getFirst()).doubleValue();
            double high = wear.size() < 2 ? .7 : Math.max(low, ((Number) wear.get(1)).doubleValue());
            for (String id : List.of("helmet_" + Math.max(1, level - rng.nextInt(2)), "armor_" + level)) {
                if (!known(id) || id.startsWith("helmet_") && rng.nextDouble() >= .8 || rng.nextDouble() >= .45) continue;
                var item = create(id, 1);
                item.dura = Math.max(1, durability(id) * Math.min(1, low + rng.nextDouble() * (high - low)));
                out.add(item);
            }
        }
        out.addAll(roll(boss ? "vault" : "parcel", tier, boss ? 1 : 0, rng));
        var meds = stock.get(Category.MEDICAL).get(Rarity.GREEN);
        if (rng.nextDouble() < .35 && !meds.isEmpty()) out.add(meds.get(rng.nextInt(meds.size())).create(1, null));
        if (boss && rng.nextDouble() < .4 && known("key_hq")) out.add(create("key_hq", 1));
        return List.copyOf(out);
    }

    private static Map<Rarity, Double> shifted(Table table, int shift) {
        if (shift <= 0) return table.rarities;
        Map<Rarity, Double> weights = new EnumMap<>(table.rarities);
        weights.replaceAll((rarity, base) -> base * Math.pow(1 + 0.55 * shift, rarity.ordinal()) / (1 + 0.4 * shift));
        return weights;
    }

    public LuckRules luck() { return luck; }
    int shift(String tier) { return shifts.getOrDefault(tier, 0); }
    List<String> jackpots() { return List.copyOf(jackpots.keySet()); }
    boolean jackpot(String id) { return jackpots.containsKey(id); }
    int cells(String type) { return containers.get(type).cells; }
    boolean rolled(String type) {
        Table table = containers.get(type);
        return table != null && table.samples.isEmpty() && !type.equals("body_bag");
    }

    boolean countsAs(ItemRecord item, Rarity rarity) {
        Item def = items.get(item.id);
        return !item.isTest() && def != null && def.category != Category.AMMO && def.rarity == rarity;
    }

    ItemRecord personal(String id) {
        ItemRecord reward = items.get(id).create(1, null);
        if (reward.uid == null) reward.uid = UUID.randomUUID().toString();
        return reward;
    }

    /** Exact single-item pool. The shared draw may fall back to a lower rarity, pity may not. */
    List<String> finds(String type, Rarity rarity) {
        Table table = containers.get(type);
        if (!rolled(type) || table.rarities.getOrDefault(rarity, 0.0) <= 0) return List.of();
        List<String> result = new ArrayList<>();
        table.categories.forEach((category, weight) -> {
            if (weight <= 0 || category == Category.AMMO) return;
            for (Item def : stock.get(category).get(rarity)) {
                if (def.rarity == rarity && def.stack == 1) result.add(def.id);
            }
        });
        return result;
    }

    /** Paper draws a category by its weight first, independently of the number of matching items. */
    String pick(String type, List<String> pool, RandomGenerator random) {
        var byCategory = new EnumMap<Category, List<String>>(Category.class);
        for (String id : pool) byCategory.computeIfAbsent(category(id), ignored -> new ArrayList<>()).add(id);
        var weights = new EnumMap<Category, Double>(Category.class);
        for (Category c : byCategory.keySet()) weights.put(c, containers.get(type).categories.get(c));
        var candidates = byCategory.get(weighted(weights, random));
        return candidates.get(random.nextInt(candidates.size()));
    }

    /** Expected number of eligible singles in the original roll, including rarity fallback. */
    double rate(String type, int shift, Rarity rarity) {
        if (finds(type, rarity).isEmpty()) return 0;
        Table table = containers.get(type);
        var weights = shifted(table, shift);
        double total = weights.values().stream().mapToDouble(n -> Math.max(0, n)).sum();
        double categories = table.categories.values().stream().mapToDouble(n -> Math.max(0, n)).sum();
        double probability = 0;
        for (var category : table.categories.entrySet()) {
            if (category.getKey() == Category.AMMO || category.getValue() <= 0) continue;
            for (var roll : weights.entrySet()) {
                List<Item> pool = stock.get(category.getKey()).get(roll.getKey());
                if (roll.getValue() <= 0 || pool.isEmpty() || pool.getFirst().rarity != rarity) continue;
                long singles = pool.stream().filter(item -> item.stack == 1).count();
                probability += category.getValue() / categories * roll.getValue() / total * singles / pool.size();
            }
        }
        return probability * ((table.min + Math.max(table.min, table.max)) / 2.0 + (shift > 1 ? .5 : 0));
    }

    private ItemRecord drop(Item item, RandomGenerator random) {
        int amount = 1;
        if (item.category == Category.AMMO) amount = 10 + random.nextInt(31);
        else if (item.stack > 1 && item.category != Category.MEDICAL) amount += random.nextInt(Math.min(3, item.stack));
        ItemRecord record = item.create(amount, null);
        if ((item.category == Category.HELMET || item.category == Category.ARMOR) && random.nextDouble() < 0.6) {
            record.dura = Math.max(1, item.durability * (0.35 + random.nextDouble() * 0.6));
        }
        if (item.group != null && random.nextDouble() < 0.5) {
            List<String> options = fills.getOrDefault(item.group, List.of());
            if (!options.isEmpty()) {
                record.ammoType = options.get(random.nextInt(options.size()));
                record.ammo = random.nextInt(item.capacity + 1);
            }
        }
        return record;
    }

    private static <T> @Nullable T weighted(Map<T, Double> weights, RandomGenerator random) {
        double total = 0;
        for (double weight : weights.values()) total += Math.max(0, weight);
        if (total <= 0) return null;
        double roll = random.nextDouble() * total;
        for (var entry : weights.entrySet()) {
            roll -= Math.max(0, entry.getValue());
            if (roll <= 0) return entry.getKey();
        }
        return weights.keySet().iterator().next();
    }

    private void addItem(String id, Map<String, Object> data) {
        Category category = Category.valueOf(key(data.getOrDefault("category", "VALUABLE")));
        Rarity rarity = Rarity.valueOf(key(data.getOrDefault("rarity", "WHITE")));
        int defaultStack = switch (category) {
            case AMMO -> 60;
            case MEDICAL, THROWABLE -> 3;
            default -> 1;
        };
        int stack = Math.clamp(number(data, "stack", defaultStack).intValue(), 1, 99);
        String model = data.getOrDefault("model", id).toString();
        if (!model.contains(":")) model = "craftov:" + model;
        Number pool = number(section(data, "med"), "pool", 0);
        Map<String, Object> gun = section(data, "gun");
        Item item = new Item(id, data.getOrDefault("name", id).toString(), model, number(data, "value", 100).longValue(),
                stack, category, rarity, number(data, "slots", 0).intValue(), Math.max(1, number(data, "size", 1).intValue()),
                Math.clamp(number(data, "secure-stack", category == Category.AMMO ? 30 : stack).intValue(), 1, stack),
                number(data, "durability", pool).doubleValue(), (String) data.get("equipment"),
                data.containsKey("gun") ? gun.getOrDefault("caliber", "9x19").toString() : null,
                number(gun, "mag", 30).intValue());
        items.put(id, item);
        if (category == Category.ARMOR || category == Category.HELMET) grades.put(id, number(data, "class", 0).intValue());
        if (data.containsKey("ammo")) {
            String group = section(data, "ammo").getOrDefault("caliber", "9x19").toString();
            fills.computeIfAbsent(group, ignored -> new ArrayList<>()).add(id);
        }
        if (!Boolean.FALSE.equals(data.get("lootable")) && !data.containsKey("melee") && !jackpots.containsKey(id)) {
            stock.computeIfAbsent(category, ignored -> new EnumMap<>(Rarity.class))
                    .computeIfAbsent(rarity, ignored -> new ArrayList<>()).add(item);
        }
    }

    private Table table(String id, Map<String, Object> data) {
        Container display = new Container(data.getOrDefault("name", id).toString(),
                data.getOrDefault("model", "craftov:container/" + id).toString(),
                number(data, "hitbox-width", 0.9).floatValue(), number(data, "hitbox-height", 0.9).floatValue(),
                number(data, "scale", 1).floatValue());
        List<Item> samples = new ArrayList<>();
        for (Object raw : list(data, "all-of")) {
            Category category = Category.valueOf(key(raw));
            items.values().stream().filter(item -> item.category == category)
                    .sorted(Comparator.comparing(Item::rarity).thenComparingLong(Item::value)).forEach(samples::add);
        }
        var categories = weights(Category.class, section(data, "categories"));
        var rarities = weights(Rarity.class, section(data, "rarity"));
        boolean red = rarities.getOrDefault(Rarity.RED, 0.0) > 0 && categories.entrySet().stream()
                .filter(e -> e.getValue() > 0 && e.getKey() != Category.AMMO)
                .anyMatch(e -> stock.get(e.getKey()).get(Rarity.RED).stream()
                        .anyMatch(item -> item.rarity == Rarity.RED && item.stack == 1));
        List<?> range = list(data, "items");
        return new Table(display, Math.clamp(number(data, "rows", 3).intValue(), 1, 6) * 9,
                range.isEmpty() ? 2 : ((Number) range.get(0)).intValue(),
                range.size() < 2 ? 4 : ((Number) range.get(1)).intValue(), categories, rarities, samples, red);
    }

    private static <T extends Enum<T>> Map<T, Double> weights(Class<T> type, Map<String, Object> raw) {
        Map<T, Double> result = new EnumMap<>(type);
        raw.forEach((name, weight) -> result.put(Enum.valueOf(type, key(name)), ((Number) weight).doubleValue()));
        return result;
    }

    private static String key(Object name) { return name.toString().strip().toUpperCase(Locale.ROOT); }
    private static Number number(Map<String, Object> data, String key, Number fallback) {
        return (Number) data.getOrDefault(key, fallback);
    }
    private static List<?> list(Map<String, Object> data, String key) {
        return (List<?>) data.getOrDefault(key, List.of());
    }
    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Map<String, Object> data, String key) {
        return (Map<String, Object>) data.getOrDefault(key, Map.of());
    }

    private static Map<String, Object> read(String file) {
        String path = "/content/" + file;
        try (var input = LootCatalog.class.getResourceAsStream(path)) {
            if (input == null) throw new IllegalStateException("Missing resource " + path);
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            return new Yaml(new SafeConstructor(options)).load(input);
        } catch (IOException ex) {
            throw new UncheckedIOException(path, ex);
        }
    }
}
