package ai.epic.guilds.service;

import ai.epic.guilds.storage.AssignmentTurnInReceipt;
import java.util.Objects;

/** Pure decision table for one entry in the assignment turn-in marker journal. */
public final class AssignmentTurnInRecoveryPolicy {
    private AssignmentTurnInRecoveryPolicy() {
    }

    public static Action decide(
            Context context,
            boolean markerPresent,
            AssignmentTurnInReceipt.State receiptState
    ) {
        Objects.requireNonNull(context, "context");
        if (receiptState == null) {
            return markerPresent ? Action.QUARANTINE : Action.LOAD;
        }
        return switch (receiptState) {
            case PREPARED, APPLYING -> markerPresent ? Action.QUARANTINE : Action.CANCEL_AND_LOAD;
            case DEBITED -> {
                if (!markerPresent) {
                    yield context == Context.FRESH_JOIN ? Action.REDEBIT_AND_RESUME : Action.QUARANTINE;
                }
                yield context == Context.FRESH_JOIN
                        ? Action.FINALIZE_SETTLE_LOAD
                        : Action.FINALIZE_PROVISIONAL_LOAD;
            }
            case COMMITTED -> {
                if (!markerPresent) {
                    yield context == Context.FRESH_JOIN ? Action.REDEBIT_AND_RESUME : Action.QUARANTINE;
                }
                yield context == Context.FRESH_JOIN ? Action.SETTLE_LOAD : Action.LOAD_PROVISIONAL;
            }
            case RECOVERING -> Action.QUARANTINE;
            case SETTLED -> markerPresent ? Action.CLEAR_MARKER_LOAD : Action.LOAD;
            case CANCELLED -> markerPresent ? Action.QUARANTINE : Action.LOAD;
        };
    }

    public enum Context {
        FRESH_JOIN,
        CURRENT_SESSION
    }

    public enum Action {
        LOAD,
        QUARANTINE,
        CANCEL_AND_LOAD,
        REDEBIT_AND_RESUME,
        FINALIZE_SETTLE_LOAD,
        FINALIZE_PROVISIONAL_LOAD,
        SETTLE_LOAD,
        LOAD_PROVISIONAL,
        CLEAR_MARKER_LOAD
    }
}
