package net.infnetwork.snowball.craftov.minestom.hud;

import net.infnetwork.snowball.craftov.core.hud.HandFrame;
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
public record RaidOverlay(int health, int stamina, boolean heavy, HudFrame.@Nullable Condition condition, String held, int remaining,
                          int reserve, String supply, String mode, int capacity, boolean loan, Reticle reticle, HandProgress progress, String prompt, @Nullable ActionClock clock) {
    static final RaidOverlay EMPTY = new RaidOverlay(-1, 100, false, null, "", 0, 0, "", "", 0, false,
            Reticle.HIDDEN, HandProgress.IDLE, "", null);
    private static final int PALE = 0xE9E5DA, MUTED = 0xA4AAB3, GOLD = 0xF2B544, RED = 0xE5484D, GREEN = 0x7FD1AE;
    // Keep the atlas paint order. The wire assigns the lower bit of each pair to the left limb.
    private record Part(String label, String icon, int bit) {}
    private static final List<Part> PARTS = List.of(
            new Part("头部", "head", 1), new Part("胸部", "chest", 1 << 1), new Part("腹部", "stomach", 1 << 2),
            new Part("右臂", "right_arm", 1 << 4), new Part("左臂", "left_arm", 1 << 3),
            new Part("右腿", "right_leg", 1 << 6), new Part("左腿", "left_leg", 1 << 5));

    public static RaidOverlay countdown(ActionClock clock) {
        return new RaidOverlay(-1, 100, false, null, "", 0, 0, "", "", 0, false,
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
                condition == null ? null : condition(catalog, bag, condition), visible ? catalog.name(hand.id) : "",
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
        return new RaidOverlay(health, stamina, heavy, condition,
                changed.held, changed.remaining, changed.reserve, changed.supply, changed.mode, changed.capacity, changed.loan, changed.reticle, changed.progress, prompt, clock);
    }

    /** The same private sample feeds the atlas and the negotiated HUD, without reading the hand or squad. */
    public static HudFrame.Condition condition(LootCatalog catalog, Cargo bag, Vitals.Condition vitals) {
        var helmet = bag.at(Cargo.HEAD);
        var armor = bag.at(Cargo.ARMOR);
        int bleeding = 0, heavyBleeding = 0, fractures = 0;
        for (var injury : vitals.injuries()) {
            for (var part : PARTS) {
                if (!part.label.equals(injury.part())) continue;
                if (injury.lightBleed()) bleeding |= part.bit;
                if (injury.heavyBleed()) heavyBleeding |= part.bit;
                if (injury.fracture()) fractures |= part.bit;
                break;
            }
        }
        return new HudFrame.Condition(percent(catalog, helmet), percent(catalog, armor),
                Math.clamp(catalog.grade(helmet), 0, 255), Math.clamp(catalog.grade(armor), 0, 255),
                bleeding, heavyBleeding, fractures, vitals.painkillerSeconds() > 0);
    }

    private static int percent(LootCatalog catalog, @Nullable ItemRecord item) {
        if (item == null) return -1;
        double max = catalog.durability(item.id);
        return max <= 0 || item.dura == null ? 100 : Math.clamp((int) Math.ceil(item.dura * 100 / max), 0, 100);
    }

    private void vitals(OverlayAtlas layer, HudFrame.Condition status) {
        layer.icon(2, "panel_vitals");
        for (var part : PARTS) {
            int state = (status.heavyBleeding() & part.bit) != 0 ? 2 : (status.bleeding() & part.bit) != 0 ? 1 : 0;
            if ((status.fractures() & part.bit) != 0) state = state > 0 ? 4 : 3;
            layer.icon(5, "body_" + part.icon + "_" + state);
        }
        layer.icon(24, "hp_empty");
        layer.bar(24, "hp_bar", health);
        layer.icon(24, "armor_empty");
        layer.icon(58, "armor_empty");
        layer.bar(24, "helmet_bar", status.helmet());
        layer.bar(58, "armor_bar", status.armor());
        if (status.heavyBleeding() != 0) layer.icon(60, "icon_heavy");
        else if (status.bleeding() != 0) layer.icon(60, "icon_bleed");
        if (status.fractures() != 0) layer.icon(70, "icon_fracture");
        if (status.painkiller()) layer.icon(80, "icon_pain");
        layer.text("1_2", 24, 36, health <= 30 ? RED : health <= 60 ? GOLD : GREEN, "❤ " + health);
        layer.text("4_5", 24, 32, PALE, "盔" + status.headGrade());
        layer.text("4_5", 58, 32, 0x8AB4F8, "甲" + status.bodyGrade());
        if (heavy || stamina < 100) {
            layer.icon(-51, "stamina_empty");
            layer.bar(-50, heavy ? "stamina_bar_heavy" : "stamina_bar", stamina);
        }
    }

    private enum Hint {
        EMPTY("弹匣空 [Q] 换弹", RED, HandFrame.RED), EXHAUSTED("无弹药", RED, HandFrame.RED),
        LOW("弹药不足 [Q] 换弹", GOLD, HandFrame.GOLD), FOCUS("瞄准中", GREEN, HandFrame.GREEN),
        SUPPLY("", MUTED, HandFrame.MUTED), ACTION("", GOLD, HandFrame.GOLD);

        private final String text;
        private final int color, tone;

        Hint(String text, int color, int tone) {
            this.text = text;
            this.color = color;
            this.tone = tone;
        }
    }

    private Hint hint() {
        if (progress != HandProgress.IDLE) return Hint.ACTION;
        boolean available = reserve > 0 || loan;
        if (remaining <= 0) return available ? Hint.EMPTY : Hint.EXHAUSTED;
        if (available && remaining <= Math.max(1, capacity * 3L / 10)) return Hint.LOW;
        return reticle == Reticle.FOCUSED ? Hint.FOCUS : Hint.SUPPLY;
    }

    private String text(Hint hint) {
        return switch (hint) {
            case ACTION -> progress.text();
            case SUPPLY -> supply;
            default -> hint.text;
        };
    }

    // Markers, navigation and most reticle changes leave the panel identical.
    HandFrame handFrame(HandFrame last) {
        if (held.isEmpty()) return HandFrame.EMPTY;
        Hint hint = hint();
        String text = text(hint);
        if (last.remaining() == remaining && last.reserve() == reserve && last.progress() == progress.frame()
                && last.tone() == hint.tone && last.name().equals(held) && last.mode().equals(mode)
                && last.hint().equals(text)) return last;
        return new HandFrame(held, remaining, reserve, mode, text, hint.tone, progress.frame());
    }

    Component render(@Nullable OverlayBoard board) { return render(board, null); }

    Component render(@Nullable OverlayBoard board, @Nullable HitMarker marker) { return render(board, marker, 0); }

    Component render(@Nullable OverlayBoard board, @Nullable HitMarker marker, int directions) {
        return render(board, marker, directions, null);
    }

    Component render(@Nullable OverlayBoard board, @Nullable HitMarker marker, int directions, @Nullable DefeatBadge badge) {
        return render(board, marker, directions, badge, false);
    }

    Component render(@Nullable OverlayBoard board, @Nullable HitMarker marker, int directions, @Nullable DefeatBadge badge,
                     boolean nativeHand) {
        OverlayAtlas layer = new OverlayAtlas();
        if (board != null) board.draw(layer);
        if (condition != null) vitals(layer, condition);
        if (!nativeHand && !held.isEmpty()) {
            layer.icon(-120, "panel_weapon");
            layer.text("1_7", -6, -110, PALE, held);
            layer.text("2_8", -80, -38, remaining == 0 ? RED : 0xFFFFFF, Integer.toString(remaining));
            layer.text("4_10", -78, 42, MUTED, "／" + reserve);
            layer.text("5_11", -6, -30, GOLD, mode);
            Hint hint = hint();
            if (hint == Hint.ACTION) progress.draw(layer);
            else layer.text("6_12", -6, -110, hint.color, text(hint));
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
