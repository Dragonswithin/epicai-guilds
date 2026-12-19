package ai.epic.guilds.service;

import ai.epic.guilds.storage.KitPackageUnpackReceipt;
import java.util.Objects;

/** Pure decision table for reconciling one durable Kit-package unpack receipt. */
public final class KitPackageUnpackRecoveryPolicy {
    private KitPackageUnpackRecoveryPolicy() {
    }

    /**
     * Selects the only safe action for the observed receipt, player-data marker,
     * inventory, and hydration context. A {@code null} receipt state means no
     * receipt exists.
     */
    public static Action decide(
            Context context,
            MarkerObservation marker,
            InventoryObservation inventory,
            KitPackageUnpackReceipt.State receiptState
    ) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(marker, "marker");
        Objects.requireNonNull(inventory, "inventory");

        if (receiptState == null) {
            return marker == MarkerObservation.ABSENT ? Action.LOAD : Action.QUARANTINE;
        }

        if (receiptState == KitPackageUnpackReceipt.State.SETTLED) {
            return switch (marker) {
                case ABSENT -> Action.LOAD;
                case MATCHING -> Action.CLEAR_MARKER_AND_LOAD;
                case MALFORMED, MISMATCHED -> Action.QUARANTINE;
            };
        }
        if (receiptState == KitPackageUnpackReceipt.State.CANCELLED) {
            return marker == MarkerObservation.ABSENT ? Action.LOAD : Action.QUARANTINE;
        }

        if (context == Context.CURRENT_SESSION) {
            return Action.QUARANTINE;
        }

        if (marker == MarkerObservation.MATCHING) {
            return receiptState == KitPackageUnpackReceipt.State.PREPARED
                    ? Action.MARK_APPLIED_SETTLE_CLEAR_MARKER_AND_LOAD
                    : Action.SETTLE_CLEAR_MARKER_AND_LOAD;
        }
        if (marker != MarkerObservation.ABSENT) {
            return Action.QUARANTINE;
        }

        return switch (receiptState) {
            case PREPARED -> switch (inventory) {
                case ORIGINAL -> Action.CANCEL_AND_LOAD;
                case PLANNED -> Action.MARK_APPLIED_REMARK_AND_RETAIN;
                case OTHER -> Action.QUARANTINE;
            };
            case APPLIED -> switch (inventory) {
                case ORIGINAL -> Action.REAPPLY_PLANNED_AND_RETAIN;
                case PLANNED -> Action.REMARK_AND_RETAIN;
                case OTHER -> Action.QUARANTINE;
            };
            case SETTLED, CANCELLED -> throw new IllegalStateException(
                    "terminal receipt was not handled before active reconciliation");
        };
    }

    public enum Context {
        /** A later real join loaded durable player data from storage. */
        FRESH_JOIN,
        /** Reconciliation while the player remains in the mutation session. */
        CURRENT_SESSION
    }

    public enum MarkerObservation {
        ABSENT,
        MATCHING,
        MALFORMED,
        MISMATCHED
    }

    public enum InventoryObservation {
        ORIGINAL,
        PLANNED,
        OTHER
    }

    public enum Action {
        LOAD,
        QUARANTINE,
        CANCEL_AND_LOAD,
        MARK_APPLIED_SETTLE_CLEAR_MARKER_AND_LOAD,
        SETTLE_CLEAR_MARKER_AND_LOAD,
        REAPPLY_PLANNED_AND_RETAIN,
        MARK_APPLIED_REMARK_AND_RETAIN,
        REMARK_AND_RETAIN,
        CLEAR_MARKER_AND_LOAD
    }
}
