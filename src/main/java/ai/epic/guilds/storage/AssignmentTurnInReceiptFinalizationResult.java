package ai.epic.guilds.storage;

import java.util.Objects;

/** Result of atomically finalizing a debited assignment receipt. */
public record AssignmentTurnInReceiptFinalizationResult(
        Outcome outcome,
        AssignmentTurnInReceipt receipt,
        AssignmentTurnInResult turnInResult
) {
    public AssignmentTurnInReceiptFinalizationResult {
        Objects.requireNonNull(outcome, "outcome");
    }

    public boolean committed() {
        return outcome == Outcome.COMMITTED || outcome == Outcome.REPLAYED;
    }

    public enum Outcome {
        COMMITTED,
        REPLAYED,
        NOT_DEBITED,
        CANCELLED,
        TURN_IN_REJECTED
    }
}
