package ai.epic.guilds.storage;

import java.util.Objects;

/** Idempotent result of reserving one Kit, Boost, or Guild Shop hand-off. */
public record AtomicBenefitReceiptPrepareResult(
        Outcome outcome,
        AtomicBenefitReceipt receipt
) {
    public AtomicBenefitReceiptPrepareResult {
        Objects.requireNonNull(outcome, "outcome");
        if ((outcome == Outcome.PREPARED || outcome == Outcome.REPLAYED) && receipt == null) {
            throw new IllegalArgumentException(outcome + " requires a receipt");
        }
    }

    public enum Outcome {
        PREPARED,
        REPLAYED,
        OPERATION_ID_CONFLICT,
        PRECONDITION_FAILED,
        PLAYER_HAS_ACTIVE,
        OUT_OF_STOCK
    }
}
