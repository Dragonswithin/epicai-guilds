package ai.epic.guilds.storage;

import java.util.Objects;

/**
 * Result of attempting to atomically finalize a debited paid-membership receipt.
 */
public record PaidMembershipReceiptFinalizationResult(
        Outcome outcome,
        PaidMembershipReceipt receipt,
        MembershipMutationResult membershipResult
) {
    public PaidMembershipReceiptFinalizationResult {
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
        MEMBERSHIP_REJECTED
    }
}
