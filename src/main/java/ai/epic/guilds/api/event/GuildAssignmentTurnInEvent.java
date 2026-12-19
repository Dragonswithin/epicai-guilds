package ai.epic.guilds.api.event;

import ai.epic.guilds.api.GuildAssignmentSnapshot;
import java.util.Collection;
import java.util.List;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

/**
 * Cancellable preflight fired after a turn-in has been planned, but before any
 * player inventory or assignment state is changed. Inventory-crossing
 * turn-ins are durably reserved before this event; direct turn-ins are guarded
 * by the player mutation gate until their database commit.
 *
 * <p>Successful, committed turn-ins are reported separately through
 * {@link GuildAssignmentTurnInCommittedEvent}.</p>
 */
public final class GuildAssignmentTurnInEvent extends GuildApiCancellableEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String guildId;
    private final Collection<GuildAssignmentSnapshot> assignments;
    private final int guildXp;

    public GuildAssignmentTurnInEvent(Player player, String guildId, Collection<GuildAssignmentSnapshot> assignments, int guildXp, String source) {
        super(source);
        this.player = player;
        this.guildId = guildId;
        this.assignments = assignments == null ? List.of() : List.copyOf(assignments);
        this.guildXp = guildXp;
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

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
