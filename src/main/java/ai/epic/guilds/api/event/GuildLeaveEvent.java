package ai.epic.guilds.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

public final class GuildLeaveEvent extends GuildApiCancellableEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String guildId;

    public GuildLeaveEvent(Player player, String guildId, String source) {
        super(source);
        this.player = player;
        this.guildId = guildId;
    }

    public Player player() {
        return player;
    }

    public String guildId() {
        return guildId;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
