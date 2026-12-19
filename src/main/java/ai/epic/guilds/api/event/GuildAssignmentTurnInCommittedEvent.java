package ai.epic.guilds.api.event;

import ai.epic.guilds.api.GuildAssignmentSnapshot;
import java.util.Collection;
import java.util.List;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Notification emitted only after an assignment turn-in transaction commits. */
public final class GuildAssignmentTurnInCommittedEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String guildId;
    private final Collection<GuildAssignmentSnapshot> assignments;
    private final int guildXp;
    private final String source;

    public GuildAssignmentTurnInCommittedEvent(
            Player player,
            String guildId,
            Collection<GuildAssignmentSnapshot> assignments,
            int guildXp,
            String source
    ) {
        this.player = player;
        this.guildId = guildId;
        this.assignments = assignments == null ? List.of() : List.copyOf(assignments);
        this.guildXp = guildXp;
        this.source = source == null ? "" : source;
    }

    public Player player() {
        return player;
    }

    public String guildId() {
        return guildId;
    }

    public Collection<GuildAssignmentSnapshot> assignments() {
        return assignments;
    }

    public int guildXp() {
        return guildXp;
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
