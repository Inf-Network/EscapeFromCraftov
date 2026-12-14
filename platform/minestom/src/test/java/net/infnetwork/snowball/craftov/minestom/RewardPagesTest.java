package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.rewards.CollectionBook;
import net.infnetwork.snowball.craftov.minestom.rewards.SeasonPass;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogBody;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class RewardPagesTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final PlainTextComponentSerializer TEXT = PlainTextComponentSerializer.plainText();
    private final Profile profile = new Profile(UUID.randomUUID(), "Rewards");

    private static Component body(TerminalDialog page) {
        Dialog dialog = page.build("返回", () -> {});
        var parts = dialog.metadata().body();
        assertEquals(1, parts.size());
        return assertInstanceOf(DialogBody.PlainMessage.class, parts.getFirst()).contents();
    }

    // The glyph, its padding and its text should all resolve to the same single action.
    private static void clickCards(TerminalDialog page, Component body) {
        body.children().stream().map(Component::clickEvent).filter(java.util.Objects::nonNull)
                .map(event -> assertInstanceOf(ClickEvent.Payload.Text.class, event.payload()).value())
                .distinct().forEach(command -> {
                    assertTrue(command.startsWith("/cv ui "));
                    page.action(command.substring(7)).run();
                });
    }

    @Test void onlyOpenTasksBindTheirOriginalSlotAndKind() {
        var tasks = List.of(new Profile.TaskState(), new Profile.TaskState(), new Profile.TaskState());
        tasks.get(0).kind = "SEARCH";
        tasks.get(1).done = true;
        tasks.get(2).kind = "EXTRACT";
        var swaps = new ArrayList<String>();
        var page = RewardPages.tasks(true, tasks, (i, kind) -> swaps.add(i + ":" + kind));
        var content = body(page);
        assertTrue(TEXT.serialize(content).contains("已完成"));
        clickCards(page, content);
        assertEquals(List.of("0:SEARCH", "2:EXTRACT"), swaps);
    }

    @Test void onlyUnlockedUnclaimedTiersCanBeClickedIncludingOnLaterPages() {
        profile.seasonId = SeasonPass.ID;
        profile.seasonXp = 12 * SeasonPass.STEP;
        profile.seasonClaimed.add(10);
        var claims = new ArrayList<Integer>();
        var page = RewardPages.season(true, profile, CATALOG, 1, claims::add, ignored -> fail());
        var content = body(page);
        var text = TEXT.serialize(content);
        assertTrue(text.contains("第 2/5 页"));
        assertTrue(text.contains("第 9 级"));
        assertTrue(text.contains("第 16 级"));
        clickCards(page, content);
        assertEquals(List.of(9, 11, 12), claims);
    }

    @Test void allPassRewardsFitWithoutTruncation() {
        profile.seasonXp = 120000;
        for (int i = 0; i < SeasonPass.TIERS; i += RewardPages.PAGE) {
            var page = RewardPages.season(true, profile, CATALOG, i / RewardPages.PAGE, t -> fail(), n -> fail());
            String text = TEXT.serialize(body(page));
            assertFalse(text.contains("…"));
            for (int tier = i + 1; tier <= i + RewardPages.PAGE; tier++) {
                assertTrue(text.contains("第 " + tier + " 级 · " + SeasonPass.reward(tier).description(CATALOG)));
            }
        }
    }

    @Test void theWholeCatalogueIsNamedAndReadOnlyWithOrWithoutThePack() {
        var book = new CollectionBook(CATALOG);
        var layout = new PanelLayout("collection");
        profile.collected.add("pocket_watch");
        for (boolean painted : List.of(false, true)) {
            var page = RewardPages.collection(painted, profile, CATALOG, book);
            var content = body(page);
            String text = TEXT.serialize(content);
            assertTrue(content.children().stream().noneMatch(part -> part.clickEvent() != null));
            assertTrue(text.contains("1/13"));
            for (int i = 0; i < book.ids().size(); i++) {
                String id = book.ids().get(i);
                assertTrue(layout.hasVariant("item" + i, id));
                assertTrue(layout.hasVariant("item" + i, "found_" + id));
                assertTrue(text.contains(CATALOG.name(id)));
            }
            for (long amount : CollectionBook.REWARDS) assertTrue(text.contains("◈" + amount));
            if (!painted) {
                assertTrue(text.contains("已收录 · 古董怀表"));
                assertTrue(text.contains("未收录 · 鎏金茶具"));
                assertFalse(text.codePoints().anyMatch(cp -> Character.getType(cp) == Character.PRIVATE_USE));
            }
        }
    }
}
