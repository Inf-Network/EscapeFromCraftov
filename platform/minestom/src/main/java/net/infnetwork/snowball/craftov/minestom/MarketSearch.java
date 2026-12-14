package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.BinaryTag;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.StringBinaryTag;
import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogAction;
import net.minestom.server.dialog.DialogActionButton;
import net.minestom.server.dialog.DialogAfterAction;
import net.minestom.server.dialog.DialogInput;
import net.minestom.server.dialog.DialogMetadata;
import net.minestom.server.entity.Player;
import net.minestom.server.event.inventory.InventoryOpenEvent;
import net.minestom.server.event.player.PlayerBlockInteractEvent;
import net.minestom.server.event.player.PlayerCommandEvent;
import net.minestom.server.event.player.PlayerCustomClickEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.event.player.PlayerUseItemEvent;
import org.jspecify.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One native text prompt per connection. Text is returned as data, never as a command. */
final class MarketSearch {
    private static final int LIMIT = 32;
    private static final Key SEARCH = Key.key("craftov:market_search");
    private static final Key BACK = Key.key("craftov:market_back");
    private record Prompt(String token, BooleanSupplier valid, Consumer<String> submit, Runnable back) {}
    private final Map<Player, Prompt> visible = new IdentityHashMap<>();

    void install() {
        var events = MinecraftServer.getGlobalEventHandler();
        events.addListener(PlayerCustomClickEvent.class, event -> {
            Key key = event.getKey();
            if (!key.equals(SEARCH) && !key.equals(BACK)) return;
            Server.next(() -> answer(event.getPlayer(), key, event.getPayload()));
        });
        events.addListener(PlayerDisconnectEvent.class, event -> Server.next(() -> forget(event.getPlayer())));
        events.addListener(PlayerSpawnEvent.class, event -> Server.next(() -> forget(event.getPlayer())));
        events.addListener(InventoryOpenEvent.class, event -> Server.next(() -> forget(event.getPlayer())));
        // Commands and terminal shortcuts can replace a dialog without reporting an inventory close.
        events.addListener(PlayerCommandEvent.class, event -> Server.next(() -> dismiss(event.getPlayer())));
        events.addListener(PlayerUseItemEvent.class, event -> {
            if (event.getPlayer().getHeldSlot() == Cargo.TERMINAL) Server.next(() -> dismiss(event.getPlayer()));
        });
        events.addListener(PlayerBlockInteractEvent.class, event -> {
            if (event.getPlayer().getHeldSlot() == Cargo.TERMINAL) Server.next(() -> dismiss(event.getPlayer()));
        });
    }

    void forget(Player player) { visible.remove(player); }

    private void dismiss(Player player) {
        if (visible.remove(player) != null && player.isOnline()) player.closeDialog();
    }

    void open(Player player, String initial, BooleanSupplier valid, Consumer<String> submit, Runnable back) {
        player.closeInventory();
        var instance = player.getInstance();
        String token = UUID.randomUUID().toString();
        var data = CompoundBinaryTag.builder().putString("page", token).build();
        var input = new DialogInput.Text("keyword", 220, Component.text("物品名称或 ID（留空查看全部）"),
                true, initial.length() <= LIMIT ? initial : "", LIMIT, null);
        var meta = new DialogMetadata(Component.text("交易行搜索"), null, true, false,
                DialogAfterAction.NONE, List.of(), List.of(input));
        var search = new DialogActionButton(Component.text("搜索"), null, 150, new DialogAction.DynamicCustom(SEARCH, data));
        var cancel = new DialogActionButton(Component.text("返回"), null, 150, new DialogAction.Custom(BACK, data));
        visible.put(player, new Prompt(token, () -> player.getInstance() == instance && valid.getAsBoolean(), submit, back));
        player.showDialog(new Dialog.MultiAction(meta, List.of(search), cancel, 1));
    }

    private void answer(Player player, Key key, @Nullable BinaryTag payload) {
        Prompt prompt = visible.get(player);
        if (prompt == null || !(payload instanceof CompoundBinaryTag data) || !prompt.token.equals(data.getString("page"))) return;
        // Consume before redrawing. Late replies must never close a newer page.
        dismiss(player);
        if (!player.isOnline() || player.getOpenInventory() != null || !player.getInventory().getCursorItem().isAir()
                || !prompt.valid.getAsBoolean()) return;
        if (key.equals(BACK)) {
            prompt.back.run();
        } else if (data.get("keyword") instanceof StringBinaryTag text && text.value().length() <= LIMIT
                && text.value().codePoints().noneMatch(Character::isISOControl)) {
            prompt.submit.accept(text.value().strip());
        } else {
            player.sendMessage("请输入不超过 32 个字符的单行关键词。");
            prompt.back.run();
        }
    }
}
