package ai.epic.guilds.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

public final class GuildPassivePerkToggleEvent extends GuildApiCancellableEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String guildId;
    private final String perkKey;
    private final boolean enabled;

    public GuildPassivePerkToggleEvent(Player player, String guildId, String perkKey, boolean enabled, String source) {
        super(source);
        this.player = player;
        this.guildId = guildId;
        this.perkKey = perkKey;
        this.enabled = enabled;
    }

    public Player player() {
        return player;
    }

    public String guildId() {
        return guildId;
    }

    public String perkKey() {
        return perkKey;
    }

    public boolean enabled() {
        return enabled;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
