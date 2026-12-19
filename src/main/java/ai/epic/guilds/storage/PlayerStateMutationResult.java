package ai.epic.guilds.storage;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.PlayerGuildState;
import java.util.List;
import java.util.Objects;

/** Storage-confirmed outcome of a player progression or Assignment-set mutation. */
public record PlayerStateMutationResult(
        Outcome outcome,
        PlayerGuildState playerState,
        List<ActiveAssignment> assignments
) {
    public PlayerStateMutationResult {
        Objects.requireNonNull(outcome, "outcome");
        if ((outcome == Outcome.APPLIED || outcome == Outcome.REPLAYED) && playerState == null) {
            throw new IllegalArgumentException(outcome + " requires committed player state");
        }
        assignments = assignments == null ? List.of() : List.copyOf(assignments);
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
