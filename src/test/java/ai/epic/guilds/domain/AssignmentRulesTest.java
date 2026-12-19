package ai.epic.guilds.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.Test;

class AssignmentRulesTest {
    @Test
    void turnInXpCountsOnlyCompletedUnexpiredUntouchedTasks() {
        Instant now = Instant.parse("2026-05-04T12:00:00Z");
        ActiveAssignment completed = assignment(1, 10, 10, now.plusSeconds(60), false);
        ActiveAssignment incomplete = assignment(2, 9, 10, now.plusSeconds(60), false);
        ActiveAssignment expired = assignment(3, 10, 10, now.minusSeconds(1), false);
        ActiveAssignment turnedIn = assignment(4, 10, 10, now.plusSeconds(60), true);

        assertThat(GuildRules.turnInXp(List.of(completed, incomplete, expired, turnedIn), now)).isEqualTo(25);
    }

    @Test
    void expiredAssignmentsLoseEligibilityAtExpiryInstant() {
        Instant expiry = Instant.parse("2026-05-04T12:00:00Z");
        ActiveAssignment assignment = assignment(1, 10, 10, expiry, false);

        assertThat(assignment.expired(expiry.minusMillis(1))).isFalse();
        assertThat(assignment.expired(expiry)).isTrue();
    }

    @Test
    void potionFiltersRequireTheConfiguredPotionType() {
        ActiveAssignment assignment = new ActiveAssignment(
                1,
                "swiftness",
                TaskType.DELIVER_ITEM,
                "Deliver swiftness",
                3,
                0,
                40,
                Set.of(Material.POTION),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(PotionType.SWIFTNESS),
                Instant.parse("2026-05-04T00:00:00Z"),
                Instant.parse("2026-05-05T00:00:00Z"),
                false
        );

        assertThat(assignment.matchesPotion(PotionType.SWIFTNESS)).isTrue();
        assertThat(assignment.matchesPotion(PotionType.HEALING)).isFalse();
        assertThat(assignment.matchesPotion(null)).isFalse();
    }

    private ActiveAssignment assignment(long id, int progress, int goal, Instant expiresAt, boolean turnedIn) {
        return new ActiveAssignment(
                id,
                "task",
                TaskType.BREAK_BLOCK,
                "Task",
                goal,
                progress,
                25,
                Set.of(Material.STONE),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                Instant.parse("2026-05-04T00:00:00Z"),
                expiresAt,
                turnedIn
        );
    }
}
