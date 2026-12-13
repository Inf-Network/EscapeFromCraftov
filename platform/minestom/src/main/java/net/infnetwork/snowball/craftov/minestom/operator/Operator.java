package net.infnetwork.snowball.craftov.minestom.operator;

import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;

import java.util.Locale;

/** Paper's ordered roster. Only the stable id belongs to the profile, never skill state. */
public enum Operator {
    VANGUARD("掠影", "突击", "掠步", 40, "sprint", "8 秒内移速 +35%，装填时间 -30%。", "冲刺时更难被敌兵发现。"),
    MEDIC("白鸮", "支援", "急救脉冲", 60, "heal", "自己和 8 格内队友回复 30 生命并止血。", "救援速度 +50%，医疗品每点治疗量多回 20% 生命。"),
    RECON("听潮", "侦察", "声纹扫描", 50, "sonar", "标记 45 格内敌人 6 秒，仅小队可见。", "搜索速度 +20%。"),
    ENGINEER("铁砧", "工程", "部署掩体", 55, "shield", "在面前展开持续 15 秒的掩体。", "护甲耐久损耗 -25%。");

    public final String id = name().toLowerCase(Locale.ROOT);
    public final String label, role, skill, sound, effect, passive;
    public final int seconds;

    Operator(String label, String role, String skill, int seconds, String sound, String effect, String passive) {
        this.label = label;
        this.role = role;
        this.skill = skill;
        this.seconds = seconds;
        this.sound = "craftov:skill." + sound;
        this.effect = effect;
        this.passive = passive;
    }

    public String summary() { return skill + " · 冷却 " + seconds + " 秒 · " + effect; }

    public static @Nullable Operator find(String id) {
        for (Operator op : values()) if (op.id.equalsIgnoreCase(id) || op.label.equals(id)) return op;
        return null;
    }

    /** A newer save can contain only unknown unlocks. Do not grant a locked default or rewrite the file. */
    public static @Nullable Operator chosen(Profile p) {
        Operator first = null;
        for (Operator op : values()) {
            if (!p.unlockedOperators.contains(op.id)) continue;
            if (op.id.equals(p.operator)) return op;
            if (first == null) first = op;
        }
        return first;
    }
}
