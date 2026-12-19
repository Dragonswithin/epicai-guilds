package ai.epic.guilds.storage;

import java.util.Objects;

/**
 * Idempotent result of reserving a paid membership operation.
 */
public record PaidMembershipReceiptPrepareResult(
        Outcome outcome,
        PaidMembershipReceipt receipt
) {
    public PaidMembershipReceiptPrepareResult {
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
