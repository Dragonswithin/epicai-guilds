package ai.epic.guilds.api.event;

import java.util.Objects;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Notification emitted only after a recoverable Kit claim commits. */
public final class GuildKitClaimCommittedEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final UUID operationId;
    private final Player player;
    private final String guildId;
    private final String kitId;
    private final String source;

    public GuildKitClaimCommittedEvent(
            UUID operationId,
            Player player,
            String guildId,
            String kitId,
            String source
    ) {
        this.operationId = Objects.requireNonNull(operationId, "operationId");
        this.player = Objects.requireNonNull(player, "player");
        this.guildId = Objects.requireNonNull(guildId, "guildId");
        this.kitId = Objects.requireNonNull(kitId, "kitId");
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

    public String kitId() {
        return kitId;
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
