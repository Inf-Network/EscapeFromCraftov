package net.infnetwork.snowball.craftov.storage;

import com.google.gson.JsonObject;
import com.google.gson.JsonElement;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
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
import java.util.HashMap;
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
    private final Set<String> instances = new HashSet<>();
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
            check(!record.uid.isBlank(), "空物品 UID");
            if (live) check(instances.add(record.uid), "多处持有同一物品 UID");
        }
        if (record.dura != null) check(record.dura >= 0 && record.dura <= catalog.durability(record.id), "物品剩余值越界");
        if (record.ammo != null) check(record.ammo >= 0 && (record.ammo == 0 || record.ammoType != null), "物品状态无效");
        if (record.ammoType != null) known(record.ammoType);
        if (record.optic != null) known(record.optic);
        if (record.attach != null) for (String id : record.attach.values()) known(id);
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
        check(p.activeRaid == null && p.deployment == null && p.luck.deployed == null && p.escortEscrow == 0,
                "存在活动局或托管款，请先在原平台结清");
        for (var raid : p.luck.raids) check(!raid.open && raid.pending == null, "运气记录未结清");
        for (var entry : p.loadout.entrySet()) {
            check(entry.getKey() >= 0 && entry.getKey() <= 39, "配装槽位越界");
            item(entry.getValue(), true);
        }
        for (var list : List.of(p.stash, p.secure, p.mailbox)) for (var entry : list) item(entry, true);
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
        for (var preset : p.presets) for (String key : preset.slots.values()) known(key);
        for (String key : p.collected) known(key);
        // Members of both platforms share the profile format. Preserve the exact input bytes.
        ProfileJson.read(id, ProfileJson.write(p));
        Files.copy(file, output.resolve(current));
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
            for (long price : entry.getValue()) check(price > 0, "成交记录价格无效");
        }
        for (var entry : book.virtualSales.entrySet()) {
            String[] parts = entry.getKey().split(":", 2);
            check(parts.length == 2 && owners.contains(uuid(parts[0])) && entry.getValue() >= 0, "虚拟收购记录无效");
            known(parts[1]);
        }
        MarketBook.decode(ProfileJson.write(book));
        Files.writeString(output.resolve(current), root.toString() + "\n", StandardOpenOption.CREATE_NEW);
        JsonObject report = new JsonObject();
        report.addProperty("players", owners.size());
        report.addProperty("items", items);
        report.addProperty("uniqueItems", instances.size());
        report.addProperty("listings", indexed.size());
        report.addProperty("expired", expired);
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
        } catch (IOException | RuntimeException error) {
            // Never echo raw field values or an inventory on an operator's console.
            String reason = error instanceof IOException ? error.getMessage() : "字段格式或数值无效";
            System.err.println(job.current + " 校验失败，" + reason);
            System.exit(1);
        }
    }
}
