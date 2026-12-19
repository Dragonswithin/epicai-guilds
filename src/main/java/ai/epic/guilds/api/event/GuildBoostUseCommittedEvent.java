package ai.epic.guilds.api.event;

import java.util.Objects;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Notification emitted only after a recoverable Boost use commits. */
public final class GuildBoostUseCommittedEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final UUID operationId;
    private final Player player;
    private final String guildId;
    private final String boostKey;
    private final int usesToday;
    private final String source;

    public GuildBoostUseCommittedEvent(
            UUID operationId,
            Player player,
            String guildId,
            String boostKey,
            int usesToday,
            String source
    ) {
        this.operationId = Objects.requireNonNull(operationId, "operationId");
        this.player = Objects.requireNonNull(player, "player");
        this.guildId = Objects.requireNonNull(guildId, "guildId");
        this.boostKey = Objects.requireNonNull(boostKey, "boostKey");
        if (usesToday <= 0) {
            throw new IllegalArgumentException("usesToday must be positive");
        }
        this.usesToday = usesToday;
        this.source = source == null ? "" : source;
    }

    public UUID operationId() {
        return operationId;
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

    public int usesToday() {
        return usesToday;
    }

    public String source() {
        return source;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
