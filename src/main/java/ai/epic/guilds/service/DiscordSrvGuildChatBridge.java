/*
 * Optional DiscordSRV adapter: adds the enabled cached guild rank to outgoing chat, leaving
 * nicknames, filtering, cancellation and delivery with DiscordSRV. No Discord credentials or
 * player-name mutations belong here. Registration must be undone when Guilds disables.
 */
package ai.epic.guilds.service;

import github.scarsz.discordsrv.DiscordSRV;
import github.scarsz.discordsrv.api.ListenerPriority;
import github.scarsz.discordsrv.api.Subscribe;
import github.scarsz.discordsrv.api.events.GameChatMessagePostProcessEvent;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;

/**
 * Prepends Guilds' cached, enabled rank to DiscordSRV's already processed outgoing chat. Reads
 * only the concurrent chat-prefix cache on DiscordSRV's chat thread; never reads storage, mutates
 * player names, sends messages or overrides cancellation. DiscordSRV keeps ownership of the
 * nickname, body, channel, filtering and delivery. Colours are discarded and the added prefix is
 * escaped as literal Discord text. With webhook delivery the prefix is in the message body, not
 * the webhook author's name. The optional integration subscribes once and unregisters on disable.
 */
public final class DiscordSrvGuildChatBridge {
    private final Function<Player, Component> prefixForPlayer;

    public DiscordSrvGuildChatBridge(Function<Player, Component> prefixForPlayer) {
        this.prefixForPlayer = prefixForPlayer;
    }

    public static Runnable register(Function<Player, Component> prefixForPlayer) {
        DiscordSrvGuildChatBridge bridge = new DiscordSrvGuildChatBridge(prefixForPlayer);
        DiscordSRV.api.subscribe(bridge);
        return () -> DiscordSRV.api.unsubscribe(bridge);
    }

    @Subscribe(priority = ListenerPriority.HIGHEST)
    public void onGameChat(GameChatMessagePostProcessEvent event) {
        if (event.isCancelled() || event.getPlayer() == null
                || event.getProcessedMessage() == null || event.getProcessedMessage().isBlank()) {
            return;
        }
        Component prefix = prefixForPlayer.apply(event.getPlayer());
        if (prefix == null) {
            return;
        }
        String plainPrefix = PlainTextComponentSerializer.plainText().serialize(prefix);
        event.setProcessedMessage(literalDiscordText(plainPrefix) + event.getProcessedMessage());
    }

    private static String literalDiscordText(String text) {
        StringBuilder escaped = new StringBuilder();
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            if ("\\`*_~|><[]()#".indexOf(character) >= 0) {
                escaped.append('\\');
            }
            escaped.append(character);
            if (character == '@') {
                escaped.append('\u200b');
            }
        }
        return escaped.toString();
    }
}
