package ai.epic.guilds.storage;

import ai.epic.guilds.domain.ItemAmount;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Durable hand-off between a paid inventory debit and its SQLite membership commit.
 */
public record PaidMembershipReceipt(
        UUID operationId,
        State state,
        MembershipMutation mutation,
        List<ItemAmount> debit,
        Instant preparedAt,
        Instant applyingAt,
        Instant debitedAt,
        Instant committedAt,
        Instant recoveringAt,
        Instant settledAt,
        Instant cancelledAt
) {
    public PaidMembershipReceipt {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(mutation, "mutation");
        Objects.requireNonNull(preparedAt, "preparedAt");
        if (!operationId.equals(mutation.operationId())) {
            throw new IllegalArgumentException("receipt operationId must match its membership mutation");
        }
        if (mutation.action() == MembershipMutation.Action.LEAVE) {
            throw new IllegalArgumentException("paid membership receipts only support join and switch");
        }
        debit = debit == null ? List.of() : List.copyOf(debit);
        for (ItemAmount item : debit) {
            Objects.requireNonNull(item, "debit item");
        }
        switch (state) {
            case PREPARED -> requireTimestamps(
                    applyingAt, debitedAt, committedAt, recoveringAt, settledAt, cancelledAt,
                    false, false, false, false, false, false);
            case APPLYING -> requireTimestamps(
                    applyingAt, debitedAt, committedAt, recoveringAt, settledAt, cancelledAt,
                    true, false, false, false, false, false);
            case DEBITED -> requireTimestamps(
                    applyingAt, debitedAt, committedAt, recoveringAt, settledAt, cancelledAt,
                    true, true, false, false, false, false);
            case COMMITTED -> requireTimestamps(
                    applyingAt, debitedAt, committedAt, recoveringAt, settledAt, cancelledAt,
                    true, true, true, false, false, false);
            case RECOVERING -> {
                if (applyingAt == null || debitedAt == null || recoveringAt == null
                        || settledAt != null || cancelledAt != null) {
                    throw new IllegalArgumentException("recovering receipt timestamps are inconsistent");
                }
            }
            case SETTLED -> requireTimestamps(
                    applyingAt, debitedAt, committedAt, recoveringAt, settledAt, cancelledAt,
                    true, true, true, false, true, false);
            case CANCELLED -> {
                if (debitedAt != null || committedAt != null || recoveringAt != null
                        || settledAt != null || cancelledAt == null) {
                    throw new IllegalArgumentException("cancelled receipt timestamps are inconsistent");
                }
            }
        }
    }

    public boolean terminal() {
        return state == State.SETTLED || state == State.CANCELLED;
    }

    private static void requireTimestamps(
            Instant applyingAt,
            Instant debitedAt,
            Instant committedAt,
            Instant recoveringAt,
            Instant settledAt,
            Instant cancelledAt,
            boolean needsApplying,
            boolean needsDebited,
            boolean needsCommitted,
            boolean needsRecovering,
            boolean needsSettled,
            boolean needsCancelled
    ) {
        if ((applyingAt != null) != needsApplying
                || (debitedAt != null) != needsDebited
                || (committedAt != null) != needsCommitted
                || (recoveringAt != null) != needsRecovering
                || (settledAt != null) != needsSettled
                || (cancelledAt != null) != needsCancelled) {
            throw new IllegalArgumentException("receipt state timestamps are inconsistent");
        }
    }

    public enum State {
        /** SQLite knows the exact plan, but inventory has not been reported debited. */
        PREPARED,
        /** The inventory boundary is active; a marker in this state is ambiguous and quarantined. */
        APPLYING,
        /** The exact inventory debit completed in memory and awaits membership finalization. */
        DEBITED,
        /** Membership committed, but a future player-data load has not acknowledged the marker. */
        COMMITTED,
        /** A restart re-debit is inside its inventory boundary; exact completion is unproven. */
        RECOVERING,
        /** A fresh player-data load proved the marker hand-off survived; no reservation remains. */
        SETTLED,
        /** Preparation was abandoned before any debit. */
        CANCELLED
    }
}
