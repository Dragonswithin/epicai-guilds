package ai.epic.guilds.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

public final class GuildKitClaimEvent extends GuildApiCancellableEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String guildId;
    private final String kitId;

    public GuildKitClaimEvent(Player player, String guildId, String kitId, String source) {
        super(source);
        this.player = player;
        this.guildId = guildId;
        this.kitId = kitId;
    }

    public Player player() {
        return player;
    }

    public String guildId() {
        return guildId;
    }

    public String kitId() {
        return kitId;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
