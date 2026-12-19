/*
 * Proves outgoing Discord chat uses the current enabled guild rank without losing the nickname,
 * message or channel, reviving cancelled/empty relays, or interpreting rank text as Markdown or
 * mentions. Uses DiscordSRV's real event API; no bot or network connection is needed.
 */
package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import github.scarsz.discordsrv.api.events.GameChatMessagePostProcessEvent;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class DiscordSrvGuildChatBridgeTest {
    private static final Player PLAYER = (Player) Proxy.newProxyInstance(
            Player.class.getClassLoader(), new Class<?>[] {Player.class},
            (proxy, method, arguments) -> {
                throw new AssertionError("The chat hook must not query or mutate a player: " + method.getName());
            });

    @Test
    void addsRankWhilePreservingDiscordSrvsNicknameBodyAndChannel() {
        DiscordSrvGuildChatBridge bridge = new DiscordSrvGuildChatBridge(player -> {
            assertThat(player).isSameAs(PLAYER);
            return Component.text("Miner I ", NamedTextColor.GOLD);
        });
        GameChatMessagePostProcessEvent event = event("**Lazy** » hello Miner I @someone");

        bridge.onGameChat(event);

        assertThat(event.getProcessedMessage()).isEqualTo("Miner I **Lazy** » hello Miner I @someone");
        assertThat(event.getChannel()).isEqualTo("global");
        assertThat(event.isCancelled()).isFalse();
    }

    @Test
    void prefixToggleRankChangesAndLeavingUseTheNextCachedValue() {
        AtomicReference<Component> cached = new AtomicReference<>();
        DiscordSrvGuildChatBridge bridge = new DiscordSrvGuildChatBridge(player -> cached.get());
        GameChatMessagePostProcessEvent disabled = event("Lazy » hello");
        bridge.onGameChat(disabled);
        assertThat(disabled.getProcessedMessage()).isEqualTo("Lazy » hello");

        cached.set(Component.text("Miner I "));
        GameChatMessagePostProcessEvent enabled = event("Lazy » hello");
        bridge.onGameChat(enabled);
        assertThat(enabled.getProcessedMessage()).isEqualTo("Miner I Lazy » hello");

        cached.set(Component.text("Miner II "));
        GameChatMessagePostProcessEvent levelled = event("Lazy » hello");
        bridge.onGameChat(levelled);
        assertThat(levelled.getProcessedMessage()).isEqualTo("Miner II Lazy » hello");

        cached.set(null);
        GameChatMessagePostProcessEvent left = event("Lazy » hello");
        bridge.onGameChat(left);
        assertThat(left.getProcessedMessage()).isEqualTo("Lazy » hello");
    }

    @Test
    void doesNotReviveCancelledOrEmptyMessagesOrMessagesWithoutAPlayer() {
        DiscordSrvGuildChatBridge bridge = new DiscordSrvGuildChatBridge(player -> {
            throw new AssertionError("No rank should be read for a suppressed relay");
        });
        GameChatMessagePostProcessEvent cancelled = event("Lazy » hello");
        cancelled.setCancelled(true);
        bridge.onGameChat(cancelled);
        assertThat(cancelled.isCancelled()).isTrue();
        assertThat(cancelled.getProcessedMessage()).isEqualTo("Lazy » hello");

        for (String body : new String[] {null, "", "   "}) {
            GameChatMessagePostProcessEvent empty = event(body);
            bridge.onGameChat(empty);
            assertThat(empty.getProcessedMessage()).isEqualTo(body);
        }
        GameChatMessagePostProcessEvent noPlayer = new GameChatMessagePostProcessEvent(
                "global", "Lazy » hello", null, false, null);
        bridge.onGameChat(noPlayer);
        assertThat(noPlayer.getProcessedMessage()).isEqualTo("Lazy » hello");
    }

    @Test
    void rankTextCannotAddMarkdownOrPingDiscordMembers() {
        DiscordSrvGuildChatBridge bridge = new DiscordSrvGuildChatBridge(player ->
                Component.text("**Miner** @everyone <@123> ", NamedTextColor.GOLD));
        GameChatMessagePostProcessEvent event = event("Lazy » hello");

        bridge.onGameChat(event);

        assertThat(event.getProcessedMessage())
                .isEqualTo("\\*\\*Miner\\*\\* @\u200beveryone \\<@\u200b123\\> Lazy » hello");
    }

    @Test
    void webhookDeliveryKeepsItsBodyAndGetsTheRankInThatBody() {
        DiscordSrvGuildChatBridge bridge = new DiscordSrvGuildChatBridge(player -> Component.text("Miner I "));
        GameChatMessagePostProcessEvent event = event("hello");

        bridge.onGameChat(event);

        assertThat(event.getProcessedMessage()).isEqualTo("Miner I hello");
    }

    private static GameChatMessagePostProcessEvent event(String body) {
        return new GameChatMessagePostProcessEvent("global", body, PLAYER, false, null);
    }
}
