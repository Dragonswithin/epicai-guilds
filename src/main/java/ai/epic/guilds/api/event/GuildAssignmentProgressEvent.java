package ai.epic.guilds.api.event;

import ai.epic.guilds.api.GuildAssignmentProgressRequest;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

public final class GuildAssignmentProgressEvent extends GuildApiCancellableEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String guildId;
    private final GuildAssignmentProgressRequest request;

    public GuildAssignmentProgressEvent(Player player, String guildId, GuildAssignmentProgressRequest request, String source) {
        super(source);
        this.player = player;
        this.guildId = guildId;
        this.request = request;
    }

    public Player player() {
        return player;
    }

    public String guildId() {
        return guildId;
    }

    public GuildAssignmentProgressRequest request() {
        return request;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
