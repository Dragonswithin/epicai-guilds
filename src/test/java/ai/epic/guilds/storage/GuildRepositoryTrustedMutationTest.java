package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuildRepositoryTrustedMutationTest {
    private static final Instant NOW = Instant.parse("2026-07-13T21:00:00Z");
    private static final LocalDate TODAY = LocalDate.parse("2026-07-13");

    @TempDir
    File tempDir;

    private GuildRepository repository;

    @BeforeEach
    void openRepository() {
        repository = new GuildRepository();
        repository.open(tempDir);
    }

    @AfterEach
    void closeRepository() {
        repository.close();
    }

    @Test
    void setProgressAllowsTrustedRenameAndReplaysTheExactCommittedSnapshot() {
        UUID playerId = member(10, 2);
        ActiveAssignment assignment = issue(playerId, task("stone", 8), 1);
        repository.recordKitClaim(playerId, "miner", "starter", NOW.minusSeconds(20));
        repository.saveAssignmentStreak(new AssignmentStreak(
                playerId, "miner", 3, TODAY.minusDays(1), NOW.minusSeconds(10)));
        UUID operationId = UUID.randomUUID();
        PlayerStateMutation mutation = PlayerStateMutation.setProgress(
                operationId,
                playerId,
                "RenamedSam",
                "miner",
                10,
                2,
                120,
                4,
                NOW
        );

        PlayerStateMutationResult applied = repository.mutatePlayerState(mutation);

        assertThat(applied.outcome()).isEqualTo(PlayerStateMutationResult.Outcome.APPLIED);
        assertThat(applied.playerState().playerName()).isEqualTo("RenamedSam");
        assertThat(applied.playerState().xp()).isEqualTo(120);
        assertThat(applied.playerState().level()).isEqualTo(4);
        assertThat(applied.assignments()).containsExactly(assignment);
        assertThat(repository.kitLastClaimed(playerId, "miner", "starter"))
                .isEqualTo(NOW.minusSeconds(20));
        assertThat(repository.assignmentStreak(playerId, "miner", NOW).streakDays()).isEqualTo(3);

        repository.setProgress(playerId, 250, 5, NOW.plusSeconds(1));
        PlayerStateMutationResult replay = repository.mutatePlayerState(mutation);

        assertThat(replay.outcome()).isEqualTo(PlayerStateMutationResult.Outcome.REPLAYED);
        assertThat(replay.playerState()).isEqualTo(applied.playerState());
        assertThat(replay.assignments()).containsExactly(assignment);
        assertThat(repository.findPlayer(playerId).xp()).isEqualTo(250);

        PlayerStateMutation conflict = PlayerStateMutation.setProgress(
                operationId, playerId, "RenamedSam", "miner", 10, 2, 999, 9, NOW);
        assertThat(repository.mutatePlayerState(conflict).outcome())
                .isEqualTo(PlayerStateMutationResult.Outcome.OPERATION_ID_CONFLICT);
        assertThat(repository.findPlayer(playerId).xp()).isEqualTo(250);
    }

    @Test
    void resetProgressClearsAssignmentsCooldownsAndStreaksInTheSameRollbackBoundary() {
        UUID playerId = member(80, 4);
        ActiveAssignment original = issue(playerId, task("stone", 8), 2);
        repository.recordKitClaim(playerId, "miner", "starter", NOW.minusSeconds(20));
        repository.saveAssignmentStreak(new AssignmentStreak(
                playerId, "miner", 4, TODAY.minusDays(1), NOW.minusSeconds(10)));
        PlayerStateMutation reset = PlayerStateMutation.resetProgress(
                UUID.randomUUID(), playerId, "ResetSam", "miner", 80, 4, NOW);

        repository.setTrustedMutationFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.TrustedMutationCheckpoint.PLAYER_STATE_AFTER_KIT_COOLDOWN_CLEAR) {
                throw new SQLException("injected reset rollback");
            }
        });
        assertThatThrownBy(() -> repository.mutatePlayerState(reset))
                .isInstanceOf(StorageException.class);

        PlayerGuildState rolledBack = repository.findPlayer(playerId);
        assertThat(rolledBack.playerName()).isEqualTo("Sam");
        assertThat(rolledBack.xp()).isEqualTo(80);
        assertThat(rolledBack.level()).isEqualTo(4);
        assertThat(repository.assignments(playerId)).containsExactly(original);
        assertThat(repository.kitLastClaimed(playerId, "miner", "starter"))
                .isEqualTo(NOW.minusSeconds(20));
        assertThat(repository.assignmentStreak(playerId, "miner", NOW).streakDays()).isEqualTo(4);

        repository.setTrustedMutationFaultInjector(null);
        PlayerStateMutationResult applied = repository.mutatePlayerState(reset);
        assertThat(applied.outcome()).isEqualTo(PlayerStateMutationResult.Outcome.APPLIED);
        assertThat(applied.playerState().playerName()).isEqualTo("ResetSam");
        assertThat(applied.playerState().xp()).isZero();
        assertThat(applied.playerState().level()).isEqualTo(1);
        assertThat(applied.assignments()).isEmpty();
        assertThat(repository.assignments(playerId)).isEmpty();
        assertThat(repository.kitLastClaimed(playerId, "miner", "starter")).isNull();
        assertThat(repository.assignmentStreak(playerId, "miner", NOW).streakDays()).isZero();

        reopenRepository();
        PlayerStateMutationResult replay = repository.mutatePlayerState(reset);
        assertThat(replay.outcome()).isEqualTo(PlayerStateMutationResult.Outcome.REPLAYED);
        assertThat(replay.playerState()).isEqualTo(applied.playerState());
        assertThat(replay.assignments()).isEmpty();
    }

    @Test
    void replaceAssignmentsRollsBackAfterDeleteAndActiveReceiptDoesNotClaimTheOperationId() {
        UUID playerId = member(0, 2);
        ActiveAssignment original = issue(playerId, task("old", 5), 1);
        UUID operationId = UUID.randomUUID();
        PlayerStateMutation replacement = PlayerStateMutation.replaceAssignments(
                operationId,
                playerId,
                "Sam",
                "miner",
                0,
                2,
                List.of(task("new-a", 3), task("new-b", 4)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );

        repository.setTrustedMutationFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.TrustedMutationCheckpoint.PLAYER_STATE_AFTER_ASSIGNMENT_DELETE) {
                throw new SQLException("injected replacement rollback");
            }
        });
        assertThatThrownBy(() -> repository.mutatePlayerState(replacement))
                .isInstanceOf(StorageException.class);
        assertThat(repository.assignments(playerId)).containsExactly(original);

        repository.setTrustedMutationFaultInjector(null);
        UUID benefitId = UUID.randomUUID();
        repository.prepareKitClaimReceipt(
                benefitId, playerId, "miner", "starter", 1, 0L, new byte[] {1}, NOW);
        assertThat(repository.mutatePlayerState(replacement).outcome())
                .isEqualTo(PlayerStateMutationResult.Outcome.PRECONDITION_FAILED);
        assertThat(repository.assignments(playerId)).containsExactly(original);

        repository.cancelAtomicBenefitReceipt(benefitId, NOW.plusSeconds(1));
        PlayerStateMutationResult applied = repository.mutatePlayerState(replacement);
        assertThat(applied.outcome()).isEqualTo(PlayerStateMutationResult.Outcome.APPLIED);
        assertThat(applied.assignments())
                .extracting(ActiveAssignment::taskId)
                .containsExactly("new-a", "new-b");

        AtomicBenefitReceiptPrepareResult collision = repository.prepareKitClaimReceipt(
                operationId,
                playerId,
                "miner",
                "other",
                1,
                0L,
                new byte[] {2},
                NOW.plusSeconds(2)
        );
        assertThat(collision.outcome())
                .isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT);
    }

    @Test
    void assignmentProgressBatchRollsBackEveryRowAndReplaysItsCommittedSnapshot() {
        UUID playerId = member(0, 2);
        List<ActiveAssignment> issued = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(task("one", 10), task("two", 10)),
                NOW.minusSeconds(30),
                NOW.plusSeconds(600)
        );
        ActiveAssignment first = issued.get(0);
        ActiveAssignment second = issued.get(1);
        UUID operationId = UUID.randomUUID();
        AssignmentProgressMutation mutation = new AssignmentProgressMutation(
                operationId,
                playerId,
                "miner",
                NOW,
                List.of(
                        new AssignmentProgressMutation.Update(first, 2),
                        new AssignmentProgressMutation.Update(second, 3)
                )
        );

        repository.setTrustedMutationFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.TrustedMutationCheckpoint.ASSIGNMENT_PROGRESS_AFTER_ROW_WRITE) {
                throw new SQLException("injected progress rollback");
            }
        });
        assertThatThrownBy(() -> repository.mutateAssignmentProgress(mutation))
                .isInstanceOf(StorageException.class);
        assertThat(repository.assignments(playerId))
                .extracting(ActiveAssignment::progress)
                .containsExactly(0, 0);

        repository.setTrustedMutationFaultInjector(null);
        AssignmentProgressMutationResult applied = repository.mutateAssignmentProgress(mutation);
        assertThat(applied.outcome()).isEqualTo(AssignmentProgressMutationResult.Outcome.APPLIED);
        assertThat(applied.assignments())
                .extracting(ActiveAssignment::progress)
                .containsExactly(2, 3);

        repository.updateAssignmentProgress(first.id(), 5);
        AssignmentProgressMutationResult replay = repository.mutateAssignmentProgress(mutation);
        assertThat(replay.outcome()).isEqualTo(AssignmentProgressMutationResult.Outcome.REPLAYED);
        assertThat(replay.assignments())
                .extracting(ActiveAssignment::progress)
                .containsExactly(2, 3);
        assertThat(repository.assignments(playerId))
                .extracting(ActiveAssignment::progress)
                .containsExactly(5, 3);

        AssignmentProgressMutation changed = new AssignmentProgressMutation(
                operationId,
                playerId,
                "miner",
                NOW,
                List.of(new AssignmentProgressMutation.Update(first, 4))
        );
        assertThat(repository.mutateAssignmentProgress(changed).outcome())
                .isEqualTo(AssignmentProgressMutationResult.Outcome.OPERATION_ID_CONFLICT);
    }

    @Test
    void assignmentProgressUsesFullRowFingerprintAndCrossDomainGuards() {
        UUID playerId = member(0, 2);
        ActiveAssignment assignment = issue(playerId, task("stone", 5), 1);
        UUID guardedOperation = UUID.randomUUID();
        AssignmentProgressMutation guarded = new AssignmentProgressMutation(
                guardedOperation,
                playerId,
                "miner",
                NOW,
                List.of(new AssignmentProgressMutation.Update(assignment, 2))
        );
        UUID benefitId = UUID.randomUUID();
        repository.prepareKitClaimReceipt(
                benefitId, playerId, "miner", "starter", 1, 0L, new byte[] {1}, NOW);

        assertThat(repository.mutateAssignmentProgress(guarded).outcome())
                .isEqualTo(AssignmentProgressMutationResult.Outcome.PRECONDITION_FAILED);
        assertThat(repository.assignments(playerId).getFirst().progress()).isEqualTo(1);

        repository.cancelAtomicBenefitReceipt(benefitId, NOW.plusSeconds(1));
        assertThat(repository.mutateAssignmentProgress(guarded).outcome())
                .isEqualTo(AssignmentProgressMutationResult.Outcome.APPLIED);

        ActiveAssignment current = repository.assignments(playerId).getFirst();
        AssignmentProgressMutation staleFingerprint = new AssignmentProgressMutation(
                UUID.randomUUID(),
                playerId,
                "miner",
                NOW.plusSeconds(2),
                List.of(new AssignmentProgressMutation.Update(
                        current.id(), current.progress(), current.progress() + 1, "0".repeat(64)))
        );
        AssignmentProgressMutationResult rejected = repository.mutateAssignmentProgress(staleFingerprint);
        assertThat(rejected.outcome())
                .isEqualTo(AssignmentProgressMutationResult.Outcome.PRECONDITION_FAILED);
        assertThat(repository.assignments(playerId).getFirst().progress()).isEqualTo(2);

        PlayerStateMutation crossDomainOwner = PlayerStateMutation.setProgress(
                UUID.randomUUID(), playerId, "Sam", "miner", 0, 2, 10, 2, NOW.plusSeconds(3));
        assertThat(repository.mutatePlayerState(crossDomainOwner).outcome())
                .isEqualTo(PlayerStateMutationResult.Outcome.APPLIED);
        AssignmentProgressMutation collision = new AssignmentProgressMutation(
                crossDomainOwner.operationId(),
                playerId,
                "miner",
                NOW.plusSeconds(4),
                List.of(new AssignmentProgressMutation.Update(current, 3))
        );
        assertThat(repository.mutateAssignmentProgress(collision).outcome())
                .isEqualTo(AssignmentProgressMutationResult.Outcome.OPERATION_ID_CONFLICT);
    }

    @Test
    void assignmentProgressWaitsForPreparedPackageButCommitsExactlyOnceAfterApplied() {
        UUID playerId = member(0, 2);
        ActiveAssignment assignment = issue(playerId, task("stone", 5), 0);
        UUID packageOperation = UUID.randomUUID();
        repository.prepareKitPackageUnpackReceipt(
                packageOperation,
                playerId,
                new byte[] {1},
                new byte[] {2},
                NOW
        );
        AssignmentProgressMutation mutation = new AssignmentProgressMutation(
                UUID.randomUUID(),
                playerId,
                "miner",
                NOW.plusSeconds(1),
                List.of(new AssignmentProgressMutation.Update(assignment, 1))
        );

        assertThat(repository.mutateAssignmentProgress(mutation).outcome())
                .isEqualTo(AssignmentProgressMutationResult.Outcome.PRECONDITION_FAILED);
        assertThat(repository.assignments(playerId).getFirst().progress()).isZero();

        repository.markKitPackageUnpackReceiptApplied(
                packageOperation, NOW.plusSeconds(2));
        assertThat(repository.mutateAssignmentProgress(mutation).outcome())
                .isEqualTo(AssignmentProgressMutationResult.Outcome.APPLIED);
        assertThat(repository.mutateAssignmentProgress(mutation).outcome())
                .isEqualTo(AssignmentProgressMutationResult.Outcome.REPLAYED);
        assertThat(repository.assignments(playerId).getFirst().progress()).isEqualTo(1);
        assertThat(repository.activeKitPackageUnpackReceipt(playerId).state())
                .isEqualTo(KitPackageUnpackReceipt.State.APPLIED);

        String noopFingerprint = "f".repeat(64);
        UUID noopOperation = UUID.randomUUID();
        List<ActiveAssignment> snapshot = repository.assignments(playerId);
        assertThat(repository.recordAssignmentProgressCallerNoop(
                noopOperation,
                noopFingerprint,
                playerId,
                "miner",
                NOW.plusSeconds(3),
                snapshot
        ).outcome()).isEqualTo(AssignmentProgressMutationResult.Outcome.APPLIED);
        assertThat(repository.recordAssignmentProgressCallerNoop(
                noopOperation,
                noopFingerprint,
                playerId,
                "miner",
                NOW.plusSeconds(3),
                snapshot
        ).outcome()).isEqualTo(AssignmentProgressMutationResult.Outcome.REPLAYED);
        assertThat(repository.assignments(playerId).getFirst().progress()).isEqualTo(1);
    }

    @Test
    void trustedOperationReplayHistoryIsBoundedPerPlayer() throws Exception {
        UUID playerId = member(0, 2);
        issue(playerId, task("long-running", 1_000), 0);
        AssignmentProgressMutation latestProgress = null;
        for (int index = 0;
             index < GuildRepository.ASSIGNMENT_PROGRESS_OPERATION_RETENTION + 1;
             index++) {
            ActiveAssignment current = repository.assignments(playerId).getFirst();
            latestProgress = new AssignmentProgressMutation(
                    UUID.randomUUID(),
                    playerId,
                    "miner",
                    NOW.plusSeconds(index),
                    List.of(new AssignmentProgressMutation.Update(
                            current, current.progress() + 1))
            );
            assertThat(repository.mutateAssignmentProgress(latestProgress).committed()).isTrue();
        }

        assertThat(rowCount("assignment_progress_operations"))
                .isEqualTo(GuildRepository.ASSIGNMENT_PROGRESS_OPERATION_RETENTION);
        assertThat(rowCount("assignment_progress_operation_assignments"))
                .isEqualTo(GuildRepository.ASSIGNMENT_PROGRESS_OPERATION_RETENTION);
        assertThat(repository.mutateAssignmentProgress(latestProgress).outcome())
                .isEqualTo(AssignmentProgressMutationResult.Outcome.REPLAYED);

        for (int index = 0;
             index < GuildRepository.PLAYER_STATE_OPERATION_RETENTION + 1;
             index++) {
            PlayerGuildState current = repository.findPlayer(playerId);
            PlayerStateMutation mutation = PlayerStateMutation.setProgress(
                    UUID.randomUUID(),
                    playerId,
                    "Sam",
                    "miner",
                    current.xp(),
                    current.level(),
                    current.xp() + 1,
                    current.level(),
                    NOW.plusSeconds(1_000L + index)
            );
            assertThat(repository.mutatePlayerState(mutation).committed()).isTrue();
        }
        assertThat(rowCount("player_state_operations"))
                .isEqualTo(GuildRepository.PLAYER_STATE_OPERATION_RETENTION);
        assertThat(rowCount("player_state_operation_assignments"))
                .isEqualTo(GuildRepository.PLAYER_STATE_OPERATION_RETENTION);
    }

    private UUID member(int xp, int level) {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        repository.setProgress(playerId, xp, level, NOW.minusSeconds(90));
        return playerId;
    }

    private ActiveAssignment issue(UUID playerId, TaskDefinition task, int progress) {
        ActiveAssignment assignment = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(task),
                NOW.minusSeconds(60),
                NOW.plusSeconds(600)
        ).getFirst();
        if (progress > 0) {
            repository.updateAssignmentProgress(assignment.id(), progress);
        }
        return repository.assignments(playerId).getFirst();
    }

    private TaskDefinition task(String id, int goal) {
        return new TaskDefinition(
                id,
                TaskType.BREAK_BLOCK,
                "Break stone",
                1,
                goal,
                20,
                Set.of(Material.STONE),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of()
        );
    }

    private void reopenRepository() {
        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);
    }

    private int rowCount(String table) throws Exception {
        Set<String> supported = Set.of(
                "player_state_operations",
                "player_state_operation_assignments",
                "assignment_progress_operations",
                "assignment_progress_operation_assignments"
        );
        if (!supported.contains(table)) {
            throw new IllegalArgumentException("unsupported table");
        }
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + new File(tempDir, "guilds.db").getAbsolutePath());
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM " + table);
             ResultSet resultSet = statement.executeQuery()) {
            return resultSet.next() ? resultSet.getInt(1) : 0;
        }
    }
}
