package ai.epic.guilds.domain;

import java.time.Instant;
import java.util.Collection;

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

    public enum JoinDecision {
        JOIN_NEW,
        SAME_GUILD,
        OTHER_GUILD
    }
}
