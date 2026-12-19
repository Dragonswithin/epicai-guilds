package ai.epic.guilds.api.event;

import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

public final class GuildXpChangeEvent extends GuildApiCancellableEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final UUID playerUuid;
    private final String playerName;
    private final Player player;
    private final String guildId;
    private final int oldGuildXp;
    private final int newGuildXp;
    private final int oldGuildLevel;
    private final int newGuildLevel;

    public GuildXpChangeEvent(
            UUID playerUuid,
            String playerName,
            Player player,
            String guildId,
            int oldGuildXp,
            int newGuildXp,
            int oldGuildLevel,
            int newGuildLevel,
            String source
    ) {
        super(source);
        this.playerUuid = playerUuid;
        this.playerName = playerName;
        this.player = player;
        this.guildId = guildId;
        this.oldGuildXp = oldGuildXp;
        this.newGuildXp = newGuildXp;
        this.oldGuildLevel = oldGuildLevel;
        this.newGuildLevel = newGuildLevel;
    }

    public UUID playerUuid() {
        return playerUuid;
    }

    public String playerName() {
        return playerName;
    }

    public Player player() {
        return player;
    }

    public String guildId() {
        return guildId;
    }

    public int oldGuildXp() {
        return oldGuildXp;
    }

    public int newGuildXp() {
        return newGuildXp;
    }

    public int oldGuildLevel() {
        return oldGuildLevel;
    }

    public int newGuildLevel() {
        return newGuildLevel;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
