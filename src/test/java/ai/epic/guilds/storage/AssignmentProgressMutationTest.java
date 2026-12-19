package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.TaskType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class AssignmentProgressMutationTest {
    private static final UUID OPERATION_ID = UUID.fromString("00000000-0000-0000-0000-000000000401");
    private static final UUID PLAYER_ID = UUID.fromString("00000000-0000-0000-0000-000000000402");
    private static final Instant NOW = Instant.parse("2026-07-13T21:30:00Z");

    @Test
    void batchNormalizesGuildSortsUpdatesAndCopiesTheSourceList() {
        AssignmentProgressMutation.Update second = update(activeAssignment(9L, 2), 4);
        AssignmentProgressMutation.Update first = update(activeAssignment(3L, 1), 2);
        List<AssignmentProgressMutation.Update> source = new ArrayList<>(List.of(second, first));

        AssignmentProgressMutation mutation = new AssignmentProgressMutation(
                OPERATION_ID,
                PLAYER_ID,
                "  MiNeR  ",
                NOW,
                source
        );
        source.clear();

        assertThat(mutation.expectedGuildId()).isEqualTo("miner");
        assertThat(mutation.updates()).extracting(AssignmentProgressMutation.Update::assignmentId)
                .containsExactly(3L, 9L);
        assertThatThrownBy(() -> mutation.updates().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void assignmentConstructorCapturesExpectedProgressAndFullRowFingerprint() {
        ActiveAssignment assignment = activeAssignment(7L, 3);
        AssignmentProgressMutation.Update update = new AssignmentProgressMutation.Update(assignment, 5);
        AssignmentTurnInMutation.AssignmentExpectation expectation =
                new AssignmentTurnInMutation.AssignmentExpectation(assignment);

        assertThat(update.assignmentId()).isEqualTo(7L);
        assertThat(update.expectedProgress()).isEqualTo(3);
        assertThat(update.newProgress()).isEqualTo(5);
        assertThat(update.rowFingerprint()).isEqualTo(expectation.rowFingerprint());
    }

    @Test
    void batchRequiresIdentityGuildTimeAndAtLeastOneUniqueUpdate() {
        AssignmentProgressMutation.Update update = update(activeAssignment(3L, 1), 2);

        assertThatThrownBy(() -> new AssignmentProgressMutation(null, PLAYER_ID, "miner", NOW, List.of(update)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new AssignmentProgressMutation(OPERATION_ID, null, "miner", NOW, List.of(update)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new AssignmentProgressMutation(OPERATION_ID, PLAYER_ID, " ", NOW, List.of(update)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("expectedGuildId");
        assertThatThrownBy(() -> new AssignmentProgressMutation(OPERATION_ID, PLAYER_ID, "miner", null, List.of(update)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new AssignmentProgressMutation(OPERATION_ID, PLAYER_ID, "miner", NOW, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("updates");
        assertThatThrownBy(() -> new AssignmentProgressMutation(
                OPERATION_ID, PLAYER_ID, "miner", NOW, List.of(update, update)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unique");

        List<AssignmentProgressMutation.Update> withNull = new ArrayList<>();
        withNull.add(update);
        withNull.add(null);
        assertThatThrownBy(() -> new AssignmentProgressMutation(
                OPERATION_ID, PLAYER_ID, "miner", NOW, withNull))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("progress update");
    }

    @Test
    void updateRequiresPositiveIdForwardProgressAndImmutableRowFingerprint() {
        String fingerprint = "a".repeat(64);

        assertThatThrownBy(() -> new AssignmentProgressMutation.Update(0L, 0, 1, fingerprint))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("assignmentId");
        assertThatThrownBy(() -> new AssignmentProgressMutation.Update(1L, -1, 1, fingerprint))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("advance");
        assertThatThrownBy(() -> new AssignmentProgressMutation.Update(1L, 2, 2, fingerprint))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("advance");
        assertThatThrownBy(() -> new AssignmentProgressMutation.Update(1L, 0, 1, "A".repeat(64)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SHA-256");
        assertThatThrownBy(() -> new AssignmentProgressMutation.Update(1L, 0, 1, "a".repeat(63)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SHA-256");
    }

    @Test
    void resultCopiesExactAssignmentsAndMarksOnlyAppliedOrReplayedAsCommitted() {
        List<ActiveAssignment> source = new ArrayList<>(List.of(activeAssignment(3L, 2)));
        AssignmentProgressMutationResult applied = new AssignmentProgressMutationResult(
                AssignmentProgressMutationResult.Outcome.APPLIED,
                source
        );
        source.clear();

        assertThat(applied.committed()).isTrue();
        assertThat(applied.assignments()).extracting(ActiveAssignment::id).containsExactly(3L);
        assertThatThrownBy(() -> applied.assignments().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(new AssignmentProgressMutationResult(
                AssignmentProgressMutationResult.Outcome.REPLAYED, List.of()).committed()).isTrue();
        assertThat(new AssignmentProgressMutationResult(
                AssignmentProgressMutationResult.Outcome.PRECONDITION_FAILED, null).committed()).isFalse();
        assertThat(new AssignmentProgressMutationResult(
                AssignmentProgressMutationResult.Outcome.OPERATION_ID_CONFLICT, null).committed()).isFalse();
        assertThatThrownBy(() -> new AssignmentProgressMutationResult(
                AssignmentProgressMutationResult.Outcome.APPLIED, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("committed assignments");
    }

    private static AssignmentProgressMutation.Update update(ActiveAssignment assignment, int progress) {
        return new AssignmentProgressMutation.Update(assignment, progress);
    }

    private static ActiveAssignment activeAssignment(long id, int progress) {
        return new ActiveAssignment(
                id,
                "stone-" + id,
                TaskType.BREAK_BLOCK,
                "Break stone",
                10,
                progress,
                25,
                Set.of(Material.STONE),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                NOW.minusSeconds(60),
                NOW.plusSeconds(600),
                false
        );
    }
}
