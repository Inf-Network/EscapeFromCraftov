package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;

/** The three lobby briefing pages share the six existing guide bits, two steps per page. */
final class GuideBriefing {
    private static final List<String> TOPICS = List.of(
            "行动目标 · 搜索物资，在倒计时结束前撤离。\n单人训练和个人靶场会归还原配装，不计战绩。",
            "行动规则 · 正式行动撤离后才能带回战利品。\n阵亡或放弃只保留安全箱。训练可随时退出。",
            "游戏操作 · 第 9 格右键打开终端。\n右键搜索物资箱或拉闸，进撤离区等待读秒。\n辅助功能中建议将 FOV 特效调到 100%。\n输入 /cv fov ok 确认。");

    private GuideBriefing() {}

    static TerminalDialog page(Profile profile, int index, IntConsumer turn, Runnable start, Runnable skip) {
        var page = new TerminalDialog(null, "新手指引 · " + (index + 1) + "/" + TOPICS.size());
        // One text widget avoids vanilla's padding between body entries on a 180-high screen.
        var text = Component.text().append(Component.text(TOPICS.get(index)));
        var steps = Guide.Step.values();
        int done = 0;
        for (int i = 0; i < steps.length; i++) {
            boolean complete = (profile.tutorialMask & steps[i].bit) != 0;
            if (complete) done++;
            if (i / 2 == index) {
                text.appendNewline().append(Component.text((complete ? "✔ " : "· ") + (i + 1) + ". " + steps[i].hint,
                        complete ? NamedTextColor.GREEN : NamedTextColor.GRAY));
            }
        }
        String reward = profile.tutorialDone ? "指引已结束" : "完成奖励 ◈" + String.format(Locale.ROOT, "%,d", Guide.RULES.reward);
        text.appendNewline().append(Component.text("进度 " + done + "/" + steps.length + " · " + reward, NamedTextColor.GOLD));
        page.info(List.of(text.build()), "", null);
        if (index > 0) page.button("上一页", "", () -> turn.accept(index - 1));
        if (index + 1 < TOPICS.size()) page.button("下一页", "", () -> turn.accept(index + 1));
        if (Guide.RULES.active(profile)) {
            page.button("开始指引", "开启提示", start);
            page.button("跳过指引", "关闭提示，进度仍会记录", skip);
            if (index == 1) page.fourColumns();
        }
        return page;
    }
}
