package ai.epic.guilds.storage;

import java.util.Objects;

/** Idempotent result of reserving an inventory-crossing assignment turn-in. */
public record AssignmentTurnInReceiptPrepareResult(
        Outcome outcome,
        AssignmentTurnInReceipt receipt
) {
    public AssignmentTurnInReceiptPrepareResult {
        Objects.requireNonNull(outcome, "outcome");
    }

    public enum Outcome {
        PREPARED,
        REPLAYED,
        PRECONDITION_FAILED,
        OPERATION_ID_CONFLICT,
        PLAYER_HAS_UNSETTLED
    }
}
