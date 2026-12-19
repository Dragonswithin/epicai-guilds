package ai.epic.guilds.storage;

import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/** Durable server-side record of one exact Kit-package inventory transition. */
public record KitPackageUnpackReceipt(
        UUID operationId,
        UUID playerId,
        State state,
        String requestFingerprint,
        byte[] originalSnapshot,
        byte[] plannedSnapshot,
        Instant preparedAt,
        Instant appliedAt,
        Instant settledAt,
        Instant cancelledAt
) {
    public KitPackageUnpackReceipt {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(requestFingerprint, "requestFingerprint");
        Objects.requireNonNull(originalSnapshot, "originalSnapshot");
        Objects.requireNonNull(plannedSnapshot, "plannedSnapshot");
        Objects.requireNonNull(preparedAt, "preparedAt");
        if (requestFingerprint.isBlank()) {
            throw new IllegalArgumentException("requestFingerprint must not be blank");
        }
        if (originalSnapshot.length == 0 || plannedSnapshot.length == 0) {
            throw new IllegalArgumentException("inventory snapshots must not be empty");
        }
        originalSnapshot = originalSnapshot.clone();
        plannedSnapshot = plannedSnapshot.clone();

        switch (state) {
            case PREPARED -> requireTimestampPattern(
                    appliedAt, settledAt, cancelledAt, false, false, false);
            case APPLIED -> requireTimestampPattern(
                    appliedAt, settledAt, cancelledAt, true, false, false);
            case SETTLED -> requireTimestampPattern(
                    appliedAt, settledAt, cancelledAt, true, true, false);
            case CANCELLED -> requireTimestampPattern(
                    appliedAt, settledAt, cancelledAt, false, false, true);
        }
        requireNotBefore(preparedAt, appliedAt, "appliedAt");
        requireNotBefore(preparedAt, cancelledAt, "cancelledAt");
        requireNotBefore(appliedAt, settledAt, "settledAt");
    }

    @Override
    public byte[] originalSnapshot() {
        return originalSnapshot.clone();
    }

    @Override
    public byte[] plannedSnapshot() {
        return plannedSnapshot.clone();
    }

    public boolean terminal() {
        return state == State.SETTLED || state == State.CANCELLED;
    }

    @Override
    public boolean equals(Object candidate) {
        if (this == candidate) {
            return true;
        }
        if (!(candidate instanceof KitPackageUnpackReceipt other)) {
            return false;
        }
        return operationId.equals(other.operationId)
                && playerId.equals(other.playerId)
                && state == other.state
                && requestFingerprint.equals(other.requestFingerprint)
                && Arrays.equals(originalSnapshot, other.originalSnapshot)
                && Arrays.equals(plannedSnapshot, other.plannedSnapshot)
                && preparedAt.equals(other.preparedAt)
                && Objects.equals(appliedAt, other.appliedAt)
                && Objects.equals(settledAt, other.settledAt)
                && Objects.equals(cancelledAt, other.cancelledAt);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(
                operationId,
                playerId,
                state,
                requestFingerprint,
                preparedAt,
                appliedAt,
                settledAt,
                cancelledAt
        );
        result = 31 * result + Arrays.hashCode(originalSnapshot);
        return 31 * result + Arrays.hashCode(plannedSnapshot);
    }

    private static void requireTimestampPattern(
            Instant appliedAt,
            Instant settledAt,
            Instant cancelledAt,
            boolean hasApplied,
            boolean hasSettled,
            boolean hasCancelled
    ) {
        if ((appliedAt != null) != hasApplied
                || (settledAt != null) != hasSettled
                || (cancelledAt != null) != hasCancelled) {
            throw new IllegalArgumentException("receipt state timestamps are inconsistent");
        }
    }

    private static void requireNotBefore(Instant earlier, Instant later, String name) {
        if (earlier != null && later != null && later.isBefore(earlier)) {
            throw new IllegalArgumentException(name + " cannot precede its prior transition");
        }
    }

    public enum State {
        /** SQLite owns both exact snapshots; player inventory has not been reported changed. */
        PREPARED,
        /** The exact planned snapshot reached the player inventory boundary. */
        APPLIED,
        /** A fresh reconciliation proved the receipt no longer reserves the player. */
        SETTLED,
        /** Preparation was abandoned while the exact original snapshot still owned inventory. */
        CANCELLED
    }
}
