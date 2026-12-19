package ai.epic.guilds.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

public final class GuildBoostUseEvent extends GuildApiCancellableEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String guildId;
    private final String boostKey;

    public GuildBoostUseEvent(Player player, String guildId, String boostKey, String source) {
        super(source);
        this.player = player;
        this.guildId = guildId;
        this.boostKey = boostKey;
    }

    public Player player() {
        return player;
    }

    public String guildId() {
        return guildId;
    }

    public String boostKey() {
        return boostKey;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
