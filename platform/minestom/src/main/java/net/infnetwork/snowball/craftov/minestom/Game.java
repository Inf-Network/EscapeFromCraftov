package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Launch;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Squad;
import net.infnetwork.snowball.craftov.core.match.MatchQueue;
import net.infnetwork.snowball.craftov.minestom.ClientLink.Phase;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.CrateMenu;
import net.infnetwork.snowball.craftov.minestom.loot.Crates;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.pack.PackService;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Isolated test matches. No production inventory, currency or rank is read or awarded. */
final class Game {
    private static final Logger LOG = LoggerFactory.getLogger(Game.class);
    private static final Set<String> TIERS = Set.of("NORMAL", "CONFIDENTIAL", "SECRET");
    private final Accounts accounts;
    private final LootCatalog catalog;
    private final CrateMenu menu;
    private final CargoMenu equipment;
    private final Map<UUID, Cargo> lobby = new HashMap<>();
    private final Map<Instance, Crates> crates = new HashMap<>();
    private final Map<UUID, Player> loading = new HashMap<>();
    private final Set<UUID> settling = new HashSet<>();
    private final Settings settings;
    private final Worlds worlds;
    private final PackService packs;
    private final MatchQueue queue;
    private final Map<UUID, Player> online = new HashMap<>();
    private final Map<Player, ClientLink> links = new HashMap<>();
    private final Map<UUID, Seat> seats = new HashMap<>();
    private final Map<Instance, Raid> raids = new HashMap<>();
    private final Parties parties = new Parties(online, this::busy);
    private final Transfers transfers = new Transfers();
    private final SquadTab tab = new SquadTab();
    private volatile boolean stopping;
    private boolean refreshTab;
    private int sequence;
    private long now;

    private record Raid(int number, Instance world, Pool pool, long end, Pos exit, double radius, int hold) {}

    private static final class Seat {
        final Raid raid;
        final int squad;
        Pos resume;
        long expires = Long.MAX_VALUE;
        long extracting = -1;
        boolean durable;
        final Cargo bag;

        Seat(Raid raid, int squad, Pos spawn, Cargo bag) {
            this.bag = bag;
            this.raid = raid;
            this.squad = squad;
            this.resume = spawn;
        }
    }

    Game(Settings settings, Worlds worlds, PackService packs, Accounts accounts, LootCatalog catalog) {
        this.catalog = catalog;
        menu = new CrateMenu(catalog);
        menu.install();
        equipment = new CargoMenu(catalog, this::editable, this::save, packs::loaded);
        equipment.install();
        this.accounts = accounts;
        this.settings = settings;
        this.worlds = worlds;
        this.packs = packs;
        this.queue = new MatchQueue(settings.squads(), settings.waitSeconds());
    }

    String summary() {
        return "在线 " + online.size() + " · 活动对局 " + raids.size() + " · 保留席位 " + seats.size();
    }

    private boolean busy(UUID id) {
        return settling.contains(id) || seats.containsKey(id) || queue.queued(id) || transfers.busy(online.get(id));
    }

    void join(Player player) {
        if (stopping || !player.isOnline() || player.isRemoved()) return;
        refreshTab = true;
        UUID id = player.getUuid();
        Player old = online.get(id);
        if (old != null) quit(old);
        loading.put(id, player);
        // A settling profile is no longer a valid reconnect snapshot. Resume login only after
        // the write callback has either released it or reported failure to this connection.
        if (settling.contains(id)) return;
        accounts.load(id, player.getUsername()).whenComplete((profile, error) -> Server.next(() -> {
            if (!loading.remove(id, player) || stopping || !player.isOnline() || player.isRemoved()) return;
            if (error != null) {
                failure(player, error);
                return;
            }
            if (settling.contains(id)) {
                loading.put(id, player);
                return;
            }
            accounts.attach(profile);
            enter(player);
        }));
    }

    private void failure(Player player, Throwable error) {
        LOG.error("Profile failed for {}", player.getUuid(), error);
        player.kick(Component.text("测试档案读写失败，已停止本次操作。"));
    }

    private void enter(Player player) {
        refreshTab = true;
        UUID id = player.getUuid();
        online.put(id, player);
        ClientLink link = new ClientLink();
        links.put(player, link);
        link.offer(player);
        packs.join(player);
        player.sendMessage("Craftov 迁移测试 · 独立测试档案 · /cv 查看地图与指令");
        Seat seat = seats.get(id);
        if (seat != null && !settling.contains(id) && now < Math.min(seat.expires, seat.raid.end())) {
            seat.expires = Long.MAX_VALUE;
            if (seat.durable) deploy(player, seat);
        } else if (seat == null) {
            Cargo cargo = accounts.cargo(id, false);
            lobby.put(id, cargo);
            equipment.render(player, cargo);
            // Persist the migration of older slot layouts before this loadout can deploy.
            save(player, cargo);
        }
    }

    private @Nullable Cargo editable(Player player) {
        UUID id = player.getUuid();
        if (stopping || online.get(id) != player || !player.isOnline() || settling.contains(id)
                || transfers.busy(player) || queue.queued(id)) return null;
        Seat seat = seats.get(id);
        if (seat == null) return inLobby(id) ? lobby.get(id) : null;
        return seat.durable && player.getInstance() == seat.raid.world() ? seat.bag : null;
    }

    private void save(Player player, Cargo cargo) {
        accounts.save(player.getUuid(), cargo).whenComplete((ignored, error) -> {
            if (error != null) Server.next(() -> {
                if (online.get(player.getUuid()) == player) failure(player, error);
            });
        });
    }

    void hello(Player player) {
        ClientLink link = links.get(player);
        if (link != null) link.accept(player);
    }

    void quit(Player player) {
        transfers.cancel(player);
        tab.quit(player);
        equipment.close(player);
        links.remove(player);
        packs.quit(player);
        UUID id = player.getUuid();
        loading.remove(id, player);
        if (!online.remove(id, player)) return;
        lobby.remove(id);
        cancel(id);
        Seat seat = seats.get(id);
        if (seat == null) {
            parties.leave(id);
            if (!settling.contains(id)) accounts.release(id);
        } else {
            seat.expires = now + settings.reconnectSeconds() * 20L;
            seat.extracting = -1;
        }
    }

    void party(Player player, String[] args) {
        if (links.containsKey(player)) player.sendMessage(parties.command(player, args, now));
    }

    void command(Player player, String[] args) {
        if (stopping || !links.containsKey(player)) return;
        UUID id = player.getUuid();
        switch (args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT)) {
            case "queue", "deploy" -> enqueue(player, args);
            case "cancel" -> {
                if (!cancel(id)) player.sendMessage("你没有在排队。");
            }
            case "leave" -> {
                if (seats.containsKey(id) && editable(player) == null) player.sendMessage("请等待部署或结算完成。");
                else if (seats.containsKey(id)) finish(id, "已放弃本次行动，未保护的配装已丢失。");
                else if (!cancel(id)) player.sendMessage("你已在大厅。");
            }
            case "party" -> party(player, Arrays.copyOfRange(args, 1, args.length));
            case "stash", "loadout", "bag", "secure", "mailbox" -> {
                Cargo cargo = editable(player);
                String cmd = args[0].toLowerCase(Locale.ROOT);
                if (cargo == null) player.sendMessage("请等匹配、部署或结算结束。");
                else if (cmd.equals("secure")) equipment.open(player, CargoMenu.View.SECURE);
                else if (cmd.equals("bag")) {
                    if (!cargo.inRaid()) player.sendMessage("行动背包为空。请用 /cv stash 整理配装。");
                    else equipment.open(player, CargoMenu.View.BAG);
                } else if (cargo.inRaid()) player.sendMessage("请先回到大厅。");
                else equipment.open(player, cmd.equals("mailbox") ? CargoMenu.View.MAIL : CargoMenu.View.STASH);
            }
            case "profile" -> player.sendMessage(accounts.summary(id));
            case "status" -> {
                Seat seat = seats.get(id);
                player.sendMessage(seat == null ? (queue.queued(id) ? "匹配中" : "大厅") : location(seat));
            }
            case "competition" -> player.sendMessage("比赛尚未开放。客户端版本声明不能作为参赛凭证。");
            default -> player.sendMessage("地图 " + String.join("、", worlds.maps())
                    + "\n/cv stash 仓库与配装 · /cv bag 行动背包 · /cv secure 安全箱 · /cv mailbox 暂存箱"
                    + "\n/cv queue <地图> [NORMAL|CONFIDENTIAL|SECRET] [ranked]\n/cv cancel 取消匹配 · /cv status 查看撤离点 · /cv leave 放弃行动 · /party 组队");
        }
    }

    private void enqueue(Player player, String[] args) {
        UUID id = player.getUuid();
        String map = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "proving";
        String tier = args.length > 2 ? args[2].toUpperCase(Locale.ROOT) : "NORMAL";
        boolean ranked = args.length == 4 && "ranked".equalsIgnoreCase(args[3]);
        if ((args.length >= 4 && !ranked) || !worlds.maps().contains(map) || !TIERS.contains(tier) || !worlds.allows(map, tier)) {
            player.sendMessage("无效地图、难度或排位参数。输入 /cv 查看用法。");
            return;
        }
        List<UUID> squad = parties.group(id);
        if (!squad.getFirst().equals(id)) {
            player.sendMessage("只有队长可以排队。");
            return;
        }
        if (squad.stream().anyMatch(member -> !inLobby(member) || busy(member))
                || !queue.enqueue(new Pool(map, tier), new Squad(squad, ranked), now)) {
            player.sendMessage("队员离线、正在匹配或还未回到大厅。");
            return;
        }
        for (UUID member : squad) {
            Player mate = online.get(member);
            equipment.close(mate);
            links.get(mate).update(mate, Phase.QUEUED);
            mate.sendMessage("已加入匹配 " + map + " · " + tier + " · 测试期间不计分");
        }
    }

    private boolean inLobby(UUID id) {
        Player player = online.get(id);
        return player != null && player.isOnline() && player.getInstance() == worlds.lobby();
    }

    private boolean cancel(UUID id) {
        if (!queue.cancel(id)) return false;
        for (UUID member : parties.group(id)) idle(member, "已取消匹配。");
        return true;
    }

    private void idle(UUID id, String message) {
        Player player = online.get(id);
        if (player == null) return;
        player.sendActionBar(Component.empty());
        links.get(player).update(player, Phase.LOBBY);
        player.sendMessage(message);
    }

    private boolean visible(Player sender, Player receiver) {
        Seat from = seats.get(sender.getUuid());
        Seat to = seats.get(receiver.getUuid());
        return from == null ? to == null : to != null && to.raid == from.raid && from.squad == to.squad;
    }

    void chat(Player player, Instance source, String message) {
        if (!links.containsKey(player) || player.getInstance() != source || transfers.busy(player)) return;
        Seat from = seats.get(player.getUuid());
        if (source != (from == null ? worlds.lobby() : from.raid.world())) return;
        Component line = Component.text((from == null ? "[大厅] " : "[小队] ") + player.getUsername() + " » " + message);
        for (Player recipient : online.values()) {
            if (recipient.getInstance() == source && visible(player, recipient)) recipient.sendMessage(line);
        }
    }

    void shutdown() {
        stopping = true;
        accounts.shutdown();
    }

    void tick() {
        if (stopping) return;
        // Minestom unschedules a repeating task if an exception escapes the callback.
        try {
            if (++now % 5 == 0) {
                for (Launch launch : queue.poll(now, worlds::groups)) launch(launch);
                for (UUID id : List.copyOf(seats.keySet())) {
                    try {
                        advance(id, seats.get(id));
                    } catch (RuntimeException error) {
                        LOG.error("Updating seat {}", id, error);
                    }
                }
                raids.values().removeIf(this::closeIfIdle);
            }
            if (refreshTab) {
                refreshTab = false;
                tab.refresh(online.values(), (viewer, target) ->
                        !seats.containsKey(viewer.getUuid()) || visible(viewer, target));
            }
        } catch (RuntimeException error) {
            LOG.error("Craftov tick failed", error);
        }
    }

    private boolean closeIfIdle(Raid raid) {
        if (raid.world().getPlayers().stream().anyMatch(Player::isOnline)
                || seats.values().stream().anyMatch(s -> s.raid == raid)) return false;
        try {
            worlds.close(raid.world());
            crates.remove(raid.world());
            LOG.info("Closed raid {}", raid.number());
            return true;
        } catch (RuntimeException error) {
            LOG.error("Closing raid {}", raid.number(), error);
            return false;
        }
    }

    private void launch(Launch launch) {
        String map = launch.pool().map();
        List<Squad> squads = launch.squads().stream().filter(squad -> {
            if (squad.members().stream().allMatch(this::inLobby)) return true;
            squad.members().forEach(id -> idle(id, "队员离线，已取消匹配。"));
            return false;
        }).toList();
        if (squads.isEmpty()) return;
        try {
            var spawns = worlds.spawns(map);
            var raid = new Raid(++sequence, worlds.open(map), launch.pool(), now + 20L * worlds.duration(map),
                    worlds.exit(map), worlds.radius(map), worlds.holdSeconds(map) * 20);
            raids.put(raid.world(), raid);
            crates.put(raid.world(), new Crates(raid.world(), worlds.crates(map), launch.pool().tier(), catalog, menu));
            for (int i = 0; i < squads.size(); i++) {
                for (UUID id : squads.get(i).members()) {
                    Seat seat = new Seat(raid, i + 1, spawns.get(i), accounts.cargo(id, true));
                    lobby.remove(id);
                    seats.put(id, seat);
                    accounts.begin(id, raid.world().getUuid().toString(), raid.pool()).whenComplete((ignored, error) -> Server.next(() -> {
                        if (stopping || settling.contains(id) || seats.get(id) != seat) return;
                        if (error != null) {
                            LOG.error("Deployment snapshot failed for {}", id, error);
                            finish(id, "部署存档失败，行动作废。", false, true);
                            return;
                        }
                        seat.durable = true;
                        Player current = online.get(id);
                        if (current != null && current.isOnline()) deploy(current, seat);
                    }));
                }
            }
        } catch (RuntimeException error) {
            LOG.error("Failed to open {}", map, error);
            for (Squad squad : squads) for (UUID id : squad.members()) {
                if (seats.containsKey(id)) finish(id, "地图加载失败，本局作废。", false, true);
                else idle(id, "地图加载失败，本局作废。");
            }
        }
    }

    private String location(Seat seat) {
        Pos exit = seat.raid.exit();
        return "行动 #" + seat.raid.number() + " · " + seat.raid.pool().map() + " · 小队 " + seat.squad
                + " · 常驻撤离点 " + exit.blockX() + " " + exit.blockY() + " " + exit.blockZ();
    }

    void search(Player player, Entity target) {
        UUID id = player.getUuid();
        Seat seat = seats.get(id);
        if (seat == null) return;
        Crates worldCrates = crates.get(seat.raid.world());
        if (worldCrates == null) return;
        worldCrates.search(player, target, seat.bag, () -> editable(player) == seat.bag,
                () -> equipment.render(player, seat.bag));
    }

    private void deploy(Player player, Seat seat) {
        menu.close(player);
        equipment.close(player);
        refreshTab = true;
        transfers.go(player, seat.raid.world(), seat.resume, () -> {
            equipment.render(player, seat.bag);
            player.sendMessage(location(seat));
            player.sendMessage("撤离保留配装，放弃或超时仅保留安全箱。试用物资无法带出。");
            links.get(player).update(player, Phase.RAID);
        }, error -> {
            LOG.warn("Deployment failed", error);
            finish(player.getUuid(), "部署失败，返回大厅。", false, true);
        });
    }

    private void advance(UUID id, Seat seat) {
        if (settling.contains(id)) return;
        Raid raid = seat.raid;
        if (now >= raid.end() || now >= seat.expires) {
            finish(id, "行动超时。");
            return;
        }
        Player player = online.get(id);
        if (player == null || !player.isOnline() || player.isRemoved() || player.getInstance() != raid.world()) return;
        Pos pos = player.getPosition();
        if (pos.y() < -32) {
            finish(id, "离开地图，行动结束。");
            return;
        }
        seat.resume = pos;
        double distance = pos.distance(raid.exit());
        String hud;
        if (distance <= raid.radius()) {
            if (seat.extracting < 0) seat.extracting = now;
            long left = seat.extracting + raid.hold() - now;
            if (left <= 0) {
                finish(id, "撤离成功，已返回大厅。", true, false);
                return;
            }
            links.get(player).update(player, Phase.EXTRACTING);
            hud = "撤离中 · " + (left + 19) / 20 + " 秒";
        } else {
            seat.extracting = -1;
            links.get(player).update(player, Phase.RAID);
            hud = "常驻撤离点 " + (int) Math.ceil(distance) + " 米 · 剩余 " + (raid.end() - now) / 20 + " 秒";
        }
        player.sendActionBar(packs.hud(player, Component.text(hud, NamedTextColor.GOLD)));
    }

    private void finish(UUID id, String message) {
        finish(id, message, false, false);
    }

    private void finish(UUID id, String message, boolean extracted, boolean cancelled) {
        Seat seat = seats.get(id);
        if (seat == null || !settling.add(id)) return;
        Player previous = online.get(id);
        if (previous != null) {
            menu.close(previous);
            equipment.close(previous);
            transfers.cancel(previous);
        }
        accounts.settle(id, extracted, cancelled, seat.bag).whenComplete((ignored, error) -> Server.next(() -> {
            settling.remove(id);
            seats.remove(id, seat);
            if (stopping) return;
            Player current = online.get(id);
            if (current == null) {
                parties.leave(id);
                accounts.release(id);
            } else if (error != null) {
                failure(current, error);
            } else {
                home(id, current, message);
            }
            Player waiting = loading.remove(id);
            if (waiting != null && waiting.isOnline()) {
                if (error == null) join(waiting);
                else failure(waiting, error);
            }
            if (error != null) LOG.error("Settlement failed for {}", id, error);
        }));
    }

    private void home(UUID id, Player player, String message) {
        transfers.cancel(player);
        refreshTab = true;
        if (player.isRemoved() || !player.isOnline()) return;
        Cargo cargo = accounts.cargo(id, false);
        lobby.put(id, cargo);
        equipment.render(player, cargo);
        if (player.getInstance() == worlds.lobby()) {
            idle(id, message);
            return;
        }
        transfers.go(player, worlds.lobby(), worlds.home(), () -> idle(id, message), error -> {
            LOG.error("Lobby transfer failed", error);
            player.kick(Component.text("大厅加载失败，请重新连接。"));
        });
    }
}
