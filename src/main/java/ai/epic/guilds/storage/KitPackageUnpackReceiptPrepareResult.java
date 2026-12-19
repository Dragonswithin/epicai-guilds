package ai.epic.guilds.storage;

import java.util.Objects;

/** Idempotent result of reserving one exact Kit-package inventory transition. */
public record KitPackageUnpackReceiptPrepareResult(
        Outcome outcome,
        KitPackageUnpackReceipt receipt
) {
    public KitPackageUnpackReceiptPrepareResult {
        Objects.requireNonNull(outcome, "outcome");
        if ((outcome == Outcome.PREPARED || outcome == Outcome.REPLAYED) && receipt == null) {
            throw new IllegalArgumentException(outcome + " requires a receipt");
        }
    }

    public enum Outcome {
        PREPARED,
        REPLAYED,
        OPERATION_ID_CONFLICT,
        PLAYER_HAS_ACTIVE
    }
}
