package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.hud.HitMarker;
import net.infnetwork.snowball.craftov.minestom.encounter.movement.Locomotion;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.ActionCues;
import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.encounter.items.ItemActions;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.world.PracticeWorld;
import net.infnetwork.snowball.craftov.minestom.world.PracticeWorld.Course;
import net.infnetwork.snowball.craftov.minestom.cosmetic.Looks;
import net.kyori.adventure.text.Component;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.block.Block;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Logger;

/** One connection's borrowed kit, targets and objectives. No live profile or raid seat is held. */
final class Practice implements RaidAccess {
    private static final Logger LOG = Logger.getLogger(Practice.class.getName());
    private static final List<Pos> COURSE_TARGETS = List.of(new Pos(22.5, 65, -6.5), new Pos(30.5, 65, -16.5),
            new Pos(38.5, 65, -26.5));
    private static final List<Pos> RANGE_TARGETS = List.of(new Pos(4.5, 65, -18), new Pos(14.5, 65, -18),
            new Pos(24.5, 65, -18), new Pos(4.5, 65, -28), new Pos(14.5, 65, -28), new Pos(24.5, 65, -28),
            new Pos(4.5, 65, -38), new Pos(14.5, 65, -38), new Pos(24.5, 65, -38));
    private final Game game;
    final Player owner;
    final PracticeWorld world;
    private final @Nullable Course course;
    private final LootCatalog catalog;
    private final Looks.Display look;
    private final CargoMenu equipment;
    private final @Nullable Locomotion movement;
    private final ItemActions items = new ItemActions(this);
    private final RangeBar rangeBar = new RangeBar(this::objective);
    private final Set<Target> targets = new HashSet<>();
    private final long started, deadline;
    private Cargo bag;
    private boolean ready, looted, refilled, injured, bandage, splint;
    private int attempts, hits, previous;
    private long now, departure;
    private @Nullable TerminalDialog visible;

    Practice(Game game, Player player, @Nullable Course course, LootCatalog catalog, CargoMenu equipment, long now, Looks.Display look) {
        this.look = look;
        this.game = game;
        owner = player;
        this.course = course;
        this.catalog = catalog;
        this.equipment = equipment;
        this.now = now;
        started = now;
        deadline = course == null ? Long.MAX_VALUE : now + 20L * course.seconds();
        kit(false);
        world = new PracticeWorld(course);
        movement = course == null ? new Locomotion(this, null, p -> visible != null || items.focusing(p)) : null;
    }

    private void kit(boolean alternate) {
        bag = Cargo.practice(catalog, look);
        var item = trial(alternate ? "m4c" : "k47", 1);
        item.ammoType = alternate ? "ammo_556_m855" : "ammo_762_ps";
        item.ammo = previous = course == null ? 30 : 8;
        if (course != null) item.optic = "optic_reddot";
        lend(item);
        if (course == null) lend(trial(item.ammoType, 60));
    }

    private ItemRecord trial(String id, int count) {
        var item = catalog.create(id, count);
        item.test = true;
        return item;
    }

    private void lend(ItemRecord item) {
        if (!bag.accept(item, -1)) throw new IllegalStateException("Invalid practice kit: " + item.id);
    }

    Pos spawn() { return course == null ? PracticeWorld.RANGE : course.spawn(); }
    List<Pos> warm() {
        if (course == null) return RANGE_TARGETS;
        return List.of(COURSE_TARGETS.get(0), COURSE_TARGETS.get(1), COURSE_TARGETS.get(2), course.crate(),
                new Pos(15, 65, 10), new Pos(45, 65, 10), new Pos(60, 65, 10), new Pos(course.lever()), course.exit().center());
    }

    void arrive() {
        if (!world.getBlock(spawn().sub(0, 1, 0)).isSolid()) throw new IllegalStateException("Empty practice spawn");
        if (course != null) {
            if (!world.getBlock(course.lever()).compare(Block.LEVER)) throw new IllegalStateException("Missing training lever");
            world.change(course.crate().asBlockVec(), Block.BARREL);
        }
        List<Pos> points = course == null ? RANGE_TARGETS : COURSE_TARGETS;
        for (int i = 0; i < points.size(); i++) {
            Target target = new Target(points.get(i), course == null ? i % 3 : -1, i / 3);
            targets.add(target);
            target.setInstance(world, target.start).getNow(null);
            if (target.visual != null) target.visual.spawn(target.start);
        }
        ready = true;
        owner.setHeldItemSlot((byte) 0);
        sync(owner);
        if (course == null) game.progress(owner, Guide.Step.RANGE);
        owner.sendMessage("已进入" + name() + " · 仅限本人 · 试用物资无法带出 · /cv leave 返回大厅");
        hint();
    }

    String name() { return course == null ? "个人靶场" : "训练行动"; }
    private String objective() {
        if (!ready) return "正在加载";
        if (course == null) {
            var step = game.nextStep(owner);
            if (step == Guide.Step.FOV || step == Guide.Step.MODULE) return step.hint + " · 第 9 格右键菜单";
            return "命中 " + hits + " 次 · 第 9 格右键打开练习菜单";
        }
        if (!looted) return "右键搜索前方物资箱，领取试用物资";
        if (hits < 3) return "第 1 格 · 按住右键聚焦，左键点亮虚拟目标 " + hits + "/3";
        if (!refilled) return "第 1 格 · 按 Q 补充一次";
        if (!injured) return "穿过前方的训练走廊";
        if (!bandage || !splint) return "模拟受创 · 右键使用" + (!bandage ? "绷带" : "夹板");
        if (departure == 0) return "右键拉下训练场电闸";
        return "站入绿色撤离区 · " + Math.max(0, (departure - now + 19) / 20) + " 秒";
    }
    private void hint() { owner.sendMessage(name() + " · " + objective()); }

    /** The input phase precedes the practice tick. Publish its latest confirmation
     * after the other HUD writers, then resume the live objective once it expires. */
    static final class RangeBar {
        private final Supplier<String> objective;
        private @Nullable String pending;
        private boolean itemHint;
        private long nextObjective;

        RangeBar(Supplier<String> objective) { this.objective = objective; }

        void hit(String label, int total) {
            pending = "命中" + label + " · 共 " + total + " 次";
            LOG.fine(pending);
        }

        // Inputs precede tick(), while completion notices arrive inside it. Both
        // use the clock of the poll that would otherwise replace the notice.
        void itemHintSent() { itemHint = true; }

        @Nullable String poll(long tick) {
            if (pending != null || itemHint) {
                String line = pending;
                pending = null;
                itemHint = false;
                nextObjective = tick + 30;
                return line;
            }
            if (tick < nextObjective || nextObjective == 0 && tick % 20 != 0) return null;
            nextObjective = tick + 20;
            return objective.get();
        }
    }

    void motion(Locomotion.Input input) {
        if (movement != null && visible == null) movement.input(owner, input);
    }

    void tick(long tick) {
        now = tick;
        if (!active(owner)) return;
        if (now >= deadline) {
            finish(TrainingSummary.Outcome.TIMEOUT, "练习结束 · 训练超时");
            return;
        }
        if (owner.getPosition().y() < 60) {
            game.end(this, null, "练习结束");
            return;
        }
        if (visible == null) items.tick(now);
        game.practiceOverlay(owner, bag, items.reticle(owner), items.progress(owner), canBorrowSupply(owner));
        if (movement != null) movement.tick(now);
        if (course == null) {
            boolean packed = packLoaded(owner);
            for (Target target : targets) target.advance(now, packed);
            String line = rangeBar.poll(now);
            if (line != null) owner.sendActionBar(Component.text(line));
            return;
        }
        if (hits == 3 && refilled && !injured && owner.getPosition().x() >= 51) {
            injured = true;
            hint();
        } else if (departure != 0 && now >= departure) {
            if (course.exit().contains(owner.getPosition())) {
                finish(TrainingSummary.Outcome.COMPLETED, "训练撤离成功 · 搜索、目标、补充、恢复、拉闸、撤离全部完成");
                return;
            }
            departure = 0;
            power(false);
            owner.sendMessage("错过撤离，请重新拉闸。");
        }
        if (now % 20 == 0) owner.sendActionBar(Component.text(objective()));
    }

    private boolean near(BlockVec block) {
        return owner.getPosition().add(0, owner.getEyeHeight(), 0).distanceSquared(block.add(.5, .5, .5)) <= 25;
    }

    void interact(BlockVec block) {
        if (visible != null || course == null || !active(owner) || !near(block)) return;
        if (block.equals(course.crate().asBlockVec()) && !looted) {
            var page = new TerminalDialog(null, "训练物资箱");
            page.button("领取全部", "试用补充物资、绷带和夹板", () -> {
                if (looted || !near(block)) return;
                lend(trial("ammo_762_ps", 60));
                lend(trial("bandage", 2));
                lend(trial("splint", 1));
                looted = true;
                world.change(block, Block.AIR);
                sync(owner);
                openGate(15);
            });
            show(page);
        } else if (block.equals(course.lever()) && bandage && splint && departure == 0) {
            departure = now + Guide.RULES.countdown;
            power(true);
            hint();
        }
    }

    private void power(boolean on) {
        var block = course.lever();
        world.change(block, world.getBlock(block).withProperty("powered", Boolean.toString(on)));
    }

    private void openGate(int x) {
        for (int y = 65; y <= 67; y++) for (int z = 9; z <= 11; z++) world.change(new BlockVec(x, y, z), Block.AIR);
        hint();
    }

    @Override public boolean canBorrowSupply(Player player) {
        return player == owner && (looted || course == null) && bag.at(3) == null;
    }

    void input(Game.Input action) {
        if (visible != null || !active(owner)) return;
        switch (action) {
            case PRIMARY, SWING -> { if (course == null || looted && hits < 3) items.primary(owner); }
            case SECONDARY -> {
                if (!items.secondary(owner)) heal();
            }
            case DROP -> {
                // A beginner may use up every trial supply before finishing the three targets.
                if (canBorrowSupply(owner)) {
                    lend(trial(bag.at(0).ammoType, 60));
                    sync(owner);
                }
                items.dropKey(owner);
            }
            case RELEASE -> items.release(owner);
            case SWITCH -> items.switched(owner);
            case SKILL -> { /* Practice never spends a raid cooldown. */ }
        }
    }

    private void heal() {
        int slot = owner.getHeldSlot();
        var item = bag.at(slot);
        if (!injured || item == null) return;
        if (item.id.equals("bandage") && !bandage) bandage = true;
        else if (item.id.equals("splint") && !splint) splint = true;
        else return;
        bag.consume(slot, item, 1);
        sync(owner);
        if (bandage && splint) openGate(60);
        else hint();
    }

    void command(String sub, String[] args) {
        if (sub.equals("leave") || sub.equals("lobby") || sub.equals("range") && args.length == 2 && args[1].equals("leave")) {
            finish(TrainingSummary.Outcome.LEFT, "已退出" + name());
        } else if (!active(owner)) hint();
        else if (sub.equals("ui") && args.length == 2 && visible != null) {
            Runnable action = visible.action(args[1]);
            if (action == null) return;
            hide();
            action.run();
        } else if (sub.equals("menu") || course == null && sub.equals("range")) menu();
        else if (sub.equals("status") || sub.equals("vitals") || sub.equals("exits")) hint();
        else if (sub.equals("fov") && args.length == 2 && args[1].equalsIgnoreCase("ok")) {
            game.progress(owner, Guide.Step.FOV);
            owner.sendMessage("已确认 FOV 特效。");
        } else owner.sendMessage("练习期间不可用，请用 /cv leave 返回大厅。");
    }

    void menu() {
        if (!active(owner)) return;
        var page = new TerminalDialog(null, name());
        page.info(List.of(Component.text(objective())), "", null);
        if (course == null) {
            page.button("试装配件", "仅对当前试用物品生效", () -> {
                bag.at(0).optic = "optic_reddot";
                sync(owner);
                game.progress(owner, Guide.Step.MODULE);
                owner.sendMessage("已试装配件 · 离开靶场后归还。");
            });
            page.button("试用套装一", "更换并补充试用物资", () -> swap(false));
            page.button("试用套装二", "更换并补充试用物资", () -> swap(true));
        }
        page.button("返回大厅", "归还全部试用物资", () -> finish(TrainingSummary.Outcome.LEFT, "已退出" + name()));
        show(page);
    }

    private void swap(boolean alternate) {
        items.remove(owner.getUuid());
        kit(alternate);
        sync(owner);
        owner.sendMessage("已更换试用套装。");
    }

    private void show(TerminalDialog page) {
        // Vanilla dialogs do not count as inventories for ItemActions. Cancel the old
        // hand before presenting either the equipment menu or the supply crate.
        items.switched(owner);
        visible = page;
        owner.showDialog(page.build("关闭", () -> {}));
    }

    private void hide() {
        if (visible != null && owner.isOnline()) owner.closeDialog();
        visible = null;
    }

    private void finish(TrainingSummary.Outcome outcome, String message) {
        var summary = course != null && active(owner)
                ? new TrainingSummary(owner.getUuid(), outcome, (now - started) / 20, attempts, hits,
                        looted, refilled, bandage, splint, departure > now)
                : null;
        game.end(this, summary, message);
    }

    void close() {
        ready = false;
        try {
            hide();
            if (movement != null) movement.close();
            for (var target : targets) if (target.visual != null) target.visual.close();
            items.close();
            if (owner.isOnline()) owner.sendActionBar(Component.empty());
        } finally {
            world.close();
        }
    }

    @Override public boolean inside(Pos pos) { return world.inside(pos); }
    @Override public PracticeWorld world() { return world; }
    @Override public boolean marker(Player player, HitMarker marker) { return game.practiceMarker(this, player, marker); }
    @Override public boolean pointerEnabled(Player p) { return game.pointerEnabled(p); }
    @Override public boolean packLoaded(Player p) { return game.packLoaded(p); }
    @Override public String map() { return course == null ? "range" : "training"; }
    @Override public String tier() { return "TRAINING"; }
    @Override public LootCatalog catalog() { return catalog; }
    @Override public Collection<Player> players() { return List.of(owner); }
    @Override public boolean active(Player p) {
        return ready && p == owner && owner.isOnline() && !owner.isRemoved() && owner.getInstance() == world;
    }
    @Override public @Nullable Cargo inventory(UUID id) { return owner.getUuid().equals(id) ? bag : null; }
    @Override public boolean allies(UUID a, UUID b) { return true; }
    @Override public boolean downed(UUID id) { return false; }
    @Override public void hit(Player victim, @Nullable UUID source, double points, String cause) {}
    @Override public void defeated(Player user, Entity npc) {}
    @Override public void eliminated(UUID id, @Nullable UUID source, String cause) {}

    @Override public void itemHintSent(Player player) {
        if (course == null && player == owner) rangeBar.itemHintSent();
    }

    @Override public void sync(Player p) {
        int current = bag.at(0).ammo;
        if (course != null && looted && !refilled && current > previous) {
            refilled = true;
            if (hits == 3) openGate(45);
        }
        previous = current;
        equipment.render(owner, bag);
        owner.getInventory().setItemStack(Cargo.TERMINAL, ItemStack.of(Material.COMPASS)
                .withCustomName(Component.text(name() + " · 右键菜单 / 返回大厅")));
    }

    @Override public void cast(Player p, double points, double range) {
        if (!active(p)) return;
        if (course != null) attempts++;
        if (course != null && !items.focused(p)) {
            owner.sendMessage("请先按住右键聚焦虚拟目标。");
            return;
        }
        if (course == null) items.presentCast(p);
        if (!(owner.getLineOfSightEntity(range, targets::contains) instanceof Target target) || target.downUntil > now) return;
        if (course != null) {
            if (target.lit) return;
            items.presentCast(p);
            target.lit = true;
            target.setGlowing(true);
            hits++;
            if (hits == 3 && refilled) openGate(45);
            else hint();
        } else {
            hits++;
            target.score(points);
            rangeBar.hit(target.label(), hits);
        }
        ActionCues.hit(this, p);
    }

    private final class Target extends Entity {
        final Pos start;
        final int lane, row;
        final @Nullable RangeVisual visual;
        double hp = Guide.RULES.hp;
        long downUntil;
        boolean lit;

        Target(Pos pos, int lane, int row) {
            super(lane == 0 ? EntityType.ARMOR_STAND : EntityType.HUSK);
            this.start = pos;
            this.lane = lane;
            this.row = row;
            setHasPhysics(false);
            setNoGravity(true);
            if (lane < 0) {
                visual = null;
                set(DataComponents.CUSTOM_NAME, Component.text(label()));
                setCustomNameVisible(true);
            } else {
                setInvisible(true);
                setSilent(true);
                visual = new RangeVisual(owner, lane, row, label(), getBoundingBox().width(), packLoaded(owner));
            }
        }

        String label() {
            return switch (lane) {
                case 0 -> "固定靶";
                case 1 -> "复位靶";
                case 2 -> "移动靶";
                default -> "训练目标";
            };
        }

        void score(double points) {
            if (lane == 1 && (hp -= points) <= 0) {
                downUntil = now + Guide.RULES.downTicks;
                teleport(start.sub(0, 2, 0));
            }
            if (visual != null) visual.hit(now, hp, downUntil, packLoaded(owner));
        }

        void advance(long tick, boolean packed) {
            if (lane == 1 && downUntil != 0 && tick >= downUntil) {
                downUntil = 0;
                hp = Guide.RULES.hp;
                teleport(start);
            } else if (lane == 2 && tick % 2 == 0) {
                double x = Math.abs(tick * Guide.RULES.speeds.get(row) / 20 % 12 - 6) - 3;
                Pos at = start.add(x, 0, 0);
                teleport(at);
                if (visual != null) visual.move(at);
            }
            if (visual != null) visual.tick(tick, packed);
        }
    }
}
