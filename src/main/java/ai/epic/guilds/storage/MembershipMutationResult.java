package ai.epic.guilds.storage;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.PlayerGuildState;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Storage-confirmed outcome of a membership mutation.
 */
public record MembershipMutationResult(
        Outcome outcome,
        PlayerGuildState playerState,
        List<ActiveAssignment> assignments,
        Map<String, Instant> kitCooldowns,
        AssignmentStreak assignmentStreak
) {
    public MembershipMutationResult {
        if (outcome == null) {
            throw new IllegalArgumentException("outcome cannot be null");
        }
        assignments = assignments == null ? List.of() : List.copyOf(assignments);
        kitCooldowns = kitCooldowns == null ? Map.of() : Map.copyOf(kitCooldowns);
        if (playerState != null && assignmentStreak == null) {
            throw new IllegalArgumentException("playerState requires an assignment streak snapshot");
        }
    }

    public boolean committed() {
        return outcome == Outcome.APPLIED || outcome == Outcome.REPLAYED;
    }

    public enum Outcome {
        APPLIED,
        REPLAYED,
        PRECONDITION_FAILED,
        OPERATION_ID_CONFLICT
    }
}
