package ai.epic.guilds.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

public final class GuildSwitchEvent extends GuildApiCancellableEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String fromGuildId;
    private final String toGuildId;

    public GuildSwitchEvent(Player player, String fromGuildId, String toGuildId, String source) {
        super(source);
        this.player = player;
        this.fromGuildId = fromGuildId;
        this.toGuildId = toGuildId;
    }

    public Player player() {
        return player;
    }

    public String fromGuildId() {
        return fromGuildId;
    }

    public String toGuildId() {
        return toGuildId;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
