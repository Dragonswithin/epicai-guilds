package ai.epic.guilds.storage;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.PlayerGuildState;
import java.util.List;
import java.util.Objects;

/** Storage-confirmed outcome of one assignment delivery/turn-in operation. */
public record AssignmentTurnInResult(
        Outcome outcome,
        PlayerGuildState playerState,
        List<ActiveAssignment> assignments,
        AssignmentStreak streak,
        List<Long> turnedInAssignmentIds,
        int previousXp,
        int previousLevel,
        int taskXp,
        int completionBonus,
        int streakBonus,
        int totalXp,
        int streakDays
) {
    public AssignmentTurnInResult {
        Objects.requireNonNull(outcome, "outcome");
        assignments = assignments == null ? List.of() : List.copyOf(assignments);
        turnedInAssignmentIds = turnedInAssignmentIds == null ? List.of() : List.copyOf(turnedInAssignmentIds);
        if (previousXp < 0 || previousLevel < 0 || taskXp < 0 || completionBonus < 0
                || streakBonus < 0 || totalXp < 0 || streakDays < 0) {
            throw new IllegalArgumentException("assignment turn-in result values cannot be negative");
        }
        if (outcome == Outcome.APPLIED || outcome == Outcome.REPLAYED) {
            if (playerState == null) {
                throw new IllegalArgumentException("committed assignment result requires current player state");
            }
            if (Math.addExact(Math.addExact(taskXp, completionBonus), streakBonus) != totalXp) {
                throw new IllegalArgumentException("assignment turn-in xp components do not equal totalXp");
            }
        }
    }

    public boolean committed() {
        return outcome == Outcome.APPLIED || outcome == Outcome.REPLAYED;
    }

    public boolean changed() {
        return outcome == Outcome.APPLIED;
    }

    public enum Outcome {
        APPLIED,
        REPLAYED,
        NOTHING_TO_DO,
        PRECONDITION_FAILED,
        OPERATION_ID_CONFLICT
    }
}
