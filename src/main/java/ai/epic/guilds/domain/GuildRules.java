package ai.epic.guilds.domain;

import java.time.Instant;
import java.util.Collection;

/**
 * Small pure rules about membership and Assignments that more than one part of the plugin asks:
 * what using a guildmaster means for a player, what a turn-in is worth, and when a new Assignment
 * set is due.
 */
public final class GuildRules {
    private GuildRules() {
    }

    public static JoinDecision joinDecision(String currentGuildId, String requestedGuildId) {
        if (requestedGuildId == null || requestedGuildId.isBlank()) {
            throw new IllegalArgumentException("requested guild cannot be blank");
        }
        if (currentGuildId == null || currentGuildId.isBlank()) {
            return JoinDecision.JOIN_NEW;
        }
        if (currentGuildId.equalsIgnoreCase(requestedGuildId)) {
            return JoinDecision.SAME_GUILD;
        }
        return JoinDecision.OTHER_GUILD;
    }

    public static int turnInXp(Collection<ActiveAssignment> assignments, Instant now) {
        return assignments.stream()
                .filter(assignment -> !assignment.turnedIn())
                .filter(ActiveAssignment::complete)
                .filter(assignment -> !assignment.expired(now))
                .mapToInt(ActiveAssignment::xp)
                .sum();
    }

    /**
     * Whether a member is due a new Assignment set. Turning everything in does not make one due: the
     * set stays until its time is up.
     *
     * @param assignments the member's current set
     * @param now the time to judge at
     * @return true when there is no set, or every Assignment in it has expired
     */
    public static boolean needsNewAssignments(Collection<ActiveAssignment> assignments, Instant now) {
        return assignments.stream().allMatch(assignment -> assignment.expired(now));
    }

    public enum JoinDecision {
        JOIN_NEW,
        SAME_GUILD,
        OTHER_GUILD
    }
}
