package ai.epic.guilds.storage;

import java.util.Objects;

/** Durable outcome and exact committed snapshot for a trusted stock operation. */
public record TrustedShopStockMutationResult(
        Outcome outcome,
        GuildRepository.ShopStockBatchResult stock
) {
    public TrustedShopStockMutationResult {
        Objects.requireNonNull(outcome, "outcome");
        if ((outcome == Outcome.APPLIED || outcome == Outcome.REPLAYED) && stock == null) {
            throw new IllegalArgumentException(outcome + " requires a committed stock snapshot");
        }
    }

    public boolean committed() {
        return outcome == Outcome.APPLIED || outcome == Outcome.REPLAYED;
    }

    public enum Outcome {
        APPLIED,
        REPLAYED,
        OPERATION_ID_CONFLICT,
        NOT_FOUND
    }
}
