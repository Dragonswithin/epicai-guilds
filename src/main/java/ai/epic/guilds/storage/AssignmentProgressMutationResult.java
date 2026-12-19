package ai.epic.guilds.storage;

import ai.epic.guilds.domain.ActiveAssignment;
import java.util.List;
import java.util.Objects;

/** Storage-confirmed outcome of a guarded Assignment progress batch. */
public record AssignmentProgressMutationResult(
        Outcome outcome,
        List<ActiveAssignment> assignments
) {
    public AssignmentProgressMutationResult {
        Objects.requireNonNull(outcome, "outcome");
        if ((outcome == Outcome.APPLIED || outcome == Outcome.REPLAYED) && assignments == null) {
            throw new IllegalArgumentException(outcome + " requires committed assignments");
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
