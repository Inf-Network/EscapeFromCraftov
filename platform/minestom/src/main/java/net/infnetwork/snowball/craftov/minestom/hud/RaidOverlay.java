package net.infnetwork.snowball.craftov.minestom.hud;

import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.Vitals;
import net.infnetwork.snowball.craftov.minestom.encounter.items.ItemActions;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.kyori.adventure.text.Component;
import org.jspecify.annotations.Nullable;

import java.util.List;

/** Restores the Paper vitals and hand panels on connections that loaded the matching atlas. */
public record RaidOverlay(int health, int stamina, boolean heavy, int helmet, int armor, int headGrade, int bodyGrade,
                          List<Vitals.Injury> injuries, boolean pain, String held, int remaining,
                          int reserve, String supply, String mode, int capacity, boolean loan, Reticle reticle, HandProgress progress, String prompt, @Nullable ActionClock clock) {
    static final RaidOverlay EMPTY = new RaidOverlay(-1, 100, false, -1, -1, 0, 0,
            List.of(), false, "", 0, 0, "", "", 0, false, Reticle.HIDDEN, HandProgress.IDLE, "", null);
    private static final int PALE = 0xE9E5DA, MUTED = 0xA4AAB3, GOLD = 0xF2B544, RED = 0xE5484D, GREEN = 0x7FD1AE;
    private static final String[] PARTS = {"head", "chest", "stomach", "right_arm", "left_arm", "right_leg", "left_leg"};
    private static final List<String> LABELS = List.of("头部", "胸部", "腹部", "右臂", "左臂", "右腿", "左腿");

    public static RaidOverlay countdown(ActionClock clock) {
        return new RaidOverlay(-1, 100, false, -1, -1, 0, 0, List.of(), false, "", 0, 0, "", "", 0, false,
                Reticle.HIDDEN, HandProgress.IDLE, "", clock);
    }

    public static RaidOverlay handOnly(LootCatalog catalog, Cargo bag, int slot, Reticle reticle, HandProgress progress) {
        return handOnly(catalog, bag, slot, reticle, progress, false);
    }

    public static RaidOverlay handOnly(LootCatalog catalog, Cargo bag, int slot, Reticle reticle, HandProgress progress, boolean loan) {
        return capture(catalog, bag, slot, null, 100, 0, reticle, progress, "", null, loan);
    }

    public static RaidOverlay capture(LootCatalog catalog, Cargo bag, int slot, Vitals.@Nullable Condition condition,
                                      int stamina, int flags, Reticle reticle, HandProgress progress, String prompt, @Nullable ActionClock clock) {
        return capture(catalog, bag, slot, condition, stamina, flags, reticle, progress, prompt, clock, false);
    }

    private static RaidOverlay capture(LootCatalog catalog, Cargo bag, int slot, Vitals.@Nullable Condition condition,
                                       int stamina, int flags, Reticle reticle, HandProgress progress, String prompt,
                                       @Nullable ActionClock clock, boolean loan) {
        ItemRecord hand = slot == 0 || slot == 1 ? bag.at(slot) : null;
        boolean visible = hand != null && catalog.category(hand.id) == LootCatalog.Category.WEAPON;
        String supply = visible ? hand.ammoType : null;
        var readout = visible ? ItemActions.readout(hand, bag) : null;
        return new RaidOverlay(condition == null ? -1 : condition.health(), stamina, (flags & HudFrame.HEAVY) != 0,
                percent(catalog, bag.at(Cargo.HEAD)), percent(catalog, bag.at(Cargo.ARMOR)),
                catalog.grade(bag.at(Cargo.HEAD)), catalog.grade(bag.at(Cargo.ARMOR)),
                condition == null ? List.of() : condition.injuries(), condition != null && condition.painkillerSeconds() > 0, visible ? catalog.name(hand.id) : "",
                visible && hand.ammo != null ? hand.ammo : 0, readout == null ? 0 : readout.reserve(),
                supply == null ? "" : catalog.name(supply), readout == null ? "" : readout.continuous() ? "全自动" : "单发",
                readout == null ? 0 : readout.capacity(), loan && visible && slot == 0, reticle, visible ? progress : HandProgress.IDLE, prompt, clock);
    }

    // A progress frame must not re-evaluate injuries, timers, valuation or navigation.
    RaidOverlay refreshHand(LootCatalog catalog, Cargo bag, int slot, Reticle nextReticle, HandProgress action) {
        ItemRecord item = slot == 0 || slot == 1 ? bag.at(slot) : null;
        if (item == null && held.isEmpty() && reticle == nextReticle) return this;
        if (item != null && held.equals(catalog.name(item.id)) && reticle == nextReticle && progress.equals(action)
                && remaining == (item.ammo == null ? 0 : item.ammo)) return this;
        var changed = handOnly(catalog, bag, slot, nextReticle, action);
        return new RaidOverlay(health, stamina, heavy, helmet, armor, headGrade, bodyGrade, injuries, pain,
                changed.held, changed.remaining, changed.reserve, changed.supply, changed.mode, changed.capacity, changed.loan, changed.reticle, changed.progress, prompt, clock);
    }

    private static int percent(LootCatalog catalog, @Nullable ItemRecord item) {
        if (item == null) return -1;
        double max = catalog.durability(item.id);
        return max <= 0 || item.dura == null ? 100 : Math.clamp((int) Math.ceil(item.dura * 100 / max), 0, 100);
    }

    private void vitals(OverlayAtlas layer) {
        layer.icon(2, "panel_vitals");
        int[] states = new int[PARTS.length];
        boolean bleed = false, severe = false, fracture = false;
        for (var entry : injuries) {
            int index = LABELS.indexOf(entry.part());
            if (index < 0) continue;
            int state = entry.heavyBleed() ? 2 : entry.lightBleed() ? 1 : 0;
            states[index] = entry.fracture() ? state > 0 ? 4 : 3 : state;
            bleed |= entry.lightBleed();
            severe |= entry.heavyBleed();
            fracture |= entry.fracture();
        }
        for (int i = 0; i < PARTS.length; i++) layer.icon(5, "body_" + PARTS[i] + "_" + states[i]);
        layer.icon(24, "hp_empty");
        layer.bar(24, "hp_bar", health);
        layer.icon(24, "armor_empty");
        layer.icon(58, "armor_empty");
        layer.bar(24, "helmet_bar", helmet);
        layer.bar(58, "armor_bar", armor);
        if (severe || bleed) layer.icon(60, severe ? "icon_heavy" : "icon_bleed");
        if (fracture) layer.icon(70, "icon_fracture");
        if (pain) layer.icon(80, "icon_pain");
        layer.text("1_2", 24, 36, health <= 30 ? RED : health <= 60 ? GOLD : GREEN, "❤ " + health);
        layer.text("4_5", 24, 32, PALE, "盔" + headGrade);
        layer.text("4_5", 58, 32, 0x8AB4F8, "甲" + bodyGrade);
        if (heavy || stamina < 100) {
            layer.icon(-51, "stamina_empty");
            layer.bar(-50, heavy ? "stamina_bar_heavy" : "stamina_bar", stamina);
        }
    }

    Component render(@Nullable OverlayBoard board) { return render(board, null); }

    Component render(@Nullable OverlayBoard board, @Nullable HitMarker marker) { return render(board, marker, 0); }

    Component render(@Nullable OverlayBoard board, @Nullable HitMarker marker, int directions) {
        return render(board, marker, directions, null);
    }

    Component render(@Nullable OverlayBoard board, @Nullable HitMarker marker, int directions, @Nullable DefeatBadge badge) {
        OverlayAtlas layer = new OverlayAtlas();
        if (board != null) board.draw(layer);
        if (health >= 0) vitals(layer);
        if (!held.isEmpty()) {
            layer.icon(-120, "panel_weapon");
            layer.text("1_7", -6, -110, PALE, held);
            layer.text("2_8", -80, -38, remaining == 0 ? RED : 0xFFFFFF, Integer.toString(remaining));
            layer.text("4_10", -78, 42, MUTED, "／" + reserve);
            layer.text("5_11", -6, -30, GOLD, mode);
            if (progress != HandProgress.IDLE) progress.draw(layer);
            else if (remaining <= 0) layer.text("6_12", -6, -110, RED, reserve > 0 || loan ? "弹匣空 [Q] 换弹" : "无弹药");
            else if ((reserve > 0 || loan) && remaining <= Math.max(1, capacity * 3L / 10)) {
                layer.text("6_12", -6, -110, GOLD, "弹药不足 [Q] 换弹");
            } else if (reticle == Reticle.FOCUSED) layer.text("6_12", -6, -110, GREEN, "瞄准中");
            else layer.text("6_12", -6, -110, MUTED, supply);
        }
        if (clock == null) layer.prompt(prompt);
        else clock.draw(layer);
        reticle.draw(layer);
        if (directions != 0) IncomingArcs.draw(layer, directions);
        if (marker != null) marker.draw(layer);
        if (badge != null) badge.draw(layer);
        return layer.build();
    }
}
