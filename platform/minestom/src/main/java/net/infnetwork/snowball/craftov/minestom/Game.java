package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.hud.ActionClock;
import net.infnetwork.snowball.craftov.minestom.hud.HangarOverlay;
import net.infnetwork.snowball.craftov.minestom.hud.HandProgress;
import net.infnetwork.snowball.craftov.minestom.hud.Reticle;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.movement.Locomotion;
import net.infnetwork.snowball.craftov.minestom.operator.Cooldowns;
import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Launch;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Squad;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Team;
import net.infnetwork.snowball.craftov.core.network.PublicCounts;
import net.infnetwork.snowball.craftov.core.network.PublicQueues;
import net.infnetwork.snowball.craftov.core.match.MatchQueue;
import net.infnetwork.snowball.craftov.minestom.ClientLink.Phase;
import net.infnetwork.snowball.craftov.minestom.replay.ReplayService;
import net.infnetwork.snowball.craftov.minestom.encounter.ActionCues;
import net.infnetwork.snowball.craftov.minestom.encounter.Actions;
import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import java.util.Collection;
import net.infnetwork.snowball.craftov.minestom.bounty.Bounties;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.infnetwork.snowball.craftov.minestom.hud.RaidHud;
import net.infnetwork.snowball.craftov.minestom.hud.RaidOverlay;
import net.infnetwork.snowball.craftov.minestom.hud.HitMarker;
import net.infnetwork.snowball.craftov.minestom.rank.RaidProgress;
import net.infnetwork.snowball.craftov.minestom.rewards.DailyTasks;
import net.infnetwork.snowball.craftov.storage.RankIndex;
import net.infnetwork.snowball.craftov.minestom.loot.CrateMenu;
import net.infnetwork.snowball.craftov.minestom.loot.Crates;
import net.infnetwork.snowball.craftov.minestom.loot.GroundHandoff;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.loot.LootPickups;
import net.infnetwork.snowball.craftov.minestom.loot.PersonalLuck;
import net.infnetwork.snowball.craftov.minestom.pack.PackService;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.storage.MarketBook;
import net.infnetwork.snowball.craftov.profile.Profile;
import java.net.InetSocketAddress;
import net.infnetwork.snowball.craftov.minestom.trader.Letters;
import net.infnetwork.snowball.craftov.minestom.world.PracticeWorld;
import net.infnetwork.snowball.craftov.minestom.world.PracticeWorld.Course;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.infnetwork.snowball.craftov.minestom.world.RaidBlocks;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.MinecraftServer;
import net.minestom.server.timer.TaskSchedule;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.item.ItemStack;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Isolated test matches. No production inventory, currency or rank is read or awarded. */
final class Game {
    private static final Logger LOG = LoggerFactory.getLogger(Game.class);
    private static final Set<String> TIERS = Set.of("NORMAL", "CONFIDENTIAL", "SECRET");
    private final NetworkIdentity identity;
    private final Cooldowns cooldowns = new Cooldowns();
    private final LobbyNetwork network;
    private final Accounts accounts;
    private final LootCatalog catalog;
    private final InventoryIcons icons;
    private final CrateMenu menu;
    private final CargoMenu equipment;
    private final TerminalMenu terminal;
    private final RankIndex standings;
    private final RankPanel rankPanel;
    private final LobbyStations stations;
    private final TradeMenu trades;
    private final @Nullable Course course;
    private final Map<UUID, Practice> practice = new HashMap<>();
    private final Map<UUID, Long> cooldown = new HashMap<>();
    private final MarketMenu market;
    private final EscortMenu escorts;
    private final BountyMenu bounty;
    private final Set<UUID> exchanging = new HashSet<>();
    private final Map<UUID, java.util.EnumSet<Guide.Step>> deferredGuide = new HashMap<>();
    private final RewardsMenu rewards;
    private final CosmeticMenu cosmetics;
    private final HideoutMenu hideout;
    private final Map<UUID, Cargo> lobby = new HashMap<>();
    private final SwapKeys swapKeys = new SwapKeys(this::input);
    private final LookInspection inspection = new LookInspection(this::canInspect, this::packLoaded);
    private final LookPreview preview = new LookPreview(inspection, this::packLoaded);
    private final ConcurrentLinkedQueue<Intent> inputs = new ConcurrentLinkedQueue<>();
    private final List<Intent> inputFrame = new ArrayList<>();
    private final Map<Player, Instance> explicitUse = new java.util.IdentityHashMap<>();
    private final Map<Instance, Actions> actions = new HashMap<>();
    private final Map<Instance, Crates> crates = new HashMap<>();
    private final Map<Instance, GroundHandoff> ground = new HashMap<>();
    private final Map<Instance, RaidEvents> events = new HashMap<>();
    private record Login(Player player) {}
    private final Map<UUID, Login> loading = new HashMap<>();
    private final Settlements settling = new Settlements(Server::next);
    private final Settings settings;
    private final Worlds worlds;
    private final @Nullable Long localSpawnSeed;
    private final ReplayService replay;
    private final ArrivalScene arrivals;
    private final boolean spectatorAliases;
    private final PackService packs;
    private final RaidHud hud;
    private final MatchQueue queue;
    private final QueueFeedback queueFeedback = new QueueFeedback();
    private final Map<UUID, Player> online = new HashMap<>();
    private final Map<Player, ClientLink> links = new HashMap<>();
    private final Map<UUID, Seat> seats = new HashMap<>();
    private final Map<Instance, Raid> raids = new HashMap<>();
    private final Parties parties;
    private final Transfers transfers = new Transfers();
    private final SquadTab tab = new SquadTab();
    private volatile boolean stopping;
    private boolean refreshTab;
    private int sequence;
    private long now;

    private record Raid(int number, Instance world, Pool pool, long end, RaidExits exits, RaidBlocks blocks,
                        Set<UUID> extracted, RaidAlerts alerts, RaidTeamStatus teamStatus) {}

    private final class Access implements RaidAccess {
        private final Raid raid;
        Access(Raid raid) { this.raid = raid; }
        @Override public void handFrame(Player player, Reticle reticle, HandProgress progress) {
            // The full navigation snapshot below already handles every fifth tick.
            if (now % 5 == 0 || !hud.compatible(player) || !active(player)) return;
            var seat = seats.get(player.getUuid());
            if (seat != null && seat.raid == raid) hud.refreshHand(player, catalog, seat.bag, reticle, progress, drawsHud(player));
        }
        @Override public boolean marker(Player player, HitMarker marker) {
            return active(player) && player.getInstance() == world() && hud.mark(player, marker);
        }
        @Override public boolean pointerEnabled(Player player) { return hud.compatible(player); }
        @Override public long feedbackTick(long simulationTick) { return now; }
        @Override public boolean vitalsPack(Player player) { return hud.compatible(player); }
        @Override public boolean packLoaded(Player player) { return packs.loaded(player); }
        @Override public String name(Player player) { return network.name(player); }
        @Override public Instance world() { return raid.world(); }
        @Override public boolean inside(Pos pos) { return worlds.inside(map(), pos); }
        @Override public RaidBlocks blocks() { return raid.blocks(); }
        @Override public String map() { return raid.pool().map(); }
        @Override public String tier() { return raid.pool().tier(); }
        @Override public LootCatalog catalog() { return catalog; }
        @Override public Collection<Player> players() { return world().getPlayers(); }
        @Override public boolean active(Player p) {
            Seat seat = seats.get(p.getUuid());
            return seat != null && seat.raid == raid && activeSeat(p, seat);
        }
        @Override public boolean rejoinProtected(UUID id) { return rejoinProtectedAt(id, now); }
        @Override public boolean rejoinProtectedAt(UUID id, long tick) {
            Seat seat = seats.get(id);
            return seat != null && seat.raid == raid && seat.grace.active(tick);
        }
        @Override public boolean allies(UUID a, UUID b) {
            Seat first = seats.get(a), second = seats.get(b);
            return first != null && first.raid == raid && second != null && second.raid == raid && first.squad == second.squad;
        }
        @Override public @Nullable Cargo inventory(UUID id) {
            Seat seat = seats.get(id);
            return seat != null && seat.raid == raid && !settling.contains(id) ? seat.bag : null;
        }
        @Override public void sync(Player p) {
            if (active(p)) equipment.render(p, seats.get(p.getUuid()).bag);
        }
        @Override public @Nullable Operator operator(UUID id) {
            Seat seat = seats.get(id);
            return seat != null && seat.raid == raid ? seat.operator : null;
        }
        @Override public boolean rushing(UUID id) {
            Actions match = actions.get(world());
            return match != null && match.rushing(id, now);
        }
        @Override public boolean blocked(Entity from, Entity to) {
            Actions match = actions.get(world());
            return match != null && match.blocked(from, to);
        }
        @Override public boolean drawsHud(Player p) {
            ClientLink link = links.get(p);
            return link != null && link.drawsHud(p, now);
        }
        @Override public boolean boosted(UUID id) {
            Actions match = actions.get(world());
            return match != null && match.boosted(id);
        }
        @Override public boolean downed(UUID id) {
            Actions match = actions.get(world());
            return match != null && match.downed(id);
        }
        @Override public void guardHit(Player victim, Entity guard, double points, String name) {
            if (active(victim) && guard.getInstance() == world() && !rejoinProtected(victim.getUuid())) {
                if (points > 0 && Double.isFinite(points)) seats.get(victim.getUuid()).avatar.received(now, null);
                replay.hit(world(), now, guard.getUuid(), victim.getUuid(), name);
                receive(victim, null, points, name, guard.getPosition());
            }
        }
        @Override public void hit(Player victim, @Nullable UUID source, double points, String cause) {
            Player actor = source == null ? null : online.get(source);
            Pos origin = actor != null && actor != victim && actor.getInstance() == world() && active(actor)
                    ? actor.getPosition() : null;
            receive(victim, source, points, cause, origin);
        }
        private void receive(Player victim, @Nullable UUID source, double points, String cause, @Nullable Pos origin) {
            Actions match = actions.get(world());
            // Reject before recording contact: a blocked event must not penalize another disconnect.
            if (match == null || !active(victim) || rejoinBlocksHit(victim.getUuid(), source)) return;
            if (source != null && !allies(source, victim.getUuid())) {
                Seat other = seats.get(source);
                if (other != null && other.raid == raid && points > 0 && Double.isFinite(points)) {
                    other.avatar.engaged(now);
                    seats.get(victim.getUuid()).avatar.received(now, source);
                }
                replay.hit(world(), now, source, victim.getUuid(), null);
            }
            boolean wasDown = match.downed(victim.getUuid());
            boolean accepted = match.hit(victim, source, points, cause);
            if (accepted && origin != null && !wasDown && active(victim) && !downed(victim.getUuid())) {
                hud.incoming(victim, origin);
            }
            if (accepted && source != null) {
                var actor = online.get(source);
                if (actor != null) ActionCues.hit(this, actor, !wasDown && downed(victim.getUuid())
                        ? HitMarker.DOWN : HitMarker.HIT);
            }
            if (downed(victim.getUuid())) {
                terminal.close(victim);
                menu.close(victim);
                equipment.close(victim);
                seats.get(victim.getUuid()).hold.reset();
            }
        }
        @Override public @Nullable UUID detachedOwner(Entity target) {
            Seat seat = avatarSeat(target);
            // Pre-arrival disconnects are visible once saved, but have not entered play yet.
            return seat != null && seat.raid == raid && seat.life.reconnecting() ? DisconnectAvatar.owner(target) : null;
        }
        @Override public void detachedHit(Entity target, Player source, double points) {
            UUID id = detachedOwner(target);
            UUID actor = source.getUuid();
            if (id == null || !active(source) || id.equals(actor) || allies(actor, id) || rejoinBlocksHit(id, actor)
                    || !Double.isFinite(points) || points <= 0) return;
            Actions match = actions.get(world());
            if (match == null) return;
            seats.get(actor).avatar.engaged(now);
            seats.get(id).avatar.received(now, actor);
            if (match.detachedHit(id, actor, points)) ActionCues.hit(this, source);
        }
        @Override public void detachedAreaHit(Entity target, double points) {
            UUID id = detachedOwner(target);
            if (id == null || rejoinProtected(id)) return;
            // Environmental events have no opponent and cannot extend the logout penalty.
            Actions match = actions.get(world());
            if (match != null) match.detachedHit(id, null, points);
        }
        @Override public void cast(Player user, double points, double range) {
            Actions match = actions.get(world());
            if (match != null && active(user)) match.cast(user, points, range);
        }
        @Override public void rescued(Player helper) {
            if (active(helper)) accounts.score(helper.getUuid(), "revives");
        }
        @Override public void guardContact(Player player) {
            if (active(player) && !rejoinProtected(player.getUuid())) seats.get(player.getUuid()).avatar.engaged(now);
        }
        @Override public void defeated(Player user, Entity npc) { defeated(user, npc, false); }
        @Override public void defeated(Player user, Entity npc, boolean boss) {
            if (!active(user)) return;
            accounts.score(user.getUuid(), "ai_kills");
            credit(user.getUuid(), DailyTasks.Kind.AI_KILL);
            if (boss) credit(user.getUuid(), DailyTasks.Kind.BOSS_KILL);
            scoreNotice(user, "敌方守卫", "已击败敌方守卫。");
        }

        private boolean showNotice(Player viewer, String sender, String message, int color) {
            if (downed(viewer.getUuid())) return false;
            var link = links.get(viewer);
            if (link != null && link.drawsHud(viewer, now)) {
                return link.notice(viewer, sender, message, color, RaidHud.noticeTicks(), now);
            }
            return hud.squadNotice(viewer, sender, message, color);
        }

        private void scoreNotice(Player viewer, String label, String fallback) {
            // Keep the receipt ahead of the chime and badge, and private to this connection.
            if (!showNotice(viewer, "已击败", label, 0xF2C94C)) {
                viewer.sendMessage(fallback);
            }
            hud.confirmed(viewer);
        }
        @Override public @Nullable Crates crates() { return crates.get(world()); }
        @Override public void remains(Entity npc, String name, String kind, int grade, int baseGrade, List<ItemRecord> carried) {
            Crates containers = crates();
            if (containers == null || npc.isRemoved() || npc.getInstance() != world()) return;
            var items = new ArrayList<>(catalog.guardLoot(kind, grade, baseGrade, tier(), ThreadLocalRandom.current()));
            items.addAll(carried);
            containers.leave(npc.getPosition(), name + " 的遗物", items);
        }
        @Override public void eliminated(UUID id, @Nullable UUID source, String cause) {
            Seat seat = seats.get(id);
            if (seat == null || seat.raid != raid || settling.contains(id)) return;
            if (seat.life.waiting()) return;
            Seat scorer = source == null ? null : seats.get(source);
            if (scorer != null && scorer.raid == raid && !allies(source, id) && !scorer.life.waiting()
                    && !settling.contains(source)) {
                scorer.life.reserve();
                Player killer = online.get(source);
                // Freeze eligibility before the victim's ranked settlement changes the leaderboard.
                var mark = killer != null && active(killer) ? accounts.mark(id, false, seat.ranked, seat.gear) : null;
                seat.award = new Award(source, scorer, mark, killer);
            }
            Player viewer = seat.avatar.detached() ? null : online.get(id);
            String outcome = seat.avatar.detached() ? "断线后阵亡 · " : "行动中阵亡 · ";
            finish(id, outcome + cause + "。仅保留安全箱。");
            if (viewer != null && settling.contains(id)) {
                // The viewer's seat is released before spectating. Keep only its original squad number.
                int squad = seat.squad;
                replay.begin(viewer, this, seat.members, source, cause, now, mate -> {
                    Seat target = seats.get(mate.getUuid());
                    if (target == null || target.raid != raid || target.squad != squad || !active(mate)) return null;
                    if (!spectatorAliases) return target.name;
                    // A seat outlives its connection. Pending and empty Meta replies both resolve
                    // to the current login name, which is never a spectator alias.
                    String current = network.name(mate);
                    return current.equalsIgnoreCase(mate.getUsername()) ? "" : current;
                });
                refreshTab = true;
            }
        }
    }

    private record Award(UUID id, Seat seat, Bounties.@Nullable Mark mark, @Nullable Player connection) {}

    private static final class Seat {
        final Raid raid;
        final int squad;
        final boolean ranked;
        final long started;
        long gear;
        long initialSecure;
        boolean missing;
        final List<UUID> members;
        String name;
        Pos resume;
        final SeatLifecycle life = new SeatLifecycle();
        final RejoinGrace grace = new RejoinGrace();
        final RaidAdmission admission = new RaidAdmission();
        final DisconnectAvatar avatar = new DisconnectAvatar();
        final SquadFeed.Link contact = new SquadFeed.Link();
        final Accounts.Receipt receipt = new Accounts.Receipt();
        final RaidExits.Hold hold = new RaidExits.Hold();
        final RaidAlerts.Personal personalSounds = new RaidAlerts.Personal();
        boolean durable;
        boolean extracting;
        @Nullable Award award;
        final Cargo bag;
        final @Nullable Operator operator;
        final @Nullable PersonalLuck luck;
        final boolean guideExit;

        Seat(Raid raid, int squad, Pos spawn, List<UUID> members, boolean ranked, String name, Cargo bag, long now,
             @Nullable PersonalLuck luck, Profile profile) {
            // Snapshot before begin() locks the lobby profile. No profile reference follows the seat.
            this.operator = Operator.chosen(profile);
            this.guideExit = Guide.RULES.needsExitHint(profile);
            this.luck = luck;
            this.bag = bag;
            this.raid = raid;
            this.squad = squad;
            this.members = members;
            this.ranked = ranked;
            this.started = now;
            this.name = name;
            this.resume = spawn;
        }
    }

    Game(Settings settings, Worlds worlds, PackService packs, Accounts accounts, LootCatalog catalog) throws java.io.IOException {
        this(settings, worlds, packs, accounts, catalog, System.getenv());
    }

    Game(Settings settings, Worlds worlds, PackService packs, Accounts accounts, LootCatalog catalog,
         Map<String, String> environment) throws java.io.IOException {
        identity = new NetworkIdentity(environment);
        this.catalog = catalog;
        icons = new InventoryIcons(catalog);
        menu = new CrateMenu(catalog);
        equipment = new CargoMenu(catalog, this::editable, this::save, packs::loaded);
        this.accounts = accounts;
        market = new MarketMenu(this, catalog, accounts.market());
        trades = new TradeMenu(catalog, equipment, player -> {
            Cargo cargo = editable(player);
            return cargo != null && !cargo.inRaid() ? accounts.lobbyProfile(player.getUuid()) : null;
        }, this::submitTrade, market::listedValue);
        course = Guide.RULES.training ? Course.load(settings.content()) : null;
        this.settings = settings;
        // Isolated route tests can replay a shuffle. Forwarded hosts always use fresh entropy.
        String seed = environment.get("CRAFTOV_LOCAL_SPAWN_SEED");
        localSpawnSeed = settings.auth() instanceof net.minestom.server.Auth.Offline && seed != null
                ? Long.valueOf(seed) : null;
        this.worlds = worlds;
        arrivals = new ArrivalScene(worlds, transfers, () -> now, Boolean.parseBoolean(environment.get("CRAFTOV_ENTRY_CAMERA")));
        spectatorAliases = Boolean.parseBoolean(environment.get("CRAFTOV_META"));
        replay = new ReplayService(worlds, !(ContentTables.CONFIG.get("replay") instanceof Map<?, ?> cfg)
                || !Boolean.FALSE.equals(cfg.get("enabled")));
        network = new LobbyNetwork(settings, identity, this::socialLobby, online.values(), environment);
        this.queue = new MatchQueue(settings.squads(), settings.waitSeconds());
        parties = new Parties(online, this::busy, this::practicing, network::name, accounts.contracts()::leave,
                this::partyAbsence, queue, this::partyLobby, this::joinedFromQueue);
        this.packs = packs;
        terminal = new TerminalMenu(this, worlds, packs::rewardPanels, trades);
        // Match Server.launch's separate tournament profile root. Simulations never start the reader.
        standings = new RankIndex(Path.of(environment.containsKey("CRAFTOV_TOURNAMENT_ROSTER") ? "competition" : "."));
        rankPanel = new RankPanel(this, terminal, standings);
        stations = new LobbyStations(worlds.lobby(), packs::loaded, standings::board);
        escorts = new EscortMenu(this, terminal, accounts, parties, online);
        bounty = new BountyMenu(this, terminal, accounts, online);
        cosmetics = new CosmeticMenu(terminal, catalog, this::lobbyEditor, this::submitTrade, preview);
        equipment.ground(ground::get);
        equipment.appearance(p -> command(p, new String[]{"skins"}));
        hideout = new HideoutMenu(equipment, accounts, catalog, terminal, this::editable, this::submitTrade);
        equipment.connect(trades, hideout);
        equipment.stash(this::lobbyEditor, this::submitTrade);
        equipment.pricing(market::fromStash);
        rewards = new RewardsMenu(accounts, catalog, terminal, packs::rewardPanels, this::editable, this::submitTrade);
        // A proxy may already own the sidebar. Only a standalone local trial can assume it is free.
        hud = new RaidHud(packs, Boolean.parseBoolean(environment.getOrDefault("CRAFTOV_STATUS_PANEL",
                Boolean.toString(settings.auth() instanceof net.minestom.server.Auth.Offline))), this::handMode);
    }

    private boolean activeSeat(Player player, Seat seat) {
        return !stopping && seat.durable && !seat.life.waiting() && !settling.contains(player.getUuid())
                && !seat.life.expired(now) && seat.raid.end() > now && player.getInstance() == seat.raid.world()
                && !player.isRemoved() && player.isOnline() && online.get(player.getUuid()) == player && !transfers.busy(player);
    }

    private RaidHud.HandMode handMode(Player player) {
        ClientLink link = links.get(player);
        if (link == null || !link.drawsHand() || !link.drawsHud(player, now)) return RaidHud.HandMode.ATLAS;
        UUID id = player.getUuid();
        Seat seat = seats.get(id);
        if (seat == null || !activeSeat(player, seat)) return RaidHud.HandMode.HIDDEN;
        Actions match = actions.get(seat.raid.world());
        return match == null || match.downed(id) ? RaidHud.HandMode.HIDDEN : RaidHud.HandMode.NATIVE;
    }

    // Constructors are also used by offline simulations. Install listeners only on the live host.
    void installMenus() {
        tab.install(icons);
        ChestTerminal.install();
        menu.install();
        equipment.install();
        trades.install();
        market.install();
        standings.start();
        if (Files.isDirectory(settings.content().resolve("templates/craftov_lobby/region"))) stations.install(catalog);
    }

    SwapKeys swapKeys() { return swapKeys; }
    boolean pointerEnabled(Player player) { return hud.compatible(player); }
    boolean packLoaded(Player player) { return packs.loaded(player); }

    void packChanged(Player player) {
        if (online.get(player.getUuid()) != player) return;
        // Pack receipts may repeat. Refresh both sets of visible models only on a transition.
        if (player instanceof SquadPlayer viewer && !viewer.packLoaded(packs.loaded(player))) return;
        stations.packChanged();
        var containers = crates.get(player.getInstance());
        if (containers != null) containers.packChanged(player);
        var drops = ground.get(player.getInstance());
        if (drops != null) drops.packChanged(player);
    }

    void lobbyStation(Player player, Entity target) {
        if (!canUseTerminal(player) || replay.watching(player)) return;
        var station = stations.interact(player, target, now);
        if (station == null) return;
        if (queued(player) && station != LobbyStations.Station.DEPLOY) {
            player.sendMessage("请先取消匹配再使用此站点。");
        } else if (station == LobbyStations.Station.RANK) {
            terminal.close(player);
            rankPanel.open(player);
        } else command(player, new String[]{station.command});
    }

    RankPanel rankPanel() { return rankPanel; }

    String summary() {
        return "在线 " + online.size() + " · 活动对局 " + raids.size() + " · 保留席位 " + seats.size()
                + " · 练习实例 " + PracticeWorld.count();
    }

    Map<Pool, String> publicPools(Set<String> requested) {
        var pools = new HashMap<Pool, String>();
        for (String map : requested) {
            // Even on a local test instance a private map must not appear in a public lobby.
            if (!worlds.maps().contains(map) || worlds.test(map)) continue;
            for (var tier : TerminalMenu.Tier.values()) {
                if (worlds.allows(map, tier.name())) {
                    pools.put(new Pool(map, tier.name()), map + "_" + tier.name().toLowerCase(Locale.ROOT));
                }
            }
        }
        return Map.copyOf(pools);
    }

    PublicQueues publicCounts(Map<Pool, String> pools) {
        Map<String, Integer> detail = pools.isEmpty() ? Map.of() : new HashMap<>();
        for (String key : pools.values()) detail.put(key, 0);
        int waiting = 0, playing = 0, training = 0, home = 0;
        for (var entry : online.entrySet()) {
            UUID id = entry.getKey();
            if (!entry.getValue().isOnline()) continue;
            // During a return the seat may already be gone while the old instance is still visible.
            Instance current = entry.getValue().getInstance();
            if (current instanceof PracticeWorld) training++;
            else if (current != worlds.lobby()) playing++;
            else {
                // A disconnected player can remain in a signup until the next game tick. Both
                // counts must refer to exactly the same online members of the lobby.
                var pool = queue.poolOf(id);
                if (pool.isEmpty()) home++;
                else {
                    waiting++;
                    String key = pools.get(pool.get());
                    if (key != null) detail.merge(key, 1, Integer::sum);
                }
            }
        }
        var counts = new PublicCounts(System.currentTimeMillis(), home, waiting, playing, training, raids.size());
        return new PublicQueues(counts, detail);
    }

    private boolean busy(UUID id) {
        return replay.watching(online.get(id)) || practice.containsKey(id) || exchanging.contains(id)
                || settling.contains(id) || seats.containsKey(id) || queue.queued(id) || transfers.busy(online.get(id));
    }

    private boolean loginBlocked(UUID id) {
        Seat seat = seats.get(id);
        return settling.contains(id) || exchanging.contains(id) || seat != null && seat.life.waiting();
    }

    void join(Player player) {
        if (stopping || !player.isOnline() || player.isRemoved()) return;
        refreshTab = true;
        UUID id = player.getUuid();
        Player old = online.get(id);
        if (old != null) quit(old);
        // A resumed login may use the very same connection. A callback from its previous
        // attempt must not attach a profile obtained before the terminal write.
        Login attempt = new Login(player);
        loading.put(id, attempt);
        if (loginBlocked(id)) return;
        accounts.load(id, player.getUsername()).whenComplete((profile, error) -> Server.next(() -> {
            if (loading.get(id) != attempt) return;
            if (loginBlocked(id)) return;
            loading.remove(id);
            if (stopping || !player.isOnline() || player.isRemoved()) return;
            if (error != null) {
                failure(player, error);
                return;
            }
            accounts.attach(profile);
            standings.update(profile);
            enter(player);
        }));
    }

    private void failure(Player player, Throwable error) {
        LOG.error("Profile failed for {}", player.getUuid(), error);
        player.kick(Component.text("测试档案读写失败，已停止本次操作。请联系管理员排查，写入失败需修复后重启服务。"));
    }

    private void enter(Player player) {
        refreshTab = true;
        UUID id = player.getUuid();
        online.put(id, player);
        terminal.restoreRows(player);
        ClientLink link = new ClientLink();
        links.put(player, link);
        link.offer(player);
        packs.join(player);
        network.join(player);
        identity.refresh(player);
        if (spectatorAliases && settings.auth() instanceof net.minestom.server.Auth.Velocity) {
            // Reassert the visible alias once after the proxy has finished the backend switch.
            MinecraftServer.getSchedulerManager().buildTask(() -> {
                if (!stopping && online.get(id) == player && identity.trusted(player)) {
                    tab.repeatLabel(player, this::listed, network.label(player));
                }
            }).delay(TaskSchedule.tick(20)).schedule();
        }
        player.sendMessage("Craftov 迁移测试 · 独立测试档案 · /cv 查看地图与指令");
        Seat seat = seats.get(id);
        if (seat != null && !settling.contains(id) && !seat.life.expired(now) && now < seat.raid.end()) {
            if (seat.durable) deploy(player, seat);
        } else if (seat == null) {
            accounts.prepareRewards(id);
            progress(player);
            Cargo cargo = accounts.cargo(id, false);
            lobby.put(id, cargo);
            accounts.announceInsurance(id, player::sendMessage);
            int arrived = accounts.deliver(id, cargo);
            if (arrived > 0) player.sendMessage("保险理赔到账，已将 " + arrived + " 件装备放入暂存箱。");
            equipment.render(player, cargo);
            var profile = accounts.lobbyProfile(id);
            if (profile != null && player.getPlayerConnection().getRemoteAddress() instanceof InetSocketAddress address
                    && address.getAddress() != null) {
                String ip = address.getAddress().getHostAddress();
                profile.ips.remove(ip);
                profile.ips.add(ip);
                while (profile.ips.size() > 4) profile.ips.removeFirst();
            }
            int unread = profile == null ? 0 : Letters.unread(profile);
            if (unread > 0) player.sendMessage("你有 " + unread + " 封未读系统邮件 · /cv mail");
            if (profile != null && Guide.RULES.active(profile)) {
                if (!profile.briefed && Guide.RULES.briefing) terminal.guide(player, profile, 0);
                else remind(player);
            }
            // Persist the migration of older slot layouts before this loadout can deploy.
            save(player, cargo);
        }
    }

    private void remind(Player player) {
        var profile = accounts.lobbyProfile(player.getUuid());
        var step = profile == null ? null : Guide.RULES.next(profile);
        if (step != null) player.sendActionBar(Component.text("新手指引 · " + step.hint));
    }

    void progress(Player player, Guide.Step... steps) {
        UUID id = player.getUuid();
        // A market commit rotates the save token. Record practice progress after that write,
        // even when the player's transfer back to the lobby has already started.
        if (exchanging.contains(id)) {
            var deferred = deferredGuide.computeIfAbsent(id, ignored -> java.util.EnumSet.noneOf(Guide.Step.class));
            deferred.addAll(List.of(steps));
            return;
        }
        var profile = accounts.lobbyProfile(id);
        boolean active = profile != null && Guide.RULES.active(profile);
        var write = accounts.guide(id, practicing(player), steps);
        boolean reward = active && profile.tutorialDone;
        write.whenComplete((ignored, error) -> {
            if (error != null || reward) Server.next(() -> {
                if (online.get(id) != player) return;
                if (error != null) failure(player, error);
                else player.sendMessage("新手指引完成！奖励 ◈" + Guide.RULES.reward);
            });
        });
    }

    private void guide(Player p, String[] args) {
        var profile = accounts.lobbyProfile(p.getUuid());
        if (!canUseTerminal(p) || queued(p) || profile == null) {
            p.sendMessage("请先回到大厅并退出匹配。");
        } else if (args.length == 1) {
            terminal.guide(p, profile, 0);
        } else if (args.length == 2 && args[1].matches("[1-3]")) {
            terminal.guide(p, profile, Integer.parseInt(args[1]) - 1);
        } else if (args.length == 2 && (args[1].equalsIgnoreCase("start") || args[1].equalsIgnoreCase("skip"))) {
            boolean muted = args[1].equalsIgnoreCase("skip");
            accounts.briefing(p.getUuid(), muted).whenComplete((ignored, error) -> Server.next(() -> {
                if (online.get(p.getUuid()) != p) return;
                if (error != null) failure(p, error);
                else {
                    p.sendMessage(muted ? "已跳过指引，仍会记录进度。" : "已开启新手指引。");
                    remind(p);
                }
            }));
        } else p.sendMessage("/cv guide [1|2|3|start|skip]");
    }

    void identity(Player player, byte[] packet) {
        if (links.containsKey(player) && identity.accept(player, packet)) {
            network.refresh(player, now);
            refreshTab = true;
        }
    }

    void social(Player player, String channel, byte[] packet) {
        String previous = network.name(player);
        network.packet(player, channel, packet, now);
        if (!previous.equals(network.name(player))) {
            Seat seat = seats.get(player.getUuid());
            if (seat != null && online.get(player.getUuid()) == player) seat.name = network.name(player);
            refreshTab = true;
        }
    }

    void sneak(Player player, Instance source) {
        if (arrivals.watching(player)) arrivals.skip(player, source);
        else replay.sneak(player, source);
    }

    void channel(Player p, net.infnetwork.snowball.craftov.core.network.IdentityWire.@Nullable Channel channel, String[] args) {
        if (!links.containsKey(p)) return;
        if (replay.watching(p)) return;
        if (practicing(p)) p.sendMessage("练习期间无法使用跨服频道。");
        else network.select(p, channel, args);
    }

    void layoutHint(Player player, int value) {
        ClientLink link = links.get(player);
        if (link != null && online.get(player.getUuid()) == player) link.layoutHint(player, value);
    }

    void enableIcons(Player player, int version) {
        ClientLink link = links.get(player);
        if (link != null && online.get(player.getUuid()) == player) link.enableIcons(player, version);
    }

    void hudCapabilities(Player player, int version) {
        ClientLink link = links.get(player);
        if (link != null) link.capabilities(version);
    }

    void conditionCapabilities(Player player, int version) {
        ClientLink link = links.get(player);
        if (link != null && online.get(player.getUuid()) == player) link.conditionCapabilities(version);
    }

    void noticeCapabilities(Player player, int version) {
        ClientLink link = links.get(player);
        if (link != null && online.get(player.getUuid()) == player) link.noticeCapabilities(version);
    }

    void handCapabilities(Player player, int version) {
        ClientLink link = links.get(player);
        if (link != null && online.get(player.getUuid()) == player) link.handCapabilities(version);
    }

    void hudAck(Player player, int version) {
        ClientLink link = links.get(player);
        if (link != null) link.acknowledge(version, now);
    }

    void hello(Player player) {
        ClientLink link = links.get(player);
        if (link != null) link.accept(player);
    }

    void quit(Player player) {
        swapKeys.quit(player);
        inspection.quit(player);
        preview.quit(player);
        arrivals.cancel(player);
        stations.clearGuide(player);
        replay.quit(player);
        network.quit(player, online.get(player.getUuid()) == player && lobby.containsKey(player.getUuid())
                && !seats.containsKey(player.getUuid()) && !transfers.busy(player));
        transfers.cancel(player);
        hud.clear(player);
        tab.quit(player);
        terminal.forget(player);
        equipment.close(player);
        links.remove(player);
        packs.quit(player);
        identity.quit(player);
        UUID id = player.getUuid();
        loading.computeIfPresent(id, (key, attempt) -> attempt.player() == player ? null : attempt);
        if (online.get(id) != player) return;
        var session = practice.remove(id);
        if (session != null) session.close();
        online.remove(id, player);
        lobby.remove(id);
        cancel(id);
        Seat seat = seats.get(id);
        if (seat == null) {
            parties.leave(id);
            if (!settling.contains(id) && !exchanging.contains(id)) accounts.release(id);
            return;
        }
        // A terminal write or a replay already owns this outcome. Old connections cannot
        // publish another model or reset a replacement's transfer deadline.
        if (stopping || settling.contains(id) || seat.life.waiting()) return;
        Actions match = actions.get(seat.raid.world());
        boolean downed = match != null && match.downed(id);
        UUID source = downed ? match.downedBy(id) : null;
        if (match != null) match.disconnect(id);
        seat.hold.reset();
        seat.grace.clear();
        seat.admission.clear(player, now);
        seat.life.disconnect(now, settings.reconnectSeconds());
        if (seat.avatar.detached()) return;
        if (seat.life.reconnecting()) {
            // Minestom has already cleared the instance by the time the quit task runs.
            Pos last = player.getPosition();
            if ((player.getInstance() == null || player.getInstance() == seat.raid.world())
                    && last.y() >= -32 && worlds.inside(seat.raid.pool().map(), last)) seat.resume = last;
            var loss = seat.avatar.loss(now, DisconnectAvatar.COMBAT_TICKS, downed, source);
            if (loss != null) {
                new Access(seat.raid).eliminated(id, loss.credit(), loss.reason());
                return;
            }
        }
        seat.avatar.detach(player, seat.name);
        if (seat.life.reconnecting() && !seat.life.expired(now) && now < seat.raid.end()) {
            squadNotice(id, seat, seat.contact.disconnected(seat.name));
        }
        if (seat.durable && !seat.life.expired(now) && now < seat.raid.end()) seat.avatar.show(seat.raid.world(), seat.resume);
    }

    /** Only a confirmed, live reconnect window permits a change to the lobby party. */
    private @Nullable UUID partyAbsence(Player actor, UUID target) {
        if (!canUseTerminal(actor) || loading.containsKey(target) || online.containsKey(target)
                || exchanging.contains(target) || settling.contains(target) || queue.queued(target)) return null;
        Seat seat = seats.get(target);
        if (seat == null || !seat.durable || !seat.life.reconnecting() || seat.life.waiting() || seat.life.pending()
                || seat.life.expired(now) || now >= seat.raid.end()) return null;
        return seat.avatar.partyTicket();
    }

    private boolean partyLobby(Player player) {
        return canUseTerminal(player) && !player.isRemoved() && !loading.containsKey(player.getUuid())
                && !practicing(player) && !replay.watching(player);
    }

    private void joinedFromQueue(Player player) {
        // The original signup is gone. Do not cancel the party that just received this player.
        queueFeedback.cancel(player.getUuid(), player);
        idle(player.getUuid(), "已取消自己的单人匹配，请由新队长重新报名。");
    }

    boolean partyInviteTarget(Player player) { return partyLobby(player) && parties.canInvite(player); }
    boolean queuedInvite(Player player) {
        return parties.waitingSolo(player) && parties.pending(player.getUuid(), now) != null;
    }

    void party(Player player, String[] args) {
        if (stopping || online.get(player.getUuid()) != player || !links.containsKey(player) || replay.watching(player)) return;
        if (practicing(player)) {
            player.sendMessage("练习期间无法操作小队。");
            return;
        }
        // Direct /party invocations can change the roster under an open deployment preview.
        // Its existing submit button must still revalidate and redraw the changed squad.
        if (args.length != 0) player.sendMessage(parties.command(player, args, now));
        else if (!canUseTerminal(player)) player.sendMessage("请先回到大厅，再查看小队。");
        else new PartyMenu(player, parties, () -> now, page -> terminal.show(player, page, "返回终端",
                () -> terminal.main(player), () -> canUseTerminal(player) && !replay.watching(player))).open(0);
    }

    boolean canUseTerminal(Player player) {
        UUID id = player.getUuid();
        return !stopping && online.get(id) == player && inLobby(id) && lobby.containsKey(id)
                && !seats.containsKey(id) && !settling.contains(id) && !exchanging.contains(id) && !transfers.busy(player);
    }

    boolean queued(Player p) { return queue.queued(p.getUuid()); }
    List<UUID> terminalRoster(Player p) { return List.copyOf(parties.group(p.getUuid())); }
    Parties.Roster terminalParty(Player p) { return parties.snapshot(p.getUuid()); }

    String terminalName(UUID id) {
        var member = online.get(id);
        return member == null || practicing(member) ? "离线队员" : network.name(member);
    }

    int terminalLevel(Player player) { return accounts.level(player.getUuid()); }

    String insuranceTerms() { return accounts.insuranceTerms(); }

    DeploymentPolicy.Quote terminalQuote(Player p, String tier) {
        return accounts.quote(p.getUuid(), tier);
    }

    @Nullable RaidAccess raidAccess(UUID id) {
        Seat seat = seats.get(id);
        return seat == null ? null : new Access(seat.raid);
    }

    boolean canUseRaidTerminal(Player player) {
        RaidAccess access = raidAccess(player.getUuid());
        return access != null && access.active(player);
    }

    void raidInfo(Player player) { raidInfo(player, 0, -1); }

    private void raidInfo(Player player, int first, int detail) {
        if (!canUseRaidTerminal(player) || player.getOpenInventory() != null) return;
        UUID id = player.getUuid();
        Seat seat = seats.get(id);
        var raid = seat.raid;
        var match = actions.get(raid.world());
        if (match == null) return;
        // Hold the seat identity, but sample position and personal eligibility anew on each update.
        Supplier<RaidInfo> read = () -> new RaidInfo(raid.exits(), player.getPosition(),
                accounts.access(id, seat.bag, packedCursor(player)), now, raid.end(), settings.switchSeconds(), match.downed(id));
        boolean list = detail < 0;
        var page = list ? read.get().list(first, next -> raidInfo(player, next, -1), index -> raidInfo(player, first, index))
                : read.get().detail(detail, () -> raidInfo(player, first, detail));
        terminal.showLiveText(player, page, list ? "‹ 返回行动终端" : "‹ 返回撤离列表",
                list ? () -> raidTerminal(player) : () -> raidInfo(player, first, -1),
                () -> seats.get(id) == seat && canUseRaidTerminal(player) && actions.get(raid.world()) == match
                        && player.getOpenInventory() == null,
                () -> list ? read.get().listText(first) : read.get().detailText(detail));
    }

    void condition(Player player) {
        if (!canUseRaidTerminal(player) || player.getOpenInventory() != null) return;
        UUID id = player.getUuid();
        Seat seat = seats.get(id);
        Actions match = actions.get(player.getInstance());
        if (match == null) return;
        ConditionMenu.open(terminal, player, catalog, seat.bag, match, () -> raidTerminal(player),
                () -> seats.get(id) == seat && canUseRaidTerminal(player) && actions.get(player.getInstance()) == match
                        && player.getOpenInventory() == null,
                choice -> {
                    if (choice.target() < 0) {
                        player.sendMessage("请先腾出一个口袋格位。");
                        return;
                    }
                    if (editable(player) != seat.bag || !player.getInventory().getCursorItem().isAir()
                            || !choice.select(seat.bag)) {
                        player.sendMessage("物资或格位已变化，请重新查看伤势详情。");
                        return;
                    }
                    int slot = choice.target();
                    if (choice.slot() != slot || player.getHeldSlot() != slot) match.switched(player);
                    if (choice.slot() != slot) equipment.render(player, seat.bag);
                    if (player.getHeldSlot() != slot) player.setHeldItemSlot((byte) slot);
                    player.sendMessage("已选中「" + catalog.name(choice.id()) + "」 · 快捷栏第 " + (slot + 1) + " 格");
                });
    }

    private void raidTerminal(Player player) {
        UUID id = player.getUuid();
        Seat seat = seats.get(id);
        if (seat == null || !canUseRaidTerminal(player)) return;
        Raid raid = seat.raid;
        var match = actions.get(raid.world());
        crates.get(raid.world()).cancel(player);
        var rows = raid.teamStatus().rows(seat.squad, seat.members, member -> {
            Seat mate = seats.get(member);
            if (mate == null || mate.raid != raid || mate.squad != seat.squad) return "状态未确认";
            // Vitals are detached before the write completes. Their default HP would look like a revive.
            if (mate.life.waiting() || settling.contains(member)) return "结算中 " + mate.name;
            Player current = online.get(member);
            if (current == null || !current.isOnline() || current.isRemoved()) return "离线 " + mate.name;
            if (!mate.durable || current.getInstance() != raid.world() || transfers.busy(current)) {
                return (mate.life.reconnecting() ? "重连中 " : "部署中 ") + mate.name;
            }
            return RaidTeamStatus.active(mate.name, match.downed(member), match.health(member));
        });
        // Vanilla leaves a large gap between consecutive plain-message blocks. Keep the three
        // lines together on a short screen, while the resource pack needs one row per tile slot.
        terminal.raid(player, seat.operator, cooldowns.left(id, now), match.condition(id),
                packs.rewardPanels(player) ? rows : List.of(String.join("\n", rows)), location(seat));
    }

    void useTerminal(Player p, Instance source) {
        if (p.getInstance() != source || p.getHeldSlot() != Cargo.TERMINAL) return;
        var session = practice.get(p.getUuid());
        if (session != null) session.menu();
        else if (canUseTerminal(p)) terminal.main(p);
        else if (canUseRaidTerminal(p)) raidTerminal(p);
    }

    Guide.@Nullable Step nextStep(Player player) {
        var profile = accounts.lobbyProfile(player.getUuid());
        return profile == null ? null : Guide.RULES.next(profile);
    }

    boolean trainingOffered(Player player) {
        var profile = accounts.lobbyProfile(player.getUuid());
        return course != null && profile != null && Guide.RULES.active(profile);
    }

    private void practice(Player p, boolean training) {
        UUID id = p.getUuid();
        if (!canUseTerminal(p)) {
            p.sendMessage("请先回到大厅。");
            return;
        }
        if (training && course == null) {
            p.sendMessage("训练场暂时不可用。");
            return;
        }
        if (training && cooldown.getOrDefault(id, 0L) > now) {
            p.sendMessage("训练场正在重置，" + (cooldown.get(id) - now + 19) / 20 + " 秒后再开始。");
            return;
        }
        cancel(id);
        equipment.close(p);
        var session = new Practice(this, p, training ? course : null, catalog, equipment, now, lobby.get(id).look());
        network.leaveLobby(p);
        parties.clearInvitations(id);
        stations.clearGuide(p);
        practice.put(id, session);
        lobby.remove(id);
        refreshTab = true;
        transfers.go(p, session.world, session.spawn(), session.warm(), () -> {
            if (practice.get(id) != session || stopping) return;
            try {
                session.arrive();
                links.get(p).practice(p, training ? ClientLink.PracticeBadge.TRAINING : ClientLink.PracticeBadge.RANGE);
                if (training) cooldown.put(id, now + Guide.RULES.cooldown);
            } catch (RuntimeException error) {
                LOG.warn("Preparing practice", error);
                end(session, null, "练习加载失败");
            }
        }, error -> {
            LOG.warn("Practice transfer failed", error);
            end(session, null, "练习加载失败");
        });
    }

    void end(Practice session, @Nullable TrainingSummary result, String message) {
        Player p = session.owner;
        UUID id = p.getUuid();
        if (!practice.remove(id, session)) return;
        transfers.cancel(p);
        hud.clear(p);
        session.close();
        String notice = message + " · 试用物资已归还，原配装已恢复。";
        if (result == null) {
            home(id, p, notice, null, null);
            return;
        }
        if (stopping || online.get(id) != p || !p.isOnline() || p.isRemoved()) return;
        if (result.outcome() == TrainingSummary.Outcome.COMPLETED) progress(p, Guide.Step.DEPLOY, Guide.Step.EXTRACT);
        // Bind the checklist to this transfer ticket. Once in the lobby, home restores the
        // inventory and completes the existing guide flow synchronously before any page opens.
        transfers.go(p, worlds.lobby(), worlds.home(), () -> {
            if (stopping || online.get(id) != p || p.getInstance() != worlds.lobby()) return;
            home(id, p, notice, null, null);
            try {
                result.show(this, terminal, p);
            } catch (RuntimeException error) {
                LOG.warn("Could not show training checklist for {}", id, error);
            }
        }, error -> {
            LOG.error("Practice return failed", error);
            p.kick(Component.text("大厅加载失败，请重新连接。"));
        });
    }

    void command(Player player, String[] args) {
        if (args.length == 0 || !args[0].equalsIgnoreCase("ui")) preview.cancel(player);
        if (stopping || !links.containsKey(player)) return;
        UUID id = player.getUuid();
        String sub = args.length == 0 ? "menu" : args[0].toLowerCase(Locale.ROOT);
        if (arrivals.watching(player)) {
            if (sub.equals("skip")) arrivals.skip(player, player.getInstance());
            else player.sendMessage("正在部署，按 Shift 跳过镜头。全员同时落地。");
            return;
        }
        if (args.length == 1 && sub.equals("report") && replay.receipt(player)) return;
        if (replay.command(player, sub)) return;
        var session = practice.get(id);
        if (session != null) {
            session.command(sub, args);
            return;
        }
        if (sub.equals("ui")) {
            if (args.length == 2) terminal.press(player, args[1]);
            return;
        }
        terminal.close(player);
        var layout = args.length == 2 && (sub.equals("menu") || sub.equals("deploy"))
                ? TerminalLayout.parse(args[1]) : null;
        if (layout != null && canUseTerminal(player)) terminal.layout(player, layout);
        if (sub.equals("menu") && canUseTerminal(player)) {
            terminal.main(player);
            return;
        }
        if ((sub.equals("menu") || sub.equals("operator") && args.length == 1) && canUseRaidTerminal(player)) {
            raidTerminal(player);
            return;
        }
        if (sub.equals("deploy") && (args.length == 1 || layout != null)) {
            if (canUseTerminal(player)) terminal.deploy(player);
            else player.sendMessage("请先回到大厅。");
            return;
        }
        switch (sub) {
            case "range", "training" -> practice(player, sub.equals("training"));
            case "guide" -> guide(player, args);
            case "fov" -> {
                if (args.length == 2 && args[1].equalsIgnoreCase("ok") && canUseTerminal(player) && !queued(player)) {
                    progress(player, Guide.Step.FOV);
                    player.sendMessage("已确认 FOV 特效。");
                } else player.sendMessage("请检查辅助功能中的 FOV 特效，回到大厅用 /cv fov ok 确认。");
            }
            case "skill" -> {
                Actions match = actions.get(player.getInstance());
                if (match == null || !canUseRaidTerminal(player)) player.sendMessage("技能只能在行动中使用。");
                else if (match.downed(id)) player.sendMessage("倒地时无法释放技能。");
                else if (seats.get(id).operator == null) player.sendMessage("暂无可用干员。");
                else match.skill(player, now);
            }
            case "operator" -> {
                if (args.length > 2) player.sendMessage("/cv operator [vanguard|medic|recon|engineer]");
                else operator(player, args.length == 2 ? args[1] : null, args.length == 1);
            }
            case "revive" -> {
                Actions match = actions.get(player.getInstance());
                if (match == null || !match.selfRevive(player)) player.sendMessage("当前无法自救。");
            }
            case "quote", "insurance" -> insurance(player, args);
            case "vitals" -> {
                Actions match = actions.get(player.getInstance());
                if (match == null) player.sendMessage("请在行动中查看状态。");
                else player.sendMessage(match.status(player));
            }
            case "queue", "deploy" -> enqueue(player, args);
            case "cancel" -> {
                if (!cancel(id)) player.sendMessage("你没有在排队。");
            }
            case "leave" -> {
                // A player cancelling a queue can cross the deployment boundary before the command arrives.
                if (!seats.containsKey(id)) {
                    if (args.length != 1 || !cancel(id)) player.sendMessage(queued(player) ? "请用 /cv cancel 取消匹配。" : "你已在大厅。");
                } else if (editable(player) == null || !canUseRaidTerminal(player)) {
                    player.sendMessage("请等待部署或结算完成。");
                } else if (args.length == 1) {
                    terminal.confirmSurrender(player);
                } else if (args.length == 2 && args[1].equalsIgnoreCase("confirm")) {
                    finish(id, "已放弃本次行动，未保护的配装已丢失。");
                } else {
                    player.sendMessage("输入 /cv leave 查看放弃行动的后果并确认。");
                }
            }
            case "party" -> party(player, Arrays.copyOfRange(args, 1, args.length));
            case "preset", "presets", "skins" -> cosmetics.open(player, !sub.equals("skins"));
            case "bounty", "bounties" -> bounty.open(player, 0);
            case "market" -> market.command(player, args);
            case "escort" -> escorts.command(player, args);
            case "hideout" -> hideout.open(player);
            case "expand" -> hideout.capacity(player);
            case "tasks", "season", "collection" -> rewards.command(player, sub, args);
            case "trader", "kit", "mail" -> trades.command(player, args[0].toLowerCase(Locale.ROOT));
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
            case "identity" -> player.sendMessage(identity.status(player));
            case "event" -> {
                var running = events.get(player.getInstance());
                if (!identity.admin(player)) player.sendMessage("没有管理局内事件的权限。");
                else if (running == null || !canUseRaidTerminal(player)) player.sendMessage("请先进入地图行动。");
                else {
                    try {
                        var kind = RaidEvents.Kind.valueOf(args.length == 2 ? args[1].toUpperCase(Locale.ROOT) : "");
                        if (!running.fire(kind, now)) player.sendMessage("本局暂时无法触发该事件。");
                    } catch (IllegalArgumentException invalid) {
                        player.sendMessage("/cv event " + Arrays.toString(RaidEvents.Kind.values()));
                    }
                }
            }
            case "instances" -> player.sendMessage(identity.admin(player) ? summary() : "没有查看对局统计的权限。");
            case "profile" -> player.sendMessage(accounts.summary(id));
            case "rank", "report" -> {
                if (settling.contains(id)) {
                    player.sendMessage("战报正在保存，请稍后查看。");
                } else if (args[0].equalsIgnoreCase("rank")) {
                    player.sendMessage(accounts.rank(id));
                } else {
                    int index = args.length == 1 ? 1 : args.length == 2 && args[1].matches("[0-9]{1,2}")
                            ? Integer.parseInt(args[1]) : 0;
                    player.sendMessage(accounts.report(id, index, false));
                }
            }
            case "exits", "extracts" -> {
                Seat seat = seats.get(id);
                if (seat == null || player.getInstance() != seat.raid.world() || settling.contains(id)) {
                    player.sendMessage("请在行动中查看撤离点。");
                } else {
                    ExitView.list(player, seat.raid.exits(), now, accounts.access(id, seat.bag, packedCursor(player)));
                }
            }
            case "status" -> {
                Seat seat = seats.get(id);
                player.sendMessage(seat == null ? (queue.queued(id) ? "匹配中" : "大厅") : location(seat));
            }
            case "competition" -> player.sendMessage(System.getenv("CRAFTOV_TOURNAMENT_ROSTER") == null
                    ? "比赛尚未开放。客户端版本声明不能作为参赛凭证。" : "比赛设备验证通过。");
            default -> player.sendMessage("地图 " + String.join("、", visibleMaps(player))
                    + "\n/cv guide 新手指引 · /cv training 训练行动 · /cv range 个人靶场"
                    + "\n/cv menu compact 三行终端 · /cv deploy compact 三行部署"
                    + "\n/cv tasks 每日任务 · /cv season 赛季通行证 · /cv collection 收藏室"
                    + "\n/cv operator 选择干员 · /cv skill 或潜行 + F 释放技能"
                    + "\n/cv hideout 藏身处 · /cv expand 仓库与安全箱扩容"
                    + "\n/cv trader 商人 · /cv market 交易行 · /cv escort 护航大厅 · /cv bounty 悬赏榜 · /cv kit 免费补给 · /cv mail 系统邮件"
                    + "\n/cv presets 配装方案 · /cv skins 外观与点券"
                    + "\n/cv stash 仓库与配装 · /cv bag 行动背包 · /cv secure 安全箱 · /cv mailbox 暂存箱"
                    + "\n/cv queue <地图> [NORMAL|CONFIDENTIAL|SECRET] [ranked]\n/cv queue <地图> <难度> <solo|trio> [casual|ranked] [fill|nofill]\n/cv cancel 取消匹配 · /cv status 行动状态 · /cv exits 撤离点情报 · /cv leave 确认是否放弃行动 · /party 组队"
                    + "\n/cv rank 查看等级与段位 · /cv report [序号] 查看个人战报");
        }
    }

    @Nullable Profile lobbyEditor(Player player) {
        return canUseTerminal(player) && !queued(player) ? accounts.lobbyProfile(player.getUuid()) : null;
    }

    java.util.OptionalInt marketLevel(UUID id) {
        // The in-memory seller may have a provisional level pending a settlement write.
        return standings.level(id);
    }

    void marketNotice(UUID id, String message) {
        Player player = online.get(id);
        if (player != null) player.sendMessage(message);
    }

    /** Block conflicting lobby writes and logins. An active seller may keep playing, but
     * their terminal outcome waits for the credit exactly as it would for a pending score. */
    boolean exchange(Set<UUID> ids, MarketBook.Order order, Consumer<MarketBook.Result> reply) {
        return withParticipants(ids, () -> accounts.exchange(ids, order), result -> result.refusal() == null,
                (result, error) -> reply.accept(error == null ? result : new MarketBook.Result(null, Map.of(), "交易档案不可用，请稍后核对")));
    }

    boolean placeBounty(UUID payer, UUID target, Consumer<@Nullable String> reply) {
        if (payer.equals(target)) return false;
        return withParticipants(Set.of(payer, target), () -> accounts.placeBounty(payer, target), ignored -> false,
                (reason, error) -> reply.accept(error == null ? reason : "悬赏档案暂不可用，请稍后核对。"));
    }

    private <T> boolean withParticipants(Set<UUID> ids, Supplier<CompletableFuture<T>> write,
                                         Predicate<T> redraw, BiConsumer<T, Throwable> reply) {
        if (stopping) return false;
        for (UUID id : ids) {
            Seat seat = seats.get(id);
            if (loading.containsKey(id) || exchanging.contains(id) || settling.contains(id) || queue.queued(id)
                    || transfers.busy(online.get(id)) || seat != null && (!seat.durable || seat.life.waiting())) return false;
        }
        exchanging.addAll(ids);
        for (UUID id : ids) {
            Seat seat = seats.get(id);
            if (seat != null) seat.life.reserve();
        }
        CompletableFuture<T> submitted;
        try {
            submitted = write.get();
        } catch (RuntimeException failure) {
            submitted = CompletableFuture.failedFuture(failure);
        }
        submitted.whenComplete((result, error) -> Server.next(() -> {
            exchanging.removeAll(ids);
            if (stopping) return;
            if (error != null) LOG.error("Account transaction failed for {}", ids, error);
            for (UUID id : ids) {
                Seat seat = seats.get(id);
                Player current = online.get(id);
                var deferred = deferredGuide.remove(id);
                if (deferred != null && error == null) {
                    var steps = deferred.toArray(Guide.Step[]::new);
                    if (current != null) progress(current, steps);
                    else accounts.guide(id, true, steps);
                }
                if (seat != null) seat.life.confirm(false, () -> {});
                else if (current == null) accounts.release(id);
                else if (error == null && redraw.test(result) && socialLobby(current)) {
                    // Practice and pending transfers own their projection until actual lobby arrival.
                    Cargo cargo = accounts.cargo(id, false);
                    lobby.put(id, cargo);
                    equipment.close(current);
                    equipment.render(current, cargo);
                }
                if (!settling.contains(id)) resumeLogin(id, null);
            }
            reply.accept(result, error);
        }));
        return true;
    }

    void operator(Player player, @Nullable String choice, boolean redraw) {
        UUID id = player.getUuid();
        var profile = canUseTerminal(player) && !queued(player) ? accounts.lobbyProfile(id) : null;
        if (profile == null) {
            player.sendMessage("请在大厅未排队时选择干员。");
            return;
        }
        if (choice == null) {
            terminal.operators(player, profile);
            return;
        }
        Operator op = Operator.find(choice);
        if (op == null || !profile.unlockedOperators.contains(op.id)) {
            player.sendMessage(op == null ? "未知干员。" : "该干员尚未解锁。");
            return;
        }
        equipment.close(player);
        submitLobbyEdit(player, () -> accounts.select(id, op), () -> {
            player.sendMessage("已选择干员 " + op.label + " · " + op.summary());
            if (redraw) operator(player, null, true);
        });
    }

    /** Share the settlement barrier with queueing, inventory edits and reconnects. */
    private void submitTrade(Player player, Trade trade, Runnable redraw) {
        submitLobbyEdit(player, () -> accounts.trade(player.getUuid(), trade), () -> {
            Cargo cargo = accounts.cargo(player.getUuid(), false);
            lobby.put(player.getUuid(), cargo);
            equipment.render(player, cargo);
            player.sendMessage(trade.result().message());
            redraw.run();
        });
    }

    void submitLobbyEdit(Player player, Supplier<CompletableFuture<Void>> write, Runnable success) {
        UUID id = player.getUuid();
        settling.start(id, null, write, error -> {
            if (stopping) return;
            if (online.get(id) != player) accounts.release(id);
            else if (error != null) failure(player, error);
            else success.run();
            resumeLogin(id, error);
        });
    }

    private void insurance(Player player, String[] args) {
        UUID id = player.getUuid();
        if (!inLobby(id) || busy(id)) {
            player.sendMessage("请在大厅未排队时查看或更改保险。");
            return;
        }
        String option = args.length > 1 ? args[1].toUpperCase(Locale.ROOT) : "NORMAL";
        if (args.length > 2) {
            player.sendMessage("/cv insurance [on|off] · /cv quote [难度]");
        } else if (args[0].equalsIgnoreCase("insurance") && (option.equals("ON") || option.equals("OFF"))) {
            boolean enabled = option.equals("ON");
            accounts.autoInsure(id, enabled).whenComplete((unused, error) -> Server.next(() -> {
                if (online.get(id) != player) return;
                if (error != null) failure(player, error);
                else player.sendMessage(enabled ? "自动投保已开启。" : "自动投保已关闭。");
            }));
        } else if (TIERS.contains(option)) {
            player.sendMessage(accounts.quote(id, option).summary());
            player.sendMessage(insuranceTerms());
            if (args[0].equalsIgnoreCase("insurance")) accounts.insuranceHistory(id).forEach(player::sendMessage);
        } else player.sendMessage("/cv insurance [on|off] · /cv quote [NORMAL|CONFIDENTIAL|SECRET]");
    }

    // The published map flag is authoritative, including for custom maps. Never cache a
    // signed permission on a party, menu or queue entry: it can expire before launch.
    boolean mayPlay(Player player, String map) {
        return worlds.maps().contains(map) && (!worlds.test(map) || settings.testMaps() || identity.admin(player));
    }

    List<String> visibleMaps(Player player) {
        return worlds.maps().stream().filter(map -> mayPlay(player, map)).toList();
    }

    Map<String, QueueCard> queueCards(Player viewer) {
        var cards = new TreeMap<String, QueueCard>();
        for (String map : visibleMaps(viewer)) {
            var waiting = new EnumMap<TerminalMenu.Tier, Integer>(TerminalMenu.Tier.class);
            for (var tier : TerminalMenu.Tier.values()) {
                if (worlds.allows(map, tier.name())) waiting.put(tier, queue.queuedCount(new Pool(map, tier.name())));
            }
            if (waiting.isEmpty()) continue; // A custom map may name only unknown tiers.
            cards.put(map, new QueueCard(worlds.name(map), worlds.duration(map) / 60,
                    queue.capacity(worlds.groups(map)), waiting));
        }
        return cards;
    }

    PartyReadiness readiness(UUID viewer, List<UUID> roster, String map, String tier, boolean ranked) {
        return PartyReadiness.check(viewer, roster, ranked,
                id -> inLobby(id) && !busy(id) && mayPlay(online.get(id), map),
                accounts::level, id -> accounts.quote(id, tier));
    }

    private void enqueue(Player player, String[] args) {
        UUID id = player.getUuid();
        String map = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "proving";
        String tier = args.length > 2 ? args[2].toUpperCase(Locale.ROOT) : "NORMAL";
        List<UUID> squad = parties.group(id);
        QueueOptions options = QueueOptions.parse(args, squad.size());
        if (options == null || !mayPlay(player, map) || !TIERS.contains(tier) || !worlds.allows(map, tier)) {
            player.sendMessage("无效地图、难度或排位参数。输入 /cv help 查看用法。");
            return;
        }
        boolean ranked = options.ranked();
        if (!options.trio() && squad.size() > 1) {
            player.sendMessage("单人行动需要先离开小队。");
            return;
        }
        if (!squad.getFirst().equals(id)) {
            player.sendMessage("只有队长可以排队。");
            return;
        }
        if (!inLobby(id) || busy(id)) {
            player.sendMessage("队员离线、正在匹配或还未回到大厅。");
            return;
        }
        var check = readiness(id, squad, map, tier, ranked);
        if (check.missing() > 0) {
            if (squad.size() == 1) player.sendMessage(check.personal());
            else {
                // The public ranked rule applies to the full roster. Never attach a refusal to a teammate's name.
                String rule = ranked ? "小队（" + String.join("、", squad.stream().map(this::terminalName).toList())
                        + "）· " + PartyReadiness.rankRequirement() + " · " : "";
                player.sendMessage(rule + check.status() + " · " + check.details() + " 请队员在部署页查看本人报价。");
            }
            return;
        }
        Pool pool = new Pool(map, tier);
        Squad signup = new Squad(squad, ranked, options.fill());
        if (!queue.enqueue(pool, signup, now)) {
            player.sendMessage("队员离线、正在匹配或还未回到大厅。");
            return;
        }
        for (UUID member : squad) {
            Player mate = online.get(member);
            preview.cancel(mate);
            parties.queued(member);
            terminal.queued(mate, map, tier, options, member.equals(id));
            equipment.close(mate);
            market.close(mate);
            links.get(mate).update(mate, Phase.QUEUED);
            queueFeedback.join(mate, pool, signup, worlds.name(map), settings.squads(), worlds.groups(map), now);
            mate.sendMessage("已加入匹配 " + map + " · " + tier + (ranked ? " · 排位" : " · 普通")
                    + (options.fill() ? " · 自动补位" : ""));
        }
    }

    private boolean inLobby(UUID id) {
        Player player = online.get(id);
        return player != null && player.isOnline() && player.getInstance() == worlds.lobby();
    }

    private boolean cancel(UUID id) {
        if (!queue.cancel(id)) return false;
        for (UUID member : parties.group(id)) {
            queueFeedback.cancel(member, online.get(member));
            idle(member, "已取消匹配。");
        }
        return true;
    }

    private QueueFeedback.Stage queueStage(Player player) {
        UUID id = player.getUuid();
        if (online.get(id) != player || !inLobby(id) || settling.contains(id) || practicing(player)
                || replay.watching(player)) return QueueFeedback.Stage.DONE;
        if (queue.queued(id)) return QueueFeedback.Stage.MATCHING;
        Seat seat = seats.get(id);
        return seat != null && !seat.life.waiting() && (!seat.durable || transfers.busy(player))
                ? QueueFeedback.Stage.DEPLOYING : QueueFeedback.Stage.DONE;
    }

    private void idle(UUID id, String message) {
        Player player = online.get(id);
        if (player == null) return;
        terminal.close(player);
        hud.clear(player);
        links.get(player).update(player, Phase.LOBBY);
        player.sendMessage(message);
    }

    // The ticket starts before the player leaves the lobby. The reverse transfer outlives
    // the session, so keep the private world isolated until the player actually arrives.
    private boolean practicing(Player player) {
        return practice.containsKey(player.getUuid()) || player.getInstance() instanceof PracticeWorld;
    }

    private boolean socialLobby(Player player) {
        UUID id = player.getUuid();
        return online.get(id) == player && !seats.containsKey(id) && !practice.containsKey(id)
                && player.getInstance() == worlds.lobby() && !transfers.busy(player);
    }

    private boolean listed(Player viewer, Player target) {
        if (viewer == target) return true;
        if (privateTab(viewer) || privateTab(target)) return false;
        return !seats.containsKey(viewer.getUuid()) || visible(viewer, target);
    }

    private boolean privateTab(Player player) {
        // A replay can release its session before the return transfer has reached the lobby.
        return arrivals.watching(player) || replay.watching(player) || practicing(player)
                || (transfers.busy(player) && !seats.containsKey(player.getUuid()));
    }

    private @Nullable Seat avatarSeat(Entity model) {
        UUID id = DisconnectAvatar.owner(model);
        if (id == null || stopping || settling.contains(id)) return null;
        Seat seat = seats.get(id);
        return seat != null && seat.durable && seat.raid.world() == model.getInstance()
                && !seat.life.waiting() && !seat.life.expired(now) && now < seat.raid.end()
                && seat.avatar.represents(model) ? seat : null;
    }

    private int avatarSquad(Entity model) {
        var seat = avatarSeat(model);
        return seat == null ? 0 : seat.squad;
    }

    private boolean visible(Player sender, Player receiver) {
        Seat from = seats.get(sender.getUuid());
        Seat to = seats.get(receiver.getUuid());
        return from == null ? to == null : to != null && to.raid == from.raid && from.squad == to.squad;
    }

    // Follow the original raid seat, never the current lobby party. A seat goes away before
    // a player can follow a live teammate, so a settled viewer needs a fresh camera check.
    private @Nullable Seat chatSeat(Player player, long sentAt) {
        if (online.get(player.getUuid()) != player || !player.isOnline() || player.isRemoved() || transfers.busy(player)) return null;
        Player active = replay.watching(player) ? replay.followedPlayer(player, sentAt) : player;
        if (active == null) return null;
        Seat seat = seats.get(active.getUuid());
        if (seat == null || !seat.members.contains(player.getUuid()) || !new Access(seat.raid).active(active)) return null;
        return seat;
    }

    // A replay and its follow camera share an instance. Capture the last live follow before
    // queuing the message so the next tick cannot add a sender or recipient mid-delivery.
    Runnable chatDelivery(Player player, Instance source, String message) {
        long sentAt = replay.chatSequence();
        return () -> chat(player, source, message, sentAt);
    }

    private void chat(Player player, Instance source, String message, long sentAt) {
        if (stopping || !links.containsKey(player) || player.getInstance() != source || transfers.busy(player)) return;
        boolean lobbyChat = socialLobby(player);
        Seat from = lobbyChat ? null : chatSeat(player, sentAt);
        if (!lobbyChat && from == null) return;
        if (network.blocked(player) || lobbyChat && network.selected(player, message)) return;
        String name = network.name(player);
        Component line = Component.text((lobbyChat ? "[大厅] " : "[小队] ")
                + identity.prefix(player) + name + " » " + message);
        if (from == null) {
            for (Player recipient : online.values()) if (socialLobby(recipient)) recipient.sendMessage(line);
            return;
        }
        // Never reveal a login name through the private camera while Meta is pending.
        boolean hideName = spectatorAliases && name.equalsIgnoreCase(player.getUsername());
        Component anonymous = hideName ? Component.text("[小队] " + (from.members.indexOf(player.getUuid()) + 1)
                + " 号 » " + message) : line;
        for (UUID id : from.members) {
            Player recipient = online.get(id);
            if (recipient == null) continue;
            Seat to = chatSeat(recipient, sentAt);
            if (to != null && to.raid == from.raid && to.squad == from.squad) {
                recipient.sendMessage(replay.watching(player) || replay.watching(recipient) ? anonymous : line);
            }
        }
    }

    void shutdown() {
        stopping = true;
        try (standings; stations) {
            for (Seat seat : List.copyOf(seats.values())) seat.avatar.clear();
            ground.values().forEach(GroundHandoff::close);
            ground.clear();
            arrivals.shutdown();
            replay.shutdown();
        } finally {
            accounts.shutdown();
        }
    }

    private @Nullable HangarOverlay hangarPanel(Player player) {
        if (!hud.compatible(player) || !canUseTerminal(player) || queued(player) || replay.watching(player)
                || player.getOpenInventory() != null) return null;
        UUID id = player.getUuid();
        Profile profile = accounts.lobbyProfile(id);
        if (profile == null) return null;
        return HangarOverlay.capture(profile, lobby.get(id).equippedValue(), stations.prompt(player));
    }

    void tick() {
        if (stopping) return;
        // Minestom unschedules a repeating task if an exception escapes the callback.
        try {
            now++;
            hud.beginTick(now);
            arrivals.tick(now);
            stations.tick(now);
            if (now % 200 == 0) market.tick();
            // Drain the previous input phase before the clock advances any exit. A valid down
            // or elimination must win over a simultaneous extraction deadline.
            swapKeys.tick(now);
            drainInputs();
            if (!practice.isEmpty()) tickPractice();
            if (now % 200 == 0) cooldown.values().removeIf(until -> until <= now);
            for (var entry : actions.entrySet()) {
                try {
                    entry.getValue().tick(now);
                    ground.get(entry.getKey()).tick(now);
                    crates.get(entry.getKey()).tick(now);
                    var running = events.get(entry.getKey());
                    if (running != null) running.tick(now);
                } catch (RuntimeException error) {
                    LOG.error("Updating raid {}", entry.getKey().getUuid(), error);
                }
            }
            // Presentation must never interrupt combat, crate updates or settlement.
            for (var entry : actions.entrySet()) {
                var raid = raids.get(entry.getKey());
                if (raid != null) replay.record(new Access(raid), entry.getValue().guards().bodies(), now);
            }
            preview.tick(now);
            inspection.tick(now);
            replay.tick(now);
            if (now % 5 == 0) {
                for (Launch launch : queue.poll(now, worlds::groups)) launch(launch);
                for (UUID id : List.copyOf(seats.keySet())) {
                    try {
                        advance(id, seats.get(id));
                    } catch (RuntimeException error) {
                        LOG.error("Updating seat {}", id, error);
                    }
                }
                for (Raid raid : raids.values()) {
                    // Personal sounds have been sent. Active-seat checks exclude players already settling.
                    alert(raid);
                    try {
                        ExitView.tick(raid.world(), raid.exits(), raid.blocks(), now, settings.ringRange());
                    } catch (RuntimeException error) {
                        LOG.error("Drawing exits for {}", raid.number(), error);
                    } finally {
                        raid.exits().endTick(now);
                    }
                }
                raids.values().removeIf(this::closeIfIdle);
            }
            if (now % 20 == 0) {
                for (UUID id : lobby.keySet()) {
                    Player player = online.get(id);
                    if (player != null && player.isOnline() && !busy(id)) accounts.announceInsurance(id, player::sendMessage);
                }
            }
            if (now % 200 == 0) {
                cooldowns.prune(now);
                accounts.retryClaims();
                for (var entry : lobby.entrySet()) {
                    Player p = online.get(entry.getKey());
                    if (p == null || p.getOpenInventory() != null || busy(entry.getKey())) continue;
                    int count = accounts.deliver(entry.getKey(), entry.getValue());
                    if (count > 0) {
                        save(p, entry.getValue());
                        p.sendMessage("保险理赔到账，已将 " + count + " 件装备放入暂存箱。");
                    }
                }
            }
            if (now % 5 == 0) {
                stations.guide(now, p -> canUseTerminal(p) && !queued(p) && !replay.watching(p)
                        && p.getOpenInventory() == null ? nextStep(p) : null, this::hangarPanel);
            }
            if (now % 900 == 0) {
                for (Player p : online.values()) {
                    if (!stations.guiding(p) && canUseTerminal(p) && !queued(p) && !replay.watching(p)
                            && p.getOpenInventory() == null) remind(p);
                }
            }
            if (now % 5 == 0) queueFeedback.tick(now, settings.waitSeconds(), this::queueStage);
            network.tick(now);
            if (now % 400 == 0) online.values().forEach(identity::refresh);
            if (now % 5 == 0) tab.avatars(online.values(), this::avatarSquad);
            if (refreshTab) {
                refreshTab = false;
                tab.refresh(online.values(), this::listed);
                tab.names(online.values(), this::listed, network::label);
            }
        } catch (RuntimeException error) {
            LOG.error("Craftov tick failed", error);
        } finally {
            hud.flush();
        }
    }

    boolean practiceMarker(Practice session, Player player, HitMarker marker) {
        return practice.get(player.getUuid()) == session && session.active(player) && hud.mark(player, marker);
    }

    void practiceOverlay(Player player, Cargo bag, Reticle reticle, HandProgress progress, boolean loan) {
        if (hud.compatible(player)) hud.handOnly(player, RaidOverlay.handOnly(catalog, bag, player.getHeldSlot(), reticle, progress, loan));
        else hud.clear(player);
    }

    private void tickPractice() {
        for (var session : List.copyOf(practice.values())) {
            try {
                session.tick(now);
            } catch (RuntimeException error) {
                LOG.warn("Practice failed", error);
                end(session, null, "练习异常结束");
            }
        }
    }

    private void alert(Raid raid) {
        var players = raid.world().getPlayers();
        if (players.isEmpty()) return;
        var cue = raid.alerts().poll(raid.end() - now);
        if (cue == null) return;
        var access = new Access(raid);
        for (Player player : players) {
            if (!access.active(player)) continue;
            try {
                cue.send(player, packs.loaded(player), seats.get(player.getUuid()).personalSounds.playedAt(now));
            } catch (RuntimeException error) {
                LOG.warn("Sending raid alert for {} to {}", raid.number(), player.getUuid(), error);
            }
        }
    }

    private boolean closeIfIdle(Raid raid) {
        if (raid.world().getPlayers().stream().anyMatch(Player::isOnline)
                || seats.values().stream().anyMatch(s -> s.raid == raid)) return false;
        try {
            replay.forget(raid.world());
            var running = events.remove(raid.world());
            if (running != null) running.close();
            var drops = ground.remove(raid.world());
            if (drops != null) drops.close();
            Actions match = actions.remove(raid.world());
            if (match != null) match.close();
            worlds.close(raid.world());
            crates.remove(raid.world());
            accounts.closeRaid(raid.world().getUuid().toString());
            LOG.info("Closed raid {}", raid.number());
            return true;
        } catch (RuntimeException error) {
            LOG.error("Closing raid {}", raid.number(), error);
            return false;
        }
    }

    private void launch(Launch launch) {
        String map = launch.pool().map();
        // A failed fee check may withdraw one signup, never its unrelated fill partners.
        List<Team> squads = new ArrayList<>();
        for (Team team : launch.squads()) {
            List<Squad> ready = new ArrayList<>();
            for (Squad signup : team.signups()) {
                // Rank gates registration only. Recheck availability and fees on each original signup.
                var members = signup.members();
                if (readiness(members.getFirst(), members, map, launch.pool().tier(), false).missing() == 0) ready.add(signup);
                else {
                    signup.members().forEach(id -> idle(id, "队员状态或费用条件已变化，已取消匹配。"));
                    escorts.withdraw(signup.members());
                }
            }
            if (!ready.isEmpty()) squads.add(new Team(ready));
        }
        if (squads.isEmpty()) return;
        String launching = null;
        try {
            var spawns = worlds.assignSpawns(map, squads.size(), localSpawnSeed == null
                    ? ThreadLocalRandom.current() : new java.util.Random(localSpawnSeed));
            var exits = new RaidExits(worlds.exits(map), now, ThreadLocalRandom.current());
            var instance = worlds.open(map);
            launching = instance.getUuid().toString();
            var raid = new Raid(++sequence, instance, launch.pool(), now + 20L * worlds.duration(map), exits,
                    new RaidBlocks(instance, worlds.doors(map), exits.switches.keySet()), new HashSet<>(), new RaidAlerts(),
                    new RaidTeamStatus());
            raids.put(raid.world(), raid);
            var access = new Access(raid);
            var match = new Actions(access, worlds.guards(map), cooldowns);
            ground.put(instance, new GroundHandoff(access, Server::next, icons::project, packs::loaded));
            actions.put(raid.world(), match);
            crates.put(raid.world(), new Crates(raid.world(), worlds.crates(map), launch.pool().tier(), catalog, menu,
                    id -> credit(id, DailyTasks.Kind.SEARCH), squadFinds(access), packs::loaded));
            if (!worlds.guards(map).spawns().isEmpty()) {
                events.put(instance, new RaidEvents(access, worlds.guards(map), match.guards(), exits,
                        crates.get(instance), now, raid.end(), ThreadLocalRandom.current()));
            }
            for (int i = 0; i < squads.size(); i++) {
                List<UUID> members = squads.get(i).members();
                String key = raid.world().getUuid().toString();
                accounts.contracts().lock(key, members);
                for (int member = 0; member < members.size(); member++) {
                    UUID id = members.get(member);
                    Seat seat = new Seat(raid, i + 1, spawns.get(i).member(member), members, squads.get(i).ranked(id),
                            network.name(online.get(id)),
                            accounts.cargo(id, true), now, accounts.personal(id, key, raid.pool(), worlds.test(map), now),
                            accounts.lobbyProfile(id));
                    network.leaveLobby(online.get(id));
                    lobby.remove(id);
                    seats.put(id, seat);
                    var quote = accounts.quote(id, raid.pool().tier());
                    seat.gear = quote.gear();
                    seat.initialSecure = seat.bag.secure().stream().mapToLong(catalog::gearValue).sum();
                    accounts.begin(id, key, raid.pool(), seat.bag, seat.squad).whenComplete((ignored, error) -> Server.next(() -> {
                        if (stopping || settling.contains(id) || seats.get(id) != seat) return;
                        if (error != null) {
                            LOG.error("Deployment snapshot failed for {}", id, error);
                            finish(id, "部署存档失败，行动作废。", null, true);
                            return;
                        }
                        seat.durable = true;
                        if (seat.avatar.detached() && !seat.life.expired(now) && now < seat.raid.end()) {
                            seat.avatar.show(seat.raid.world(), seat.resume);
                        }
                        Player current = online.get(id);
                        if (current != null && current.isOnline()) {
                            if (quote.entry() > 0 || quote.insured()) {
                                current.sendMessage("本局入场费 ◈" + quote.entry() + " · 已收保费 ◈" + quote.charged());
                                if (quote.insured() && quote.charged() < quote.premium()) {
                                    current.sendMessage("余额不足，本局装备未投保。");
                                }
                            }
                            deploy(current, seat);
                        }
                    }));
                }
            }
        } catch (RuntimeException error) {
            if (launching != null) accounts.contracts().abortLaunch(launching);
            LOG.error("Failed to open {}", map, error);
            for (Team squad : squads) for (UUID id : squad.members()) {
                if (seats.containsKey(id)) finish(id, "地图加载失败，本局作废。", null, true);
                else idle(id, "地图加载失败，本局作废。");
            }
        }
    }

    private String location(Seat seat) {
        Pos exit = worlds.exit(seat.raid.pool().map());
        return "行动 #" + seat.raid.number() + " · " + seat.raid.pool().map() + " · 小队 " + seat.squad
                + " · 常驻撤离点 " + exit.blockX() + " " + exit.blockY() + " " + exit.blockZ();
    }

    private @Nullable Cargo editable(Player player) {
        UUID id = player.getUuid();
        if (stopping || online.get(id) != player || !player.isOnline() || settling.contains(id)
                || transfers.busy(player) || queue.queued(id)) return null;
        Seat seat = seats.get(id);
        if (seat == null) return inLobby(id) && !exchanging.contains(id) ? lobby.get(id) : null;
        if (seat.life.waiting()) return null;
        Actions match = actions.get(seat.raid.world());
        if (match != null && match.downed(id)) return null;
        return seat.durable && player.getInstance() == seat.raid.world() ? seat.bag : null;
    }

    private void save(Player player, Cargo cargo) {
        accounts.save(player.getUuid(), cargo).whenComplete((ignored, error) -> {
            if (error != null) Server.next(() -> {
                if (online.get(player.getUuid()) == player) failure(player, error);
            });
        });
    }

    void motion(Player player, Instance source, Locomotion.Input input) {
        if (stopping || player.getInstance() != source || online.get(player.getUuid()) != player) return;
        var session = practice.get(player.getUuid());
        if (session != null && session.world == source) session.motion(input);
        else {
            var match = actions.get(source);
            if (match != null) match.motion(player, input);
        }
    }

    private boolean canInspect(Player player) {
        UUID id = player.getUuid();
        if (stopping || !player.isOnline() || player.isRemoved() || online.get(id) != player
                || transfers.busy(player) || replay.watching(player)) return false;
        if (player.getInstance() == worlds.lobby()) return partyLobby(player);
        Practice session = practice.get(id);
        if (session != null) return session.active(player);
        Seat seat = seats.get(id);
        if (seat == null || !activeSeat(player, seat)) return false;
        Actions match = actions.get(seat.raid.world());
        return match != null && !match.downed(id) && match.personalProgress(id) == null;
    }

    enum Input { INSPECT, SKILL, PRIMARY, SECONDARY, DROP, RELEASE, SWITCH, SWING, INTERACT, FOCUS_END }

    // An interaction animation and an explicit use may arrive in either order. Suppress only
    // ambiguous swings on the same connection in the same instance for this one input frame.
    private void drainInputs() {
        if (inputs.isEmpty()) return;
        try {
            for (Intent intent; (intent = inputs.poll()) != null;) {
                if (intent.action() == Input.INTERACT || intent.action() == Input.DROP) {
                    explicitUse.put(intent.player(), intent.source());
                }
                if (intent.action() != Input.INTERACT) inputFrame.add(intent);
            }
            for (Intent intent : inputFrame) {
                if (intent.action() == Input.SWING && explicitUse.get(intent.player()) == intent.source()) continue;
                try {
                    process(intent);
                } catch (RuntimeException error) {
                    LOG.warn("Invalid action for {}", intent.player().getUuid(), error);
                }
            }
        } finally {
            explicitUse.clear();
            inputFrame.clear();
        }
    }

    private record Intent(Player player, Instance source, Input action, int slot, ItemStack item) {}

    void input(Player player, Instance source, Input input) {
        if (stopping) return;
        if (source == worlds.lobby() && input != Input.SWITCH && input != Input.INSPECT
                && !(input == Input.SWING && player.getHeldSlot() == Cargo.KNIFE)) return;
        inputs.offer(new Intent(player, source, input, player.getHeldSlot(), player.getItemInMainHand()));
    }

    private void process(Intent intent) {
        Player player = intent.player();
        Input input = intent.action();
        if (intent.source() != player.getInstance() || online.get(player.getUuid()) != player) return;
        if (input == Input.SWITCH) {
            preview.switched(player);
            inspection.switched(player);
        }
        if (input == Input.INSPECT) {
            if (intent.slot() == Cargo.KNIFE) inspection.press(player, now);
            return;
        }
        if (input == Input.SWING && intent.slot() == Cargo.KNIFE) {
            preview.cancel(player);
            inspection.swing(player, now);
        }
        if (intent.source() == worlds.lobby()) return;
        if (input == Input.FOCUS_END) {
            // Preserve input order. The optional message can only end the sender's existing
            // view in the same slot and instance, never start an action or change inventory.
            ClientLink link = links.get(player);
            if (link == null || !link.acceptsFocusEnd() || player.getHeldSlot() != intent.slot()) return;
            input = Input.RELEASE;
        }
        // Operator input is seat-scoped. A hand animation can replace the display stack in
        // this frame, but must never invalidate the same player's operator shortcut.
        boolean held = input != Input.SWITCH && input != Input.RELEASE && input != Input.SKILL;
        if (held && player.getHeldSlot() != intent.slot()) return;
        var session = practice.get(player.getUuid());
        if (session != null && session.world == intent.source()) {
            // The course's trial slot is fixed, and ItemActions checks the authoritative
            // cargo again when a refill follows an earlier display update.
            if (input == Input.DROP || !held || player.getItemInMainHand() == intent.item()) session.input(input);
            return;
        }
        if (held && player.getItemInMainHand() != intent.item()) return;
        Actions match = actions.get(intent.source());
        if (match == null) return;
        switch (input) {
            case SKILL -> match.skill(player, now);
            case PRIMARY, SWING -> match.primary(player, now);
            case SECONDARY -> match.secondary(player);
            case DROP -> match.drop(player);
            case RELEASE -> match.release(player);
            case SWITCH -> match.switched(player);
        }
    }

    void pull(Player player, Instance source, BlockVec block) {
        UUID id = player.getUuid();
        var session = practice.get(id);
        if (!stopping && session != null && session.owner == player && session.world == source) {
            if (player.getHeldSlot() == Cargo.TERMINAL) session.menu();
            else session.interact(block);
            return;
        }
        Seat seat = seats.get(id);
        if (stopping || seat == null || !seat.durable || settling.contains(id) || online.get(id) != player
                || !player.isOnline() || player.isRemoved() || player.getInstance() != source
                || source != seat.raid.world() || now >= seat.raid.end() || seat.life.expired(now)) return;
        if (editable(player) == null) return;
        var exits = seat.raid.exits();
        var lever = exits.switches.get(block);
        if (!seat.raid.blocks().reachable(player.getPosition().add(0, player.getEyeHeight(), 0),
                new Pos(block).add(.5, .5, .5))) return;
        if (lever == null) {
            String result = seat.raid.blocks().door(block, seat.bag, catalog);
            if (result != null) {
                player.sendMessage(result);
                equipment.render(player, seat.bag);
            }
            return;
        }
        if (exits.outage(now) > 0) {
            player.sendMessage("电网故障，电闸暂时无法使用 · " + exits.outage(now) + " 秒后恢复");
            return;
        }
        if (!exits.pull(lever, now, settings.switchSeconds())) {
            player.sendMessage(lever.name() + " 已经开启");
            return;
        }
        seat.raid.blocks().power(lever.block(), true);
        source.playSound(Sound.sound(Key.key("craftov:world.switch"), Sound.Source.BLOCK, 3f, 1f),
                block.x(), block.y(), block.z());
        source.sendMessage(Component.text(lever.name() + " 已拉下 · " + settings.switchSeconds() + " 秒后撤离，区域内的人一同离开"));
    }

    private void credit(UUID id, DailyTasks.Kind event) {
        var messages = accounts.task(id, event);
        Player player = online.get(id);
        if (player != null) messages.forEach(player::sendMessage);
    }

    private BiConsumer<Player, List<LootPickups.Find>> squadFinds(Access access) {
        var feed = new SquadFeed(catalog);
        return (player, items) -> {
            Seat source = seats.get(player.getUuid());
            if (source != null && source.members.size() > 1 && access.active(player)) {
                squadNotice(player.getUuid(), source, feed.found(source.squad, source.name, items));
            }
        };
    }

    private void squadNotice(UUID sender, Seat source, SquadFeed.@Nullable Notice line) {
        if (line == null || stopping) return;
        var access = new Access(source.raid);
        for (UUID id : source.members) {
            if (id.equals(sender)) continue;
            Player viewer = online.get(id);
            Seat mate = seats.get(id);
            if (viewer == null || mate == null || mate.raid != source.raid || mate.squad != source.squad
                    || !access.active(viewer)) continue;
            try {
                if (!access.showNotice(viewer, source.name, line.summary(), line.color())) {
                    viewer.sendMessage(line.chat());
                }
            } catch (RuntimeException error) {
                // A closing connection must not interrupt another seat's transfer or settlement.
                LOG.warn("Sending squad notice to {}", id, error);
            }
        }
    }

    void search(Player player, Entity target) {
        UUID id = player.getUuid();
        Seat seat = seats.get(id);
        if (seat == null) return;
        if (target instanceof Player teammate) {
            Actions match = actions.get(seat.raid.world());
            if (match != null) match.assist(player, teammate);
            return;
        }
        Crates worldCrates = crates.get(seat.raid.world());
        if (worldCrates == null) return;
        worldCrates.search(player, target, seat.bag, seat.luck, seat.operator,
                () -> canUseRaidTerminal(player) && editable(player) == seat.bag
                        && seat.raid.blocks().reachable(player.getPosition().add(0, player.getEyeHeight(), 0),
                        target.getPosition().add(0, target.getBoundingBox().height() / 2, 0)),
                () -> equipment.render(player, seat.bag));
    }

    private void briefBounties(Player player, Seat viewer) {
        var targets = new ArrayList<String>();
        seats.forEach((id, seat) -> {
            if (seat.raid != viewer.raid || settling.contains(id)) return;
            var mark = accounts.mark(id, false, seat.ranked, seat.gear);
            if (mark == null || mark.total() == 0) return;
            String value = Trader.money(mark.total());
            targets.add(seat.name + " " + value);
            if (seat == viewer) player.sendMessage("你身上有 " + value + " 的悬赏，本局玩家已收到提示。");
        });
        if (!targets.isEmpty()) player.sendMessage("本局悬赏 · " + String.join("、", targets));
    }

    private void collectBounty(Award award, Seat victim) {
        if (award.mark == null || award.mark.total() <= 0) return;
        Seat scorer = award.seat;
        long amount = accounts.collect(award.id, victim.raid.world().getUuid().toString(), award.mark);
        if (amount == 0) return;
        String message = scorer.name + " 领取了 " + victim.name + " 的悬赏 " + Trader.money(amount);
        for (Player viewer : victim.raid.world().getPlayers()) {
            Seat member = seats.get(viewer.getUuid());
            // The defeated seat is already detached from the map of participants.
            boolean involved = member != null && member.raid == victim.raid
                    && (member.squad == scorer.squad || member.squad == victim.squad);
            if (involved || viewer.getUuid().equals(award.mark.id())) viewer.sendMessage(message);
            if (viewer.getUuid().equals(award.id)) {
                viewer.playSound(Sound.sound(Key.key("craftov:ui.sell"), Sound.Source.MASTER, 1f, 1f));
            }
        }
    }

    private void deploy(Player player, Seat seat) {
        if (seat.life.waiting() || settling.contains(player.getUuid())) return;
        terminal.close(player);
        menu.close(player);
        equipment.close(player);
        refreshTab = true;
        stations.clearGuide(player);
        if (!seat.life.reconnecting() && arrivals.begin(player, seat.life, seat.started, seat.raid.pool().map(), seat.resume,
                () -> land(player, seat))) {
            links.get(player).update(player, Phase.ENTRY);
            return;
        }
        land(player, seat);
    }

    private void land(Player player, Seat seat) {
        if (stopping || online.get(player.getUuid()) != player || seats.get(player.getUuid()) != seat
                || seat.life.waiting() || settling.contains(player.getUuid()) || !player.isOnline() || player.isRemoved()) return;
        refreshTab = true;
        tab.deploy(player, seat.raid.world(), seat.squad, seat.members);
        transfers.go(player, seat.raid.world(), seat.resume, () -> {
            UUID id = player.getUuid();
            if (stopping || online.get(id) != player || seats.get(id) != seat || settling.contains(id)
                    || player.getInstance() != seat.raid.world() || !player.isOnline() || player.isRemoved()) return;
            if (seat.life.expired(now) || now >= seat.raid.end()) {
                // Loading can outlive the reconnect deadline between two normal heartbeats.
                advance(id, seat);
                return;
            }
            boolean returning = seat.life.reconnecting();
            if (!returning && seat.luck != null && seat.luck.boostAtDeploy() > 0) {
                player.sendMessage("补偿局 · 搜索时更容易额外出现金色和红色物资，还剩 " + seat.luck.boostAtDeploy() + " 局。");
            }
            if (!returning) {
                accounts.contracts().arrived(id, seat.raid.world().getUuid().toString());
                progress(player, Guide.Step.DEPLOY);
                briefBounties(player, seat);
            } else {
                // Check before arrived() clears the original disconnect deadline.
                seat.grace.start(now);
            }
            seat.avatar.clear();
            seat.life.arrived();
            squadNotice(id, seat, seat.contact.returned(seat.name));
            equipment.render(player, seat.bag);
            boolean firstLanding = false;
            if (!returning) {
                var pool = seat.raid.pool();
                firstLanding = seat.admission.landed(player, packs.loaded(player), worlds.name(pool.map()), pool.tier(),
                        seat.squad, seat.members.size(), now, seat.raid.end(), seat.raid.exits(), links.get(player).detailed());
            }
            player.sendMessage(location(seat) + " · " + RaidAdmission.directions(firstLanding && seat.guideExit));
            player.sendMessage("撤离保留配装，放弃或超时仅保留安全箱。试用物资无法带出。");
            links.get(player).update(player, Phase.RAID);
        }, error -> {
            LOG.warn("Deployment failed", error);
            if (seat.avatar.detached()) {
                // A failed reconnect is not a void raid. Retain the original disconnect deadline.
                player.kick(Component.text("重连加载失败，请在原剩余时间内重试。"));
            } else finish(player.getUuid(), "部署失败，返回大厅。", null, true);
        });
    }

    private void advance(UUID id, Seat seat) {
        if (settling.contains(id) || seat.life.waiting()) return;
        Raid raid = seat.raid;
        if (now >= raid.end() || seat.life.expired(now)) {
            seat.missing = seat.life.expired(now) || seat.avatar.detached() || !online.containsKey(id);
            String reason = seat.life.expired(now) ? "断线超时" : "行动超时";
            finish(id, seat.missing ? "失踪（" + reason + "）" : "行动超时。");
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
        Actions match = actions.get(raid.world());
        if (match != null && match.downed(id)) {
            seat.hold.reset();
            links.get(player).update(player, Phase.RAID);
            display(player, seat, match, null, Component.empty());
            return;
        }
        var access = accounts.access(id, seat.bag, packedCursor(player));
        var update = raid.exits().advance(seat.hold, pos, now, access);
        var step = update.step();
        if (step != null && step.ready()) {
            long fee = step.gate().exit.fee();
            finish(id, "撤离成功，已返回大厅。" + (fee > 0 ? " 已支付 ◈" + fee : ""), step.gate(), false);
            return;
        }
        if (step != null && step.blocked() == null) {
            links.get(player).update(player, Phase.EXTRACTING);
            seat.personalSounds.play(player, packs.loaded(player), step);
            var exit = step.gate().exit;
            if (step.started() && exit.fee() > 0) {
                player.sendMessage("付费撤离：撤离时扣除 ◈" + exit.fee() + "（余额 ◈" + access.balance() + "）");
            }
        } else {
            links.get(player).update(player, Phase.RAID);
        }
        display(player, seat, match, ExitView.target(update, settings.switchSeconds()), ExitView.compass(update, pos));
    }

    private void display(Player player, Seat seat, @Nullable Actions match, RaidHud.@Nullable Target target, Component compass) {
        String map = seat.raid.pool().map();
        RaidHud.View view = new RaidHud.View(worlds.name(map), seat.resume, seat.raid.end() - now,
                worlds.duration(map) * 20L, target, seat.squad, teammates(seat), compass);
        if (match == null) {
            hud.update(player, view, null);
            return;
        }
        UUID id = player.getUuid();
        int flags = (match.downed(id) ? HudFrame.DOWN : 0) | (match.exhausted(id) ? HudFrame.TIRED : 0)
                | (match.overloaded(id) ? HudFrame.HEAVY : 0);
        boolean graphics = hud.compatible(player);
        ActionClock clock = graphics ? ActionClock.capture(target, match.personalProgress(id)) : null;
        boolean down = (flags & HudFrame.DOWN) != 0;
        ClientLink link = links.get(player);
        boolean enhanced = link.drawsHud(player, now);
        if (down) {
            if (clock != null) hud.handOnly(player, RaidOverlay.countdown(clock));
            else hud.hide(player);
            if (!enhanced) return;
        }
        String prompt = !down && clock == null && graphics ? match.prompt(player, seat.luck) : "";
        if (!enhanced) {
            hud.update(player, view, new RaidHud.Status(match.health(id), match.stamina(id), flags,
                    seat.operator == null ? "" : seat.operator.skill, cooldowns.left(id, now), seat.guideExit),
                    graphics ? RaidOverlay.capture(catalog, seat.bag, player.getHeldSlot(),
                            match.condition(id), match.stamina(id), flags, match.reticle(player), match.progress(player), prompt, clock) : null,
                    TerminalMenu.Tier.valueOf(seat.raid.pool().tier()).label,
                    seat.operator == null ? "" : seat.operator.label, graphics ? seat.bag.equippedValue() : 0);
            return;
        }
        var frame = RaidHud.snapshot(view, match.health(id), match.stamina(id), flags);
        if (link.detailed()) {
            Operator operator = seat.operator;
            var states = view.mates().stream().limit(2).map(mate -> mate.position() == null ? HudFrame.DISCONNECTED
                    : mate.down() ? HudFrame.DOWNED : mate.health()).toList();
            var cooldown = cooldowns.progress(id, now, operator);
            frame = frame.withDetail(new HudFrame.Detail(operator == null ? "" : operator.label,
                    operator == null ? "" : operator.skill, cooldown.remaining(), cooldown.duration(), states,
                    link.conditionEnabled() ? RaidOverlay.condition(catalog, seat.bag, match.condition(id)) : null));
        }
        player.sendPluginMessage("craftov:hud", frame.encode());
        link.sentHud(down);
        if (down) return;
        if (graphics) {
            hud.handOnly(player, RaidOverlay.capture(catalog, seat.bag, player.getHeldSlot(), null, 100, 0,
                    match.reticle(player), match.progress(player), prompt, clock));
        } else hud.hide(player);
    }

    private List<RaidHud.Mate> teammates(Seat viewer) {
        // The original squad is immutable. A former member may already be in a different raid.
        List<RaidHud.Mate> mates = new ArrayList<>(2);
        for (UUID id : viewer.members) {
            Seat mate = seats.get(id);
            if (mate == null || mate == viewer || mate.raid != viewer.raid || mate.squad != viewer.squad
                    || mate.life.waiting() || settling.contains(id)) continue;
            Player player = online.get(id);
            if (player == null || !player.isOnline() || player.isRemoved()) {
                mates.add(new RaidHud.Mate(mate.name, null));
            } else if (player.getInstance() == viewer.raid.world()) {
                Actions match = actions.get(viewer.raid.world());
                mates.add(new RaidHud.Mate(mate.name, player.getPosition(),
                        match == null ? 100 : match.health(id), match != null && match.downed(id)));
            }
        }
        return mates;
    }

    private boolean packedCursor(Player player) {
        ItemStack cursor = player.getInventory().getCursorItem();
        if (cursor.isAir() || !catalog.backpackModel(cursor.get(DataComponents.ITEM_MODEL))) return false;
        return cursor.get(DataComponents.CONTAINER, List.of()).stream().anyMatch(item -> !item.isAir())
                || !cursor.get(DataComponents.BUNDLE_CONTENTS, List.of()).isEmpty();
    }

    private void finish(UUID id, String message) {
        finish(id, message, null, false);
    }

    /** Reserve a place before writing. Only the tick thread owns the gate and pending set. */
    static final class Settlements {
        private final Set<UUID> pending = new HashSet<>();
        private final Executor tick;

        Settlements(Executor tick) { this.tick = tick; }
        boolean contains(UUID id) { return pending.contains(id); }

        boolean startRaid(UUID id, SeatLifecycle life, RaidExits.@Nullable Gate gate,
                          Supplier<@Nullable CompletableFuture<Void>> write, Consumer<@Nullable Throwable> complete) {
            if (!life.pending()) return start(id, gate, write, complete);
            if (gate != null && gate.lever == null) return false;
            // Death and shared departures are final now. Keep the login lock through credit
            // confirmation, the subsequent write and its tick callback, without a gap.
            return start(id, gate, () -> {
                var ready = new CompletableFuture<Void>();
                life.defer(() -> ready.complete(null));
                return ready.thenCompose(ignored -> write.get());
            }, complete);
        }

        boolean start(UUID id, RaidExits.@Nullable Gate gate, Supplier<@Nullable CompletableFuture<Void>> write,
                      Consumer<@Nullable Throwable> complete) {
            if (!pending.add(id)) return false;
            boolean reserved = false;
            boolean submitted = false;
            try {
                if (gate != null) {
                    gate.reserve();
                    reserved = true;
                }
                CompletableFuture<Void> saved = write.get();
                if (saved == null) return false;
                saved.whenComplete((ignored, error) -> tick.execute(() -> {
                    pending.remove(id);
                    if (error != null && gate != null) gate.release();
                    complete.accept(error);
                }));
                submitted = true;
                return true;
            } finally {
                // Ineligibility and synchronous failures have no callback to unlock the seat.
                if (!submitted) {
                    pending.remove(id);
                    if (reserved) gate.release();
                }
            }
        }
    }

    private int alongside(Player player, Seat seat) {
        for (UUID id : seat.members) {
            if (id.equals(player.getUuid())) continue;
            if (seat.raid.extracted().contains(id)) return 1;
            Player mate = online.get(id);
            Seat other = seats.get(id);
            if (other != null && other.raid == seat.raid && mate != null && mate.isOnline()
                    && (other.extracting || !other.life.waiting() && !settling.contains(id))
                    && mate.getInstance() == seat.raid.world() && player.getInstance() == seat.raid.world()
                    && player.getPosition().distanceSquared(mate.getPosition()) <= 256) return 1;
        }
        return 0;
    }

    private void finish(UUID id, String message, RaidExits.@Nullable Gate gate, boolean cancelled) {
        Seat seat = seats.get(id);
        if (seat == null || settling.contains(id) || seat.life.waiting()) return;
        Player previous = online.get(id);
        String outcome = gate == null ? message : "撤离成功 · " + gate.exit.name();
        var progress = new RaidProgress(worlds.name(seat.raid.pool().map()), outcome, seat.ranked, seat.missing,
                (int) ((now - seat.started) / 20));
        boolean started;
        try {
            long finishedAt = now;
            boolean packed = previous != null && packedCursor(previous);
            int mates = gate != null && previous != null ? alongside(previous, seat) : 0;
            String raidKey = seat.raid.world().getUuid().toString();
            // A delayed defeat credit must not allow later arrivals to dilute an existing escort share.
            var payment = cancelled ? null : accounts.contracts().payment(id, raidKey, gate != null);
            started = settling.startRaid(id, seat.life, gate, () -> accounts.settle(id, raidKey,
                    gate == null ? null : gate.exit, packed, cancelled, seat.bag, progress, seat.luck, mates, finishedAt,
                    seat.receipt, payment),
                    error -> settled(id, seat, gate, message, cancelled, error));
        } catch (RuntimeException error) {
            settled(id, seat, gate, message, cancelled, error);
            return;
        }
        if (!started) {
            // Only a personal exit can be retried. Death holds its login lock through the write.
            if (seat.life.pending()) return;
            seat.hold.reset();
            // The account recheck rejected this exit. Keep both HUD surfaces and the live seat.
            if (previous != null) {
                links.get(previous).update(previous, Phase.RAID);
                previous.sendMessage("撤离条件已变化，未扣费。");
            }
            return;
        }
        seat.avatar.clear();
        seat.extracting = gate != null;
        Actions match = actions.get(seat.raid.world());
        if (match != null) match.remove(id);
        if (previous != null && !replay.watching(previous)) detach(previous, seat);
    }

    private void detach(Player player, Seat seat) {
        arrivals.cancel(player);
        seat.admission.clear(player, now);
        if (player.getInstance() == seat.raid.world() && player.getPosition().y() >= -32) {
            seat.resume = player.getPosition();
        }
        terminal.close(player);
        hud.clear(player);
        var link = links.get(player);
        if (link != null && seat.life.waiting()) link.stopHud(player);
        transfers.cancel(player);
        menu.close(player);
        equipment.close(player);
    }

    private void settled(UUID id, Seat seat, RaidExits.@Nullable Gate gate, String message, boolean cancelled, @Nullable Throwable error) {
        if (!seats.remove(id, seat)) return;
        boolean offlineLoss = seat.avatar.detached() || seat.life.reconnecting();
        seat.avatar.clear();
        if (stopping) return;
        // Include offline settlements before release. Never publish a provisional score.
        if (error == null && !cancelled) {
            seat.raid.teamStatus().committed(id, seat.squad, seat.name, gate != null, seat.missing);
            if (gate == null && (seat.missing || offlineLoss)) {
                squadNotice(id, seat, seat.contact.lost(seat.name, seat.missing));
            }
            Profile settled = accounts.lobbyProfile(id);
            if (settled != null) standings.update(settled);
        }
        if (error != null) accounts.contracts().failed(id, seat.raid.world().getUuid().toString());
        if (error == null && seat.receipt.payment != null) escorts.paid(seat.receipt.payment, gate != null);
        if (gate == null && error == null && !cancelled && !seat.receipt.remains.isEmpty()) {
            var containers = crates.get(seat.raid.world());
            if (containers != null) containers.leavePlayer(seat.resume, seat.name + " 的遗留物资", seat.receipt.remains);
        }
        if (gate != null && error == null) {
            seat.raid.extracted().add(id);
            for (String name : seat.receipt.found) {
                for (Player viewer : worlds.lobby().getPlayers()) {
                    if (canUseTerminal(viewer) && !viewer.getUuid().equals(id)) {
                        viewer.sendMessage("★ " + seat.name + " 成功带出收藏品「" + name + "」！");
                    }
                }
            }
        }
        Award award = seat.award;
        if (award != null && seats.get(award.id()) == award.seat()) {
            Seat scorer = award.seat();
            scorer.life.confirm(error == null, () -> {
                accounts.score(award.id(), "kills");
                credit(award.id(), DailyTasks.Kind.PLAYER_KILL);
                if (!cancelled) collectBounty(award, seat);
                Player player = online.get(award.id());
                // A deferred departure already removed the HUD. Its original connection can
                // still receive the receipt before confirm() releases the terminal write.
                if (cancelled || stopping || player == null || player != award.connection()
                        || !player.isOnline() || player.isRemoved() || player.getInstance() != scorer.raid.world()) return;
                String receipt = "已击败 " + seat.name + "。";
                if (scorer.life.waiting()) player.sendMessage(receipt);
                else if (activeSeat(player, scorer)) new Access(scorer.raid).scoreNotice(player, seat.name, receipt);
            });
        }
        Player current = online.get(id);
        if (current == null) {
            parties.leave(id);
            accounts.release(id);
        } else if (error != null) {
            failure(current, error);
        } else {
            if (seat.luck != null && seat.luck.boostGranted() > 0) {
                current.sendMessage("接下来 " + seat.luck.boostGranted() + " 局可获得金色和红色物资概率补偿。");
            }
            if (gate != null) {
                for (String name : seat.receipt.found) current.sendMessage("收藏室新收录 · " + name);
                seat.receipt.messages.forEach(current::sendMessage);
            }
            if (seat.receipt.seasonReminder != null && current.isOnline() && !current.isRemoved()) {
                current.sendMessage(Component.text(seat.receipt.seasonReminder, NamedTextColor.GOLD));
                String sound = packs.loaded(current) ? "craftov:ui.levelup" : "minecraft:entity.player.levelup";
                current.playSound(Sound.sound(Key.key(sound), Sound.Source.MASTER, .8f, 1.2f));
            }
            Component report = cancelled ? null : accounts.report(id, 1, true);
            var screen = cancelled || seat.missing ? null : resultScreen(id, seat, gate != null);
            var summary = screen != null && replay.watching(current) ? screen.spectatorSummary(current.getUuid()) : null;
            if (replay.saved(current, summary, () -> home(id, current, "已返回大厅。", report, screen))) {
                links.get(current).update(current, Phase.LOBBY);
                current.sendMessage(message);
            } else home(id, current, message, report, screen);
            if (gate != null) current.playSound(Sound.sound(Key.key("craftov:extract.success"), Sound.Source.MASTER, 1f, 1f));
        }
        resumeLogin(id, error);
    }

    private void resumeLogin(UUID id, @Nullable Throwable error) {
        Login attempt = loading.remove(id);
        if (attempt != null && attempt.player().isOnline()) {
            Player waiting = attempt.player();
            if (error == null) join(waiting);
            else failure(waiting, error);
        }
        if (error != null) LOG.error("Settlement failed for {}", id, error);
    }

    private @Nullable SettlementScreen resultScreen(UUID id, Seat seat, boolean extracted) {
        Profile profile = accounts.lobbyProfile(id);
        if (profile == null) return null;
        try {
            var match = actions.get(seat.raid.world());
            return SettlementScreen.capture(profile, extracted, Math.addExact(seat.gear, seat.initialSecure),
                    seat.bag, seat.receipt, catalog, seat.award == null ? null : seat.award.seat().name,
                    seat.started, match == null ? null : match.recap(id));
        } catch (RuntimeException error) {
            LOG.warn("Could not prepare raid result for {}", id, error);
            return null;
        }
    }

    private void home(UUID id, Player player, String message, @Nullable Component report, @Nullable SettlementScreen screen) {
        if (stopping || online.get(id) != player) return;
        transfers.cancel(player);
        refreshTab = true;
        if (player.isRemoved() || !player.isOnline()) return;
        Runnable arrived = () -> {
            if (online.get(id) != player) return;
            tab.clear(player);
            Cargo cargo = accounts.cargo(id, false);
            lobby.put(id, cargo);
            equipment.render(player, cargo);
            refreshTab = true;
            idle(id, message);
            progress(player);
            if (report != null) player.sendMessage(report);
            // Present on this arrival, never on a timer that could replace a newer dialog or login.
            if (screen != null && !replay.watching(player)) {
                try {
                    screen.show(this, terminal, player);
                } catch (RuntimeException error) {
                    LOG.warn("Could not show raid result for {}", id, error);
                }
            }
        };
        if (player.getInstance() == worlds.lobby()) {
            arrived.run();
            return;
        }
        transfers.go(player, worlds.lobby(), worlds.home(), arrived, error -> {
            LOG.error("Lobby transfer failed", error);
            player.kick(Component.text("大厅加载失败，请重新连接。"));
        });
    }
}
