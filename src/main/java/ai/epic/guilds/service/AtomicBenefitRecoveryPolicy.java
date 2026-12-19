package ai.epic.guilds.service;

import ai.epic.guilds.storage.AtomicBenefitReceipt;
import java.util.Objects;

/** Pure recovery decision table for sequence-marked atomic benefit receipts. */
public final class AtomicBenefitRecoveryPolicy {
    private AtomicBenefitRecoveryPolicy() {
    }

    public static Action decide(
            Context context,
            long persistedSequenceWatermark,
            AtomicBenefitReceipt receipt
    ) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(receipt, "receipt");
        if (persistedSequenceWatermark < 0L) {
            throw new IllegalArgumentException("persistedSequenceWatermark must not be negative");
        }
        if (receipt.playerDataAmbiguous()) {
            return Action.QUARANTINE;
        }

        boolean markerPersisted = receipt.playerSequence() <= persistedSequenceWatermark;
        return switch (receipt.state()) {
            case PREPARED -> markerPersisted ? Action.QUARANTINE : Action.CANCEL_AND_LOAD;
            case APPLYING -> {
                if (markerPersisted || context == Context.CURRENT_SESSION) {
                    yield Action.QUARANTINE;
                }
                yield Action.CANCEL_AND_LOAD;
            }
            case APPLIED -> {
                if (!markerPersisted) {
                    yield context == Context.FRESH_JOIN
                            ? Action.REAPPLY_AND_RESUME
                            : Action.QUARANTINE;
                }
                yield context == Context.FRESH_JOIN
                        ? Action.FINALIZE_SETTLE_LOAD
                        : Action.FINALIZE_PROVISIONAL_LOAD;
            }
            case COMMITTED -> {
                if (!markerPersisted) {
                    yield context == Context.FRESH_JOIN
                            ? Action.REAPPLY_AND_RESUME
                            : Action.QUARANTINE;
                }
                yield context == Context.FRESH_JOIN
                        ? Action.SETTLE_LOAD
                        : Action.LOAD_PROVISIONAL;
            }
            case RECOVERING -> !markerPersisted && context == Context.FRESH_JOIN
                    ? Action.REAPPLY_AND_RESUME
                    : Action.QUARANTINE;
            case SETTLED, CANCELLED -> Action.LOAD;
        };
    }

    public enum Context {
        FRESH_JOIN,
        CURRENT_SESSION
    }

    public enum Action {
        LOAD,
        CANCEL_AND_LOAD,
        QUARANTINE,
        REAPPLY_AND_RESUME,
        FINALIZE_SETTLE_LOAD,
        FINALIZE_PROVISIONAL_LOAD,
        SETTLE_LOAD,
        LOAD_PROVISIONAL
    }
}
