package ai.epic.guilds.api.event;

import ai.epic.guilds.api.GuildAssignmentSnapshot;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

public final class GuildAssignmentCompleteEvent extends GuildApiCancellableEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String guildId;
    private final GuildAssignmentSnapshot assignment;

    public GuildAssignmentCompleteEvent(Player player, String guildId, GuildAssignmentSnapshot assignment, String source) {
        super(source);
        this.player = player;
        this.guildId = guildId;
        this.assignment = assignment;
    }

    public Player player() {
        return player;
    }

    public String guildId() {
        return guildId;
    }

    public GuildAssignmentSnapshot assignment() {
        return assignment;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
