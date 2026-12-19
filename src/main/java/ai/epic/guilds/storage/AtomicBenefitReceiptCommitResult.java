package ai.epic.guilds.storage;

import java.util.Objects;

/** Result of atomically committing an already-applied benefit receipt. */
public record AtomicBenefitReceiptCommitResult(
        Outcome outcome,
        AtomicBenefitReceipt receipt
) {
    public AtomicBenefitReceiptCommitResult {
        Objects.requireNonNull(outcome, "outcome");
        if ((outcome == Outcome.COMMITTED || outcome == Outcome.REPLAYED) && receipt == null) {
            throw new IllegalArgumentException(outcome + " requires a receipt");
        }
    }

    public boolean committed() {
        return outcome == Outcome.COMMITTED || outcome == Outcome.REPLAYED;
    }

    public enum Outcome {
        COMMITTED,
        REPLAYED,
        PRECONDITION_FAILED,
        NOT_APPLIED,
        CANCELLED
    }
}
