package net.infnetwork.snowball.craftov.storage;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.infnetwork.snowball.craftov.economy.Capacity;
import net.infnetwork.snowball.craftov.economy.HideoutTable;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog.Category;
import net.infnetwork.snowball.craftov.minestom.market.MarketRules;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.profile.ProfileRecord;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Offline-only adapter compiled against the distribution. No server, login or repair callbacks. */
final class PaperImport {
    private final LootCatalog catalog = new LootCatalog();
    private final MarketRules market = new MarketRules(catalog);
    private final Set<UUID> owners = new HashSet<>();
    private final Set<UUID> instances = new HashSet<>();
    private int items;
    private String current = "输入";

    private static void check(boolean ok, String reason) throws IOException {
        if (!ok) throw new IOException(reason);
    }

    private static UUID uuid(String text) throws IOException {
        UUID value = UUID.fromString(text);
        check(value.toString().equals(text) && !value.equals(new UUID(0, 0)), "UUID 非规范或为空");
        return value;
    }

    // Gson normally coerces quoted numbers, booleans and numeric map keys. Reject those
    // ambiguities before decoding. Leave opaque extensions on the original JSON tree.
    private static void shape(JsonElement node, Type type, String path) throws IOException {
        check(node != null && !node.isJsonNull(), path + " 为空");
        if (type instanceof ParameterizedType parameter) {
            var args = parameter.getActualTypeArguments();
            if (parameter.getRawType() == Map.class) {
                check(node.isJsonObject(), path + " 应为对象");
                for (var entry : node.getAsJsonObject().entrySet()) {
                    if (args[0] == Integer.class) check(entry.getKey().matches("0|[1-9][0-9]?"), path + " 槽位非法");
                    shape(entry.getValue(), args[1], path + "[]");
                }
            } else {
                check(node.isJsonArray(), path + " 应为数组");
                Set<JsonElement> unique = new HashSet<>();
                int index = 0;
                for (var value : node.getAsJsonArray()) {
                    shape(value, args[0], path + "[" + index++ + "]");
                    if (parameter.getRawType() == Set.class) check(unique.add(value), path + " 集合重复");
                }
            }
            return;
        }
        Class<?> kind = (Class<?>) type;
        if (ProfileRecord.class.isAssignableFrom(kind)) {
            check(node.isJsonObject(), path + " 应为对象");
            JsonObject obj = node.getAsJsonObject();
            for (var field : kind.getFields()) {
                if (Modifier.isStatic(field.getModifiers()) || Modifier.isTransient(field.getModifiers())) continue;
                var child = obj.get(field.getName());
                if (child == null) continue;
                if (child.isJsonNull() && !field.getType().isPrimitive() && !(field.getGenericType() instanceof ParameterizedType)) continue;
                shape(child, field.getGenericType(), path + "." + field.getName());
            }
            if (kind == ItemRecord.class) check(obj.has("amount"), path + " 缺少物品数量");
            // A missing long would default to zero and make the claim payable on first login.
            if (kind == Profile.Claim.class) check(obj.has("readyAt"), path + " 缺少理赔期限 readyAt");
            return;
        }
        check(node.isJsonPrimitive(), path + " 类型错误");
        var value = node.getAsJsonPrimitive();
        if (kind == UUID.class || kind == String.class) {
            check(value.isString(), path + " 应为文本");
            if (kind == UUID.class) uuid(value.getAsString());
        } else if (kind == Boolean.class || kind == boolean.class) check(value.isBoolean(), path + " 应为布尔值");
        else {
            check(value.isNumber() && Double.isFinite(value.getAsDouble()), path + " 必须为有限数值");
            if (kind != double.class && kind != Double.class) check(value.getAsString().matches("-?(0|[1-9][0-9]*)"), path + " 应为整数");
        }
    }

    private void known(String id) throws IOException {
        check(id != null && catalog.known(id), "存在物品表未定义的 ID");
    }

    private void item(ItemRecord record, boolean live) throws IOException {
        check(record != null, "物品为空");
        known(record.id);
        check(record.amount > 0 && record.amount <= catalog.stack(record.id), "物品数量越界");
        check(!record.isTest() && record.insured == null && record.insuredAs == null, "试用品或未清除的局内投保标记");
        if (record.uid != null) {
            UUID uid = uuid(record.uid);
            if (live) check(instances.add(uid), "多处持有同一物品 UID");
        }
        if (record.dura != null) check(record.dura >= 0 && record.dura <= catalog.durability(record.id), "物品剩余值越界");
        if (record.ammo != null || record.ammoType != null || record.optic != null || record.attach != null) {
            check(catalog.category(record.id) == Category.WEAPON && record.uid != null, "物品状态与类型不符");
            if (record.ammo != null) check(record.ammo >= 0 && (record.ammo == 0 || record.ammoType != null), "物品状态无效");
            if (record.ammoType != null) check(catalog.category(record.ammoType) == Category.AMMO, "引用的物品类型无效");
            if (record.optic != null) check(catalog.category(record.optic) == Category.ATTACHMENT, "引用的物品类型无效");
            if (record.attach != null) for (String id : record.attach.values()) {
                check(catalog.category(id) == Category.ATTACHMENT, "引用的物品类型无效");
            }
        }
        if (record.hasContents()) {
            check(record.contents.size() <= catalog.slots(record.id), "嵌套物品超过容器容量");
            for (var child : record.contents) item(child, live);
        }
        check(catalog.gearValue(record) >= 0, "物品估值越界");
        if (live) items++;
    }

    private void player(Path file, Path output) throws IOException {
        current = file.getFileName().toString();
        UUID id = uuid(current.substring(0, current.length() - 5));
        check(owners.add(id), "重复玩家");
        String json = Files.readString(file);
        var root = ProfileJson.document(json, JsonObject.class);
        for (String key : List.of("version", "profileVersion", "dataVersion", "schemaVersion", "formatVersion", "schema")) {
            check(!root.has(key), "本版 Paper 玩家档案没有版本字段，拒绝未知版本");
        }
        check(root.has("money") && root.has("name"), "缺少玩家名或余额");
        shape(root, Profile.class, "profile");
        Profile p = ProfileJson.read(id, json);
        check(!p.name.isBlank() && p.money >= 0 && p.points >= 0 && p.level >= 1 && p.xp >= 0 && p.bounty >= 0, "档案数值或名字无效");
        check(p.marketIncome >= 0 && p.seasonXp >= 0, "交易收益或赛季经验无效");
        check(p.stashCapacity > 0 && p.stashCapacity <= Capacity.MAX_STASH
                && p.secureTier >= 1 && p.secureTier <= Capacity.MAX_TIER, "仓库容量或安全箱等级无效");
        check(p.activeRaid == null && p.deployment == null && p.luck.deployed == null && p.escortEscrow == 0,
                "存在活动局或托管款，请先在原平台结清");
        for (var raid : p.luck.raids) check(!raid.open && raid.pending == null, "运气记录未结清");
        for (var entry : p.loadout.entrySet()) {
            check(entry.getKey() >= 0 && entry.getKey() <= Cargo.HEAD, "配装槽位越界");
            item(entry.getValue(), true);
        }
        for (var list : List.of(p.stash, p.mailbox)) for (var entry : list) item(entry, true);
        for (var entry : p.secure) {
            item(entry, true);
            // Cargo.unprotect uses accept, which cannot unpack a filled container.
            check(!entry.hasContents(), "安全箱内有无法取出的带物资容器");
        }
        Set<String> letters = new HashSet<>();
        for (var letter : p.mail) {
            check(!letter.id.isBlank() && letters.add(letter.id) && letter.money >= 0, "邮件编号或金额无效");
            // Paper retains the attachment history after collection. It is not a second asset.
            for (var entry : letter.items) item(entry, !letter.claimed);
        }
        if (root.has("claims")) check(root.getAsJsonArray("claims").size() == p.claims.size(), "理赔缺少物品");
        for (var claim : p.claims) {
            check(claim.waitingFor == null && claim.readyAt >= 0, "理赔未关账或期限无效");
            item(claim.item, true);
        }
        // Mirror Hideout.collect without collecting a completed job or charging for it again.
        for (var entry : p.crafts.entrySet()) {
            var facility = HideoutTable.facility(entry.getKey());
            check(facility != null, "生产设施不存在");
            var job = entry.getValue();
            check(job.endsAt > 0, "生产结束时间无效");
            var recipe = HideoutTable.recipe(facility, job.recipe);
            check(recipe != null && catalog.known(recipe.output()), "生产配方不适用于该设施或产物不存在");
        }
        for (var preset : p.presets) {
            check(preset.slots.keySet().containsAll(preset.amounts.keySet()), "预设数量没有对应物品");
            for (var slot : preset.slots.entrySet()) {
                known(slot.getValue());
                int amount = preset.amounts.getOrDefault(slot.getKey(), 1);
                check(slot.getKey() <= Cargo.HEAD && amount > 0 && amount <= catalog.stack(slot.getValue()), "预设槽位或数量越界");
            }
        }
        for (String key : p.collected) known(key);
        // Members of both platforms share the profile format. Preserve the exact input bytes.
        ProfileJson.read(id, ProfileJson.write(p));
        Path copy = Files.copy(file, output.resolve(current));
        check(Files.mismatch(file, copy) == -1, "档案内容与副本不符");
    }

    private void market(Path file, Path output) throws IOException {
        current = "market.json";
        var root = ProfileJson.document(Files.readString(file), JsonObject.class);
        var version = root.remove("version");
        check(version != null && version.isJsonPrimitive() && version.getAsJsonPrimitive().isNumber()
                && version.getAsString().equals("1") && !root.has("revision"), "仅支持 Paper 交易行版本 1");
        var listings = root.remove("listings");
        check(listings != null && listings.isJsonArray(), "缺少 Paper 挂单数组");
        JsonObject indexed = new JsonObject();
        for (var entry : listings.getAsJsonArray()) {
            current = "market.json/listings[" + indexed.size() + "]";
            check(entry.isJsonObject(), "挂单不是对象");
            var listing = entry.getAsJsonObject();
            var id = listing.get("id");
            check(id != null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString()
                    && id.getAsString().matches("[0-9a-f]{1,16}") && !indexed.has(id.getAsString()), "挂单编号非法或重复");
            check(listing.has("created") && listing.has("expires"), "缺少挂单时间");
            indexed.add(id.getAsString(), listing);
        }
        root.addProperty("revision", 1);
        root.add("listings", indexed);
        current = "market.json";
        shape(root, MarketBook.class, "market");
        MarketBook book = MarketBook.decode(root.toString());
        check(book.virtualDay >= -1, "虚拟收购日期无效");
        int expired = 0;
        long now = System.currentTimeMillis();
        for (var row : book.listings.values()) {
            current = "market.json/" + row.id;
            check(owners.contains(row.seller) && !row.sellerName.isBlank(), "缺少卖家或卖家名字");
            item(row.item, true);
            check(market.allowed(row.item) && row.price <= market.ceiling(row.item), "禁止交易的物品或售价超过上限");
            if (row.expires <= now) expired++;
        }
        current = "market.json";
        for (var entry : book.reference.entrySet()) {
            known(entry.getKey());
            check(entry.getValue() > 0, "价格参考值无效");
        }
        for (var entry : book.history.entrySet()) {
            known(entry.getKey());
            // Paper rounds the per-unit history, so a cheap stack may legitimately record zero.
            for (long price : entry.getValue()) check(price >= 0, "成交记录价格无效");
        }
        for (var entry : book.virtualSales.entrySet()) {
            String[] parts = entry.getKey().split(":", 2);
            check(parts.length == 2 && owners.contains(uuid(parts[0])) && entry.getValue() >= 0, "虚拟收购记录无效");
            known(parts[1]);
        }
        MarketBook.decode(ProfileJson.write(book));
        Path copy = Files.writeString(output.resolve(current), root.toString() + "\n", StandardOpenOption.CREATE_NEW);
        MarketBook.decode(Files.readString(copy));
        JsonObject report = new JsonObject();
        report.addProperty("players", owners.size());
        report.addProperty("items", items);
        report.addProperty("uniqueItems", instances.size());
        report.addProperty("listings", indexed.size());
        report.addProperty("expired", expired);
        report.addProperty("paperProfileFormat", "unversioned");
        report.addProperty("paperMarketVersion", 1);
        report.addProperty("revision", 1);
        System.out.println(report);
    }

    public static void main(String[] args) {
        PaperImport job = new PaperImport();
        try {
            Path source = Path.of(args[0]);
            Path output = Files.createDirectory(Path.of(args[1])).resolve("minestom-data");
            Path players = Files.createDirectories(output.resolve("players"));
            try (var files = Files.list(source.resolve("players"))) {
                for (var path : files.sorted().toList()) job.player(path, players);
            }
            job.market(source.resolve("market.json"), output);
        } catch (IOException | RuntimeException | StackOverflowError error) {
            // Never echo raw field values or an inventory on an operator's console.
            String reason = error instanceof IOException ? error.getMessage() : "字段格式或数值无效";
            System.err.println(job.current + " 校验失败，" + reason);
            System.exit(1);
        }
    }
}
