package ai.epic.guilds.service;

import ai.epic.guilds.storage.PaidMembershipReceipt;
import java.util.Objects;

/**
 * Pure decision table for reconciling a paid-membership receipt with its
 * player-data marker.
 */
public final class PaidMembershipRecoveryPolicy {
    private PaidMembershipRecoveryPolicy() {
    }

    /**
     * Selects the only safe recovery action for the observed receipt/marker
     * pair. A {@code null} receipt state means no receipt exists.
     */
    public static Action decide(
            Context context,
            boolean markerPresent,
            PaidMembershipReceipt.State receiptState
    ) {
        Objects.requireNonNull(context, "context");

        if (receiptState == null) {
            return markerPresent ? Action.QUARANTINE : Action.LOAD;
        }

        return switch (receiptState) {
            case PREPARED -> {
                if (!markerPresent) {
                    yield Action.CANCEL_AND_LOAD;
                }
                yield Action.QUARANTINE;
            }
            case APPLYING -> {
                if (!markerPresent) {
                    yield Action.CANCEL_AND_LOAD;
                }
                yield Action.QUARANTINE;
            }
            case DEBITED -> {
                if (!markerPresent) {
                    yield context == Context.FRESH_JOIN
                            ? Action.REDEBIT_AND_RESUME
                            : Action.QUARANTINE;
                }
                yield context == Context.FRESH_JOIN
                        ? Action.FINALIZE_SETTLE_LOAD
                        : Action.FINALIZE_PROVISIONAL_LOAD;
            }
            case COMMITTED -> {
                if (!markerPresent) {
                    yield context == Context.FRESH_JOIN
                            ? Action.REDEBIT_AND_RESUME
                            : Action.QUARANTINE;
                }
                yield context == Context.FRESH_JOIN
                        ? Action.SETTLE_LOAD
                        : Action.LOAD_PROVISIONAL;
            }
            case RECOVERING -> Action.QUARANTINE;
            case SETTLED -> markerPresent ? Action.CLEAR_MARKER_LOAD : Action.LOAD;
            case CANCELLED -> markerPresent ? Action.QUARANTINE : Action.LOAD;
        };
    }

    public enum Context {
        /** Player hydration before the joining player can mutate inventory. */
        FRESH_JOIN,
        /** Reconciliation while the player remains in the current session. */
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
