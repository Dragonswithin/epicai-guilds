package ai.epic.guilds.storage;

import ai.epic.guilds.domain.AssignmentItemAmount;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Durable hand-off between an assignment delivery debit and its SQLite commit. */
public record AssignmentTurnInReceipt(
        UUID operationId,
        State state,
        AssignmentTurnInMutation mutation,
        List<AssignmentItemAmount> debit,
        Instant preparedAt,
        Instant applyingAt,
        Instant debitedAt,
        Instant committedAt,
        Instant recoveringAt,
        Instant settledAt,
        Instant cancelledAt
) {
    public AssignmentTurnInReceipt {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(mutation, "mutation");
        Objects.requireNonNull(preparedAt, "preparedAt");
        if (!operationId.equals(mutation.operationId())) {
            throw new IllegalArgumentException("receipt operationId must match its assignment mutation");
        }
        if (!mutation.hasInventoryDebit()) {
            throw new IllegalArgumentException("assignment receipt requires an inventory debit");
        }
        debit = debit == null ? List.of() : List.copyOf(debit);
        if (!debit.equals(mutation.exactDebit())) {
            throw new IllegalArgumentException("receipt debit must match its assignment mutation");
        }
        switch (state) {
            case PREPARED -> requireTimestamps(applyingAt, debitedAt, committedAt, recoveringAt, settledAt, cancelledAt,
                    false, false, false, false, false, false);
            case APPLYING -> requireTimestamps(applyingAt, debitedAt, committedAt, recoveringAt, settledAt, cancelledAt,
                    true, false, false, false, false, false);
            case DEBITED -> requireTimestamps(applyingAt, debitedAt, committedAt, recoveringAt, settledAt, cancelledAt,
                    true, true, false, false, false, false);
            case COMMITTED -> requireTimestamps(applyingAt, debitedAt, committedAt, recoveringAt, settledAt, cancelledAt,
                    true, true, true, false, false, false);
            case RECOVERING -> {
                if (applyingAt == null || debitedAt == null || recoveringAt == null
                        || settledAt != null || cancelledAt != null) {
                    throw new IllegalArgumentException("recovering receipt timestamps are inconsistent");
                }
            }
            case SETTLED -> requireTimestamps(applyingAt, debitedAt, committedAt, recoveringAt, settledAt, cancelledAt,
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
        PREPARED,
        APPLYING,
        DEBITED,
        COMMITTED,
        RECOVERING,
        SETTLED,
        CANCELLED
    }
}
