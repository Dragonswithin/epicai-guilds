package ai.epic.guilds.listener;

import ai.epic.guilds.service.GuildService;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

public final class GuildIdentityListener implements Listener {
    private final GuildService guildService;

    public GuildIdentityListener(GuildService guildService) {
        this.guildService = guildService;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAsyncChat(AsyncChatEvent event) {
        Component prefix = guildService.cachedGuildIdentityPrefix(event.getPlayer());
        if (prefix == null) {
            return;
        }
        ChatRenderer renderer = event.renderer();
        event.renderer((source, sourceDisplayName, message, viewer) ->
                renderer.render(source, Component.empty().append(prefix).append(sourceDisplayName), message, viewer));
    }
}
