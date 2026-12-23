package ai.epic.guilds.service;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.PlayerRecovery;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * How one player stood in the running plugin when {@link GuildService#standing} looked: what the
 * guild menus would show, and everything in memory that could hold a guild action back. Taken on the
 * server thread and immutable, so another thread can read it afterwards.
 *
 * <p>{@code state}, {@code assignments}, {@code streak} and {@code kitsClaimedAt} are the plugin's own
 * copy and are filled only once all of a connected player's guild data is loaded ({@link #loaded}).
 * Until then, and for a player who is offline, {@code GuildRepository} holds what is known. A pause
 * and its reasons live in memory only: they are decided when a player joins and forgotten when the
 * player leaves.
 *
 * @param playerUuid the player
 * @param online whether the player is connected now
 * @param state guild, Guild XP and Guild Level, or null when not loaded
 * @param assignments the current Assignment set, empty when not loaded
 * @param streak the Assignment streak in the current guild, or null when not loaded
 * @param kitsClaimedAt when each Kit of the current guild was last claimed, which its cooldown runs
 *     from, by Kit ID and in the order of the IDs; empty when not loaded
 * @param pausedRecovery the recovery waiting for an administrator, or null
 * @param mismatchedRecovery the recovery whose marker on the player does not match this session, so
 *     that the player's next guild action pauses it, or null
 * @param reconnectRequired whether an opened Kit package settles only when the player joins again
 * @param recovering whether guild data or Assignment progress is being loaded or recovered now
 * @param changeInProgress whether another guild change of the player is being saved now
 * @param sidebarShown whether the player has the Assignment Sidebar on
 */
public record PlayerStanding(
        UUID playerUuid,
        boolean online,
        PlayerGuildState state,
        List<ActiveAssignment> assignments,
        AssignmentStreak streak,
        Map<String, Instant> kitsClaimedAt,
        PlayerRecovery pausedRecovery,
        PlayerRecovery mismatchedRecovery,
        boolean reconnectRequired,
        boolean recovering,
        boolean changeInProgress,
        boolean sidebarShown
) {
    public PlayerStanding {
        assignments = List.copyOf(assignments);
        kitsClaimedAt = Collections.unmodifiableMap(new TreeMap<>(kitsClaimedAt));
    }

    /** Whether the player's guild data is in memory, so that menus and commands use it. */
    public boolean loaded() {
        return state != null;
    }
}
