package ai.epic.guilds.storage;

import ai.epic.guilds.domain.ActiveAssignment;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/** One immutable, idempotent batch of guarded Assignment progress updates. */
public record AssignmentProgressMutation(
        UUID operationId,
        UUID playerUuid,
        String expectedGuildId,
        Instant occurredAt,
        List<Update> updates
) {
    public AssignmentProgressMutation {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(occurredAt, "occurredAt");
        if (expectedGuildId == null || expectedGuildId.isBlank()) {
            throw new IllegalArgumentException("expectedGuildId cannot be blank");
        }
        expectedGuildId = expectedGuildId.trim().toLowerCase(Locale.ROOT);
        if (updates == null || updates.isEmpty()) {
            throw new IllegalArgumentException("updates cannot be empty");
        }
        updates = updates.stream()
                .map(update -> Objects.requireNonNull(update, "progress update"))
                .sorted(Comparator.comparingLong(Update::assignmentId))
                .toList();
        for (int index = 1; index < updates.size(); index++) {
            if (updates.get(index - 1).assignmentId() == updates.get(index).assignmentId()) {
                throw new IllegalArgumentException("progress update assignment ids must be unique");
            }
        }
        updates = List.copyOf(updates);
    }

    public record Update(
            long assignmentId,
            int expectedProgress,
            int newProgress,
            String rowFingerprint
    ) {
        public Update(ActiveAssignment assignment, int newProgress) {
            this(
                    Objects.requireNonNull(assignment, "assignment").id(),
                    assignment.progress(),
                    newProgress,
                    new AssignmentTurnInMutation.AssignmentExpectation(assignment).rowFingerprint()
            );
        }

        public Update {
            if (assignmentId <= 0L) {
                throw new IllegalArgumentException("assignmentId must be positive");
            }
            if (expectedProgress < 0 || newProgress <= expectedProgress) {
                throw new IllegalArgumentException("Assignment progress must advance");
            }
            if (rowFingerprint == null || !rowFingerprint.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("rowFingerprint must be lowercase SHA-256");
            }
        }
    }
}
