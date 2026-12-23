package ai.epic.guilds.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Covers {@link AssignmentStatus}: which state wins when an Assignment is finished, handed in or out of time. */
class AssignmentStatusTest {
    private static final Instant NOW = Instant.parse("2026-07-14T19:00:00Z");

    @Test
    void aHandedInAssignmentStaysSoAndTimeRunsOutForTheRest() {
        assertThat(AssignmentStatus.of(assignment(4, NOW, true), NOW)).isEqualTo(AssignmentStatus.TURNED_IN);
        assertThat(AssignmentStatus.of(assignment(4, NOW, false), NOW)).isEqualTo(AssignmentStatus.EXPIRED);
        assertThat(AssignmentStatus.of(assignment(4, NOW.plusSeconds(1), false), NOW)).isEqualTo(AssignmentStatus.READY);
        assertThat(AssignmentStatus.of(assignment(3, NOW.plusSeconds(1), false), NOW))
                .isEqualTo(AssignmentStatus.IN_PROGRESS);
    }

    @Test
    void onlyWhatCanStillEarnSomethingIsActive() {
        assertThat(AssignmentStatus.values()).filteredOn(AssignmentStatus::active)
                .containsExactly(AssignmentStatus.READY, AssignmentStatus.IN_PROGRESS);
    }

    /** An Assignment with a goal of 4. */
    static ActiveAssignment assignment(int progress, Instant expiresAt, boolean turnedIn) {
        return new ActiveAssignment(1, "dig", TaskType.BREAK_BLOCK, "Dig 4 stone", 4, progress, 10, Set.of(), Set.of(),
                Set.of(), Set.of(), Set.of(), expiresAt.minusSeconds(86_400), expiresAt, turnedIn);
    }
}
