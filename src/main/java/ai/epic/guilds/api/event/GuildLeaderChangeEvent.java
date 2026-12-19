package ai.epic.guilds.api.event;

import org.bukkit.Location;
import org.bukkit.event.HandlerList;
import java.util.UUID;

public final class GuildLeaderChangeEvent extends GuildApiCancellableEvent {
    public enum Action {
        SPAWN,
        REMOVE,
        RESTORE
    }

    public enum Phase {
        BEFORE,
        AFTER
    }

    private static final HandlerList HANDLERS = new HandlerList();
    private final long leaderId;
    private final String guildId;
    private final Location location;
    private final Action action;
    private final Phase phase;
    private final String runtimeOwnerKey;
    private final UUID epicAiAgentId;

    public GuildLeaderChangeEvent(long leaderId, String guildId, Location location, Action action, String source) {
        this(leaderId, guildId, location, action, Phase.BEFORE, source,
                leaderId <= 0L ? null : ai.epic.guilds.api.GuildLeaderSnapshot.runtimeOwnerKey(leaderId), null);
    }

    public GuildLeaderChangeEvent(long leaderId, String guildId, Location location, Action action, Phase phase,
            String source, String runtimeOwnerKey, UUID epicAiAgentId) {
        super(source);
        this.leaderId = leaderId;
        this.guildId = guildId;
        this.location = location == null ? null : location.clone();
        this.action = action;
        this.phase = phase == null ? Phase.BEFORE : phase;
        this.runtimeOwnerKey = runtimeOwnerKey;
        this.epicAiAgentId = epicAiAgentId;
    }

    public long leaderId() {
        return leaderId;
    }

    public String guildId() {
        return guildId;
    }

    public Location location() {
        return location == null ? null : location.clone();
    }

    public Action action() {
        return action;
    }

    public Phase phase() {
        return phase;
    }

    /**
     * Stable EpicAI Core owner key for events that identify an existing leader.
     * Pre-spawn and bulk-restore events do not have a leader id yet and return {@code null}.
     */
    public String runtimeOwnerKey() {
        return runtimeOwnerKey;
    }

    public UUID epicAiAgentId() {
        return epicAiAgentId;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
