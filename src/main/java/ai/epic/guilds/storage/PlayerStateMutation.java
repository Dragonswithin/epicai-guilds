package ai.epic.guilds.storage;

import ai.epic.guilds.domain.TaskDefinition;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * One immutable, idempotent request to change player progression or replace
 * the player's complete Assignment set.
 */
public record PlayerStateMutation(
        UUID operationId,
        Action action,
        UUID playerUuid,
        String playerName,
        String expectedGuildId,
        int expectedXp,
        int expectedLevel,
        int targetXp,
        int targetLevel,
        List<TaskDefinition> assignments,
        Instant assignmentIssuedAt,
        Instant assignmentExpiresAt,
        Instant occurredAt
) {
    public PlayerStateMutation {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(occurredAt, "occurredAt");
        if (playerName == null || playerName.isBlank()) {
            throw new IllegalArgumentException("playerName cannot be blank");
        }
        playerName = playerName.trim();
        if (expectedGuildId == null || expectedGuildId.isBlank()) {
            throw new IllegalArgumentException("expectedGuildId cannot be blank");
        }
        expectedGuildId = expectedGuildId.trim().toLowerCase(Locale.ROOT);
        if (expectedXp < 0 || targetXp < 0) {
            throw new IllegalArgumentException("player XP cannot be negative");
        }
        if (expectedLevel < 1 || targetLevel < 1) {
            throw new IllegalArgumentException("player level must be at least one");
        }
        assignments = immutableAssignments(assignments);

        switch (action) {
            case SET_PROGRESS -> {
                requireNoAssignments(assignments, assignmentIssuedAt, assignmentExpiresAt, "set progress");
            }
            case RESET_PROGRESS -> {
                requireNoAssignments(assignments, assignmentIssuedAt, assignmentExpiresAt, "reset progress");
                if (targetXp != 0 || targetLevel != 1) {
                    throw new IllegalArgumentException("reset progress must target zero XP and level one");
                }
            }
            case REPLACE_ASSIGNMENTS -> {
                requireUnchangedProgress(expectedXp, expectedLevel, targetXp, targetLevel, "replace assignments");
                requireAssignmentWindow(assignmentIssuedAt, assignmentExpiresAt);
            }
            case CLEAR_ASSIGNMENTS -> {
                requireUnchangedProgress(expectedXp, expectedLevel, targetXp, targetLevel, "clear assignments");
                requireNoAssignments(assignments, assignmentIssuedAt, assignmentExpiresAt, "clear assignments");
            }
        }
    }

    public static PlayerStateMutation setProgress(
            UUID operationId,
            UUID playerUuid,
            String playerName,
            String expectedGuildId,
            int expectedXp,
            int expectedLevel,
            int targetXp,
            int targetLevel,
            Instant occurredAt
    ) {
        return new PlayerStateMutation(
                operationId,
                Action.SET_PROGRESS,
                playerUuid,
                playerName,
                expectedGuildId,
                expectedXp,
                expectedLevel,
                targetXp,
                targetLevel,
                List.of(),
                null,
                null,
                occurredAt
        );
    }

    public static PlayerStateMutation resetProgress(
            UUID operationId,
            UUID playerUuid,
            String playerName,
            String expectedGuildId,
            int expectedXp,
            int expectedLevel,
            Instant occurredAt
    ) {
        return new PlayerStateMutation(
                operationId,
                Action.RESET_PROGRESS,
                playerUuid,
                playerName,
                expectedGuildId,
                expectedXp,
                expectedLevel,
                0,
                1,
                List.of(),
                null,
                null,
                occurredAt
        );
    }

    public static PlayerStateMutation replaceAssignments(
            UUID operationId,
            UUID playerUuid,
            String playerName,
            String expectedGuildId,
            int expectedXp,
            int expectedLevel,
            List<TaskDefinition> assignments,
            Instant assignmentIssuedAt,
            Instant assignmentExpiresAt,
            Instant occurredAt
    ) {
        return new PlayerStateMutation(
                operationId,
                Action.REPLACE_ASSIGNMENTS,
                playerUuid,
                playerName,
                expectedGuildId,
                expectedXp,
                expectedLevel,
                expectedXp,
                expectedLevel,
                assignments,
                assignmentIssuedAt,
                assignmentExpiresAt,
                occurredAt
        );
    }

    public static PlayerStateMutation clearAssignments(
            UUID operationId,
            UUID playerUuid,
            String playerName,
            String expectedGuildId,
            int expectedXp,
            int expectedLevel,
            Instant occurredAt
    ) {
        return new PlayerStateMutation(
                operationId,
                Action.CLEAR_ASSIGNMENTS,
                playerUuid,
                playerName,
                expectedGuildId,
                expectedXp,
                expectedLevel,
                expectedXp,
                expectedLevel,
                List.of(),
                null,
                null,
                occurredAt
        );
    }

    private static List<TaskDefinition> immutableAssignments(List<TaskDefinition> assignments) {
        if (assignments == null || assignments.isEmpty()) {
            return List.of();
        }
        List<TaskDefinition> immutable = assignments.stream()
                .map(task -> Objects.requireNonNull(task, "assignment task"))
                .toList();
        Set<String> taskIds = new HashSet<>();
        for (TaskDefinition task : immutable) {
            if (!taskIds.add(task.id())) {
                throw new IllegalArgumentException("assignment task ids must be unique");
            }
        }
        return List.copyOf(immutable);
    }

    private static void requireNoAssignments(
            List<TaskDefinition> assignments,
            Instant issuedAt,
            Instant expiresAt,
            String action
    ) {
        if (!assignments.isEmpty() || issuedAt != null || expiresAt != null) {
            throw new IllegalArgumentException(action + " cannot issue assignments");
        }
    }

    private static void requireAssignmentWindow(Instant issuedAt, Instant expiresAt) {
        Objects.requireNonNull(issuedAt, "assignmentIssuedAt");
        Objects.requireNonNull(expiresAt, "assignmentExpiresAt");
        if (!expiresAt.isAfter(issuedAt)) {
            throw new IllegalArgumentException("assignmentExpiresAt must be after assignmentIssuedAt");
        }
    }

    private static void requireUnchangedProgress(
            int expectedXp,
            int expectedLevel,
            int targetXp,
            int targetLevel,
            String action
    ) {
        if (targetXp != expectedXp || targetLevel != expectedLevel) {
            throw new IllegalArgumentException(action + " cannot change player progress");
        }
    }

    public enum Action {
        SET_PROGRESS,
        RESET_PROGRESS,
        REPLACE_ASSIGNMENTS,
        CLEAR_ASSIGNMENTS
    }
}
