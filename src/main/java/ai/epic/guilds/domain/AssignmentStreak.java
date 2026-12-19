package ai.epic.guilds.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record AssignmentStreak(
        UUID playerUuid,
        String guildId,
        int streakDays,
        LocalDate lastCompletionDate,
        Instant updatedAt
) {
    public AssignmentStreak {
        streakDays = Math.max(0, streakDays);
    }

    public static AssignmentStreak empty(UUID playerUuid, String guildId, Instant now) {
        return new AssignmentStreak(playerUuid, guildId, 0, null, now);
    }

    public AssignmentStreak advance(LocalDate completionDate, int maxDays, Instant now) {
        int nextStreak;
        if (lastCompletionDate == null) {
            nextStreak = 1;
        } else if (lastCompletionDate.equals(completionDate)) {
            nextStreak = streakDays;
        } else if (lastCompletionDate.plusDays(1).equals(completionDate)) {
            nextStreak = Math.min(maxDays, streakDays + 1);
        } else {
            nextStreak = 1;
        }
        return new AssignmentStreak(playerUuid, guildId, nextStreak, completionDate, now);
    }
}
