package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class PlayerStateMutationTest {
    private static final UUID OPERATION_ID = UUID.fromString("00000000-0000-0000-0000-000000000301");
    private static final UUID PLAYER_ID = UUID.fromString("00000000-0000-0000-0000-000000000302");
    private static final Instant NOW = Instant.parse("2026-07-13T21:00:00Z");

    @Test
    void factoriesCreateStrictRequestsForEveryAction() {
        PlayerStateMutation set = PlayerStateMutation.setProgress(
                OPERATION_ID, PLAYER_ID, "  Sam  ", "  MiNeR  ", 100, 2, 250, 3, NOW);
        PlayerStateMutation reset = PlayerStateMutation.resetProgress(
                OPERATION_ID, PLAYER_ID, "Sam", "miner", 250, 3, NOW);
        PlayerStateMutation replace = PlayerStateMutation.replaceAssignments(
                OPERATION_ID,
                PLAYER_ID,
                "Sam",
                "miner",
                250,
                3,
                List.of(task("stone")),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
        PlayerStateMutation clear = PlayerStateMutation.clearAssignments(
                OPERATION_ID, PLAYER_ID, "Sam", "miner", 250, 3, NOW);

        assertThat(set.action()).isEqualTo(PlayerStateMutation.Action.SET_PROGRESS);
        assertThat(set.playerName()).isEqualTo("Sam");
        assertThat(set.expectedGuildId()).isEqualTo("miner");
        assertThat(set.targetXp()).isEqualTo(250);
        assertThat(set.targetLevel()).isEqualTo(3);
        assertThat(reset.action()).isEqualTo(PlayerStateMutation.Action.RESET_PROGRESS);
        assertThat(reset.targetXp()).isZero();
        assertThat(reset.targetLevel()).isOne();
        assertThat(replace.action()).isEqualTo(PlayerStateMutation.Action.REPLACE_ASSIGNMENTS);
        assertThat(replace.assignments()).extracting(TaskDefinition::id).containsExactly("stone");
        assertThat(replace.assignmentIssuedAt()).isEqualTo(NOW);
        assertThat(replace.assignmentExpiresAt()).isEqualTo(NOW.plusSeconds(600));
        assertThat(clear.action()).isEqualTo(PlayerStateMutation.Action.CLEAR_ASSIGNMENTS);
        assertThat(clear.assignments()).isEmpty();
    }

    @Test
    void selectedAssignmentsAreCopiedInExactOrderAndCannotBeMutated() {
        List<TaskDefinition> selected = new ArrayList<>(List.of(task("stone"), task("granite")));
        PlayerStateMutation mutation = PlayerStateMutation.replaceAssignments(
                OPERATION_ID,
                PLAYER_ID,
                "Sam",
                "miner",
                100,
                2,
                selected,
                NOW,
                NOW.plusSeconds(600),
                NOW
        );

        selected.clear();

        assertThat(mutation.assignments()).extracting(TaskDefinition::id)
                .containsExactly("stone", "granite");
        assertThatThrownBy(() -> mutation.assignments().add(task("diorite")))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void commonPreconditionsAndTargetsAreValidated() {
        assertThatThrownBy(() -> new PlayerStateMutation(
                null,
                PlayerStateMutation.Action.SET_PROGRESS,
                PLAYER_ID,
                "Sam",
                "miner",
                0,
                1,
                1,
                1,
                List.of(),
                null,
                null,
                NOW
        )).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> PlayerStateMutation.setProgress(
                OPERATION_ID, PLAYER_ID, " ", "miner", 0, 1, 0, 1, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("playerName");
        assertThatThrownBy(() -> PlayerStateMutation.setProgress(
                OPERATION_ID, PLAYER_ID, "Sam", " ", 0, 1, 0, 1, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("expectedGuildId");
        assertThatThrownBy(() -> PlayerStateMutation.setProgress(
                OPERATION_ID, PLAYER_ID, "Sam", "miner", -1, 1, 0, 1, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("XP");
        assertThatThrownBy(() -> PlayerStateMutation.setProgress(
                OPERATION_ID, PLAYER_ID, "Sam", "miner", 0, 0, 0, 1, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("level");
    }

    @Test
    void eachActionRejectsFieldsOwnedByAnotherAction() {
        assertThatThrownBy(() -> new PlayerStateMutation(
                OPERATION_ID,
                PlayerStateMutation.Action.SET_PROGRESS,
                PLAYER_ID,
                "Sam",
                "miner",
                0,
                1,
                5,
                1,
                List.of(task("stone")),
                NOW,
                NOW.plusSeconds(60),
                NOW
        )).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot issue assignments");

        assertThatThrownBy(() -> new PlayerStateMutation(
                OPERATION_ID,
                PlayerStateMutation.Action.RESET_PROGRESS,
                PLAYER_ID,
                "Sam",
                "miner",
                100,
                2,
                1,
                1,
                List.of(),
                null,
                null,
                NOW
        )).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("zero XP");

        assertThatThrownBy(() -> new PlayerStateMutation(
                OPERATION_ID,
                PlayerStateMutation.Action.REPLACE_ASSIGNMENTS,
                PLAYER_ID,
                "Sam",
                "miner",
                100,
                2,
                101,
                2,
                List.of(task("stone")),
                NOW,
                NOW.plusSeconds(60),
                NOW
        )).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot change player progress");

        assertThatThrownBy(() -> PlayerStateMutation.replaceAssignments(
                OPERATION_ID,
                PLAYER_ID,
                "Sam",
                "miner",
                100,
                2,
                List.of(task("stone")),
                NOW,
                NOW,
                NOW
        )).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be after");

        assertThatThrownBy(() -> new PlayerStateMutation(
                OPERATION_ID,
                PlayerStateMutation.Action.CLEAR_ASSIGNMENTS,
                PLAYER_ID,
                "Sam",
                "miner",
                100,
                2,
                100,
                2,
                List.of(task("stone")),
                null,
                null,
                NOW
        )).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot issue assignments");
    }

    @Test
    void replacementRejectsNullOrDuplicateTaskDefinitions() {
        assertThatThrownBy(() -> PlayerStateMutation.replaceAssignments(
                OPERATION_ID,
                PLAYER_ID,
                "Sam",
                "miner",
                100,
                2,
                List.of(task("stone"), task("stone")),
                NOW,
                NOW.plusSeconds(60),
                NOW
        )).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unique");

        List<TaskDefinition> withNull = new ArrayList<>();
        withNull.add(task("stone"));
        withNull.add(null);
        assertThatThrownBy(() -> PlayerStateMutation.replaceAssignments(
                OPERATION_ID,
                PLAYER_ID,
                "Sam",
                "miner",
                100,
                2,
                withNull,
                NOW,
                NOW.plusSeconds(60),
                NOW
        )).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("assignment task");
    }

    @Test
    void resultPublishesOnlyCommittedPlayerStateAndCopiesExactAssignments() {
        PlayerGuildState state = playerState();
        List<ActiveAssignment> source = new ArrayList<>(List.of(activeAssignment(7L, 1)));
        PlayerStateMutationResult applied = new PlayerStateMutationResult(
                PlayerStateMutationResult.Outcome.APPLIED, state, source);
        source.clear();

        assertThat(applied.committed()).isTrue();
        assertThat(applied.playerState()).isEqualTo(state);
        assertThat(applied.assignments()).extracting(ActiveAssignment::id).containsExactly(7L);
        assertThatThrownBy(() -> applied.assignments().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(new PlayerStateMutationResult(
                PlayerStateMutationResult.Outcome.REPLAYED, state, List.of()).committed()).isTrue();
        assertThat(new PlayerStateMutationResult(
                PlayerStateMutationResult.Outcome.PRECONDITION_FAILED, null, null).committed()).isFalse();
        assertThat(new PlayerStateMutationResult(
                PlayerStateMutationResult.Outcome.OPERATION_ID_CONFLICT, null, null).committed()).isFalse();
        assertThatThrownBy(() -> new PlayerStateMutationResult(
                PlayerStateMutationResult.Outcome.APPLIED, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("committed player state");
    }

    private static TaskDefinition task(String id) {
        return new TaskDefinition(
                id,
                TaskType.BREAK_BLOCK,
                "Break stone",
                1,
                10,
                25,
                Set.of(Material.STONE),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of()
        );
    }

    private static PlayerGuildState playerState() {
        return new PlayerGuildState(PLAYER_ID, "Sam", "miner", 100, 2, NOW.minusSeconds(300), NOW, null);
    }

    private static ActiveAssignment activeAssignment(long id, int progress) {
        return new ActiveAssignment(
                id,
                "stone",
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
