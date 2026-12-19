package ai.epic.guilds.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AssignmentStreakTest {
    @Test
    void streakAdvancesOnConsecutiveDaysAndCapsAtConfiguredMaximum() {
        UUID playerId = UUID.randomUUID();
        Instant now = Instant.parse("2026-06-01T12:00:00Z");
        AssignmentStreak streak = AssignmentStreak.empty(playerId, "miner", now);

        streak = streak.advance(LocalDate.parse("2026-06-01"), 5, now);
        streak = streak.advance(LocalDate.parse("2026-06-02"), 5, now.plusSeconds(1));
        streak = streak.advance(LocalDate.parse("2026-06-03"), 5, now.plusSeconds(2));
        streak = streak.advance(LocalDate.parse("2026-06-04"), 5, now.plusSeconds(3));
        streak = streak.advance(LocalDate.parse("2026-06-05"), 5, now.plusSeconds(4));
        streak = streak.advance(LocalDate.parse("2026-06-06"), 5, now.plusSeconds(5));

        assertThat(streak.streakDays()).isEqualTo(5);
    }

    @Test
    void streakResetsAfterMissedDay() {
        UUID playerId = UUID.randomUUID();
        Instant now = Instant.parse("2026-06-01T12:00:00Z");
        AssignmentStreak streak = AssignmentStreak.empty(playerId, "miner", now)
                .advance(LocalDate.parse("2026-06-01"), 5, now)
                .advance(LocalDate.parse("2026-06-03"), 5, now.plusSeconds(1));

        assertThat(streak.streakDays()).isEqualTo(1);
        assertThat(streak.lastCompletionDate()).isEqualTo(LocalDate.parse("2026-06-03"));
    }
}
