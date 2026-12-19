package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentItemAmount;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import java.io.File;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class GuildRepositoryAssignmentTurnInTest {
    private static final Instant NOW = Instant.parse("2026-07-13T23:30:00Z");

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
    void directTurnInCommitsXpLevelAssignmentAndStreakExactlyOnce() {
        UUID playerId = joinedPlayer();
        ActiveAssignment assignment = issue(playerId, task("stone", 10, 50), 10);
        AssignmentTurnInMutation mutation = mutation(
                UUID.randomUUID(),
                playerId,
                List.of(assignment),
                List.of(),
                List.of(),
                NOW
        );

        AssignmentTurnInResult applied = repository.mutateAssignmentTurnIn(mutation);
        AssignmentTurnInResult replayed = repository.mutateAssignmentTurnIn(mutation);

        assertThat(applied.outcome()).isEqualTo(AssignmentTurnInResult.Outcome.APPLIED);
        assertThat(applied.turnedInAssignmentIds()).containsExactly(assignment.id());
        assertThat(applied.taskXp()).isEqualTo(50);
        assertThat(applied.completionBonus()).isEqualTo(10);
        assertThat(applied.streakBonus()).isEqualTo(6);
        assertThat(applied.totalXp()).isEqualTo(66);
        assertThat(applied.playerState().xp()).isEqualTo(66);
        assertThat(applied.streak().streakDays()).isEqualTo(1);
        assertThat(repository.assignments(playerId).getFirst().turnedIn()).isTrue();

        assertThat(replayed.outcome()).isEqualTo(AssignmentTurnInResult.Outcome.REPLAYED);
        assertThat(replayed.totalXp()).isEqualTo(66);
        assertThat(repository.findPlayer(playerId).xp()).isEqualTo(66);
        assertThat(repository.assignmentStreak(playerId, "miner", NOW).streakDays()).isEqualTo(1);
    }

    @Test
    void directTurnInReplayWinsOverANewerActiveReceipt() {
        UUID playerId = joinedPlayer();
        ActiveAssignment completedAssignment = issue(playerId, task("stone", 10, 50), 10);
        AssignmentTurnInMutation committed = mutation(
                UUID.randomUUID(), playerId, List.of(completedAssignment), List.of(), List.of(), NOW);
        assertThat(repository.mutateAssignmentTurnIn(committed).outcome())
                .isEqualTo(AssignmentTurnInResult.Outcome.APPLIED);

        ActiveAssignment replacement = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(task("replacement", 10, 50)),
                NOW.plusSeconds(1),
                NOW.plusSeconds(600)
        ).getFirst();
        AssignmentTurnInMutation active = deliveryMutation(
                UUID.randomUUID(), playerId, replacement, 2, Material.STONE, NOW.plusSeconds(2));
        repository.prepareAssignmentTurnInReceipt(active, NOW.plusSeconds(2));

        AssignmentTurnInResult replay = repository.mutateAssignmentTurnIn(committed);

        assertThat(replay.outcome()).isEqualTo(AssignmentTurnInResult.Outcome.REPLAYED);
        assertThat(replay.totalXp()).isEqualTo(66);
        assertThat(repository.findPlayer(playerId).xp()).isEqualTo(66);
    }

    @Test
    void committedTurnInReplayReturnsExactHistoricalSnapshotsAfterStateDriftAndReopen() {
        UUID playerId = joinedPlayer();
        ActiveAssignment assignment = issue(playerId, task("historical", 10, 50), 10);
        AssignmentTurnInMutation mutation = mutation(
                UUID.randomUUID(), playerId, List.of(assignment), List.of(), List.of(), NOW);
        AssignmentTurnInResult applied = repository.mutateAssignmentTurnIn(mutation);

        repository.setProgress(playerId, 999, 5, NOW.plusSeconds(10));
        repository.replaceAssignments(
                playerId,
                "miner",
                List.of(task("replacement", 20, 5)),
                NOW.plusSeconds(10),
                NOW.plusSeconds(600)
        );
        repository.saveAssignmentStreak(new AssignmentStreak(
                playerId,
                "miner",
                5,
                LocalDate.parse("2026-07-20"),
                NOW.plusSeconds(10)
        ));
        reopenRepository();

        AssignmentTurnInResult replay = repository.mutateAssignmentTurnIn(mutation);

        assertThat(replay.outcome()).isEqualTo(AssignmentTurnInResult.Outcome.REPLAYED);
        assertThat(replay.playerState()).isEqualTo(applied.playerState());
        assertThat(replay.assignments()).isEqualTo(applied.assignments());
        assertThat(replay.streak()).isEqualTo(applied.streak());
        assertThat(replay.turnedInAssignmentIds()).isEqualTo(applied.turnedInAssignmentIds());
        assertThat(replay.previousXp()).isEqualTo(applied.previousXp());
        assertThat(replay.previousLevel()).isEqualTo(applied.previousLevel());
        assertThat(replay.taskXp()).isEqualTo(applied.taskXp());
        assertThat(replay.completionBonus()).isEqualTo(applied.completionBonus());
        assertThat(replay.streakBonus()).isEqualTo(applied.streakBonus());
        assertThat(replay.totalXp()).isEqualTo(applied.totalXp());
        assertThat(replay.streakDays()).isEqualTo(applied.streakDays());
        assertThat(repository.findPlayer(playerId).xp()).isEqualTo(999);
        assertThat(repository.assignments(playerId))
                .extracting(ActiveAssignment::taskId)
                .containsExactly("replacement");
        assertThat(repository.assignmentStreak(playerId, "miner", NOW).streakDays())
                .isEqualTo(5);
    }

    @Test
    void receiptFinalizationCommitsDeliveryStockAndTurnInInOneTransaction() {
        UUID playerId = joinedPlayer();
        ActiveAssignment assignment = issue(playerId, task("stone", 5, 40), 2);
        AssignmentItemAmount debit = new AssignmentItemAmount(Material.STONE, null, 3);
        AssignmentTurnInMutation mutation = mutation(
                UUID.randomUUID(),
                playerId,
                List.of(assignment),
                List.of(new AssignmentTurnInMutation.DeliveryProgress(
                        assignment.id(), 2, 5, List.of(debit))),
                List.of(debit),
                NOW
        );

        AssignmentTurnInReceiptPrepareResult prepared =
                repository.prepareAssignmentTurnInReceipt(mutation, NOW);
        repository.markAssignmentTurnInReceiptApplying(mutation.operationId(), NOW.plusSeconds(1));
        repository.markAssignmentTurnInReceiptDebited(mutation.operationId(), NOW.plusSeconds(2));
        AssignmentTurnInReceiptFinalizationResult committed =
                repository.finalizeAssignmentTurnInReceipt(mutation.operationId(), NOW.plusSeconds(3));
        AssignmentTurnInReceiptFinalizationResult replayed =
                repository.finalizeAssignmentTurnInReceipt(mutation.operationId(), NOW.plusSeconds(4));

        assertThat(prepared.outcome()).isEqualTo(AssignmentTurnInReceiptPrepareResult.Outcome.PREPARED);
        assertThat(committed.outcome())
                .isEqualTo(AssignmentTurnInReceiptFinalizationResult.Outcome.COMMITTED);
        assertThat(committed.receipt().state()).isEqualTo(AssignmentTurnInReceipt.State.COMMITTED);
        assertThat(committed.turnInResult().playerState().xp()).isEqualTo(55);
        assertThat(repository.assignments(playerId).getFirst()).satisfies(stored -> {
            assertThat(stored.progress()).isEqualTo(5);
            assertThat(stored.turnedIn()).isTrue();
        });
        assertThat(repository.guildStock("miner")).containsExactly(Map.entry(Material.STONE, 3));
        assertThat(replayed.outcome())
                .isEqualTo(AssignmentTurnInReceiptFinalizationResult.Outcome.REPLAYED);
        assertThat(repository.findPlayer(playerId).xp()).isEqualTo(55);
        assertThat(repository.guildStock("miner")).containsExactly(Map.entry(Material.STONE, 3));
        assertThat(repository.unsettledAssignmentTurnInReceipts(playerId))
                .extracting(AssignmentTurnInReceipt::operationId)
                .containsExactly(mutation.operationId());
    }

    @Test
    void committedReceiptDoesNotBlockAnotherPartialDeliveryInSameSession() {
        UUID playerId = joinedPlayer();
        ActiveAssignment original = issue(playerId, task("stone", 10, 50), 0);
        AssignmentTurnInMutation first = deliveryMutation(
                UUID.randomUUID(), playerId, original, 2, Material.STONE, NOW);
        commitReceipt(first, NOW);

        ActiveAssignment afterFirst = repository.assignments(playerId).getFirst();
        AssignmentTurnInMutation second = deliveryMutation(
                UUID.randomUUID(), playerId, afterFirst, 5, Material.STONE, NOW.plusSeconds(10));
        AssignmentTurnInReceiptPrepareResult secondPrepared =
                repository.prepareAssignmentTurnInReceipt(second, NOW.plusSeconds(10));

        assertThat(repository.unsettledAssignmentTurnInReceipts(playerId))
                .extracting(AssignmentTurnInReceipt::operationId)
                .containsExactly(second.operationId(), first.operationId());

        repository.cancelAssignmentTurnInReceipt(second.operationId(), NOW.plusSeconds(11));
        assertThat(repository.markAssignmentTurnInReceiptRecovering(
                first.operationId(), NOW.plusSeconds(12)).state())
                .isEqualTo(AssignmentTurnInReceipt.State.RECOVERING);
        assertThat(repository.abortAssignmentTurnInRecoveryDebit(first.operationId()).state())
                .isEqualTo(AssignmentTurnInReceipt.State.COMMITTED);

        AssignmentTurnInMutation replacement = deliveryMutation(
                UUID.randomUUID(), playerId, afterFirst, 5, Material.STONE, NOW.plusSeconds(13));
        repository.prepareAssignmentTurnInReceipt(replacement, NOW.plusSeconds(13));
        repository.markAssignmentTurnInReceiptApplying(replacement.operationId(), NOW.plusSeconds(14));
        repository.markAssignmentTurnInReceiptDebited(replacement.operationId(), NOW.plusSeconds(15));
        AssignmentTurnInReceiptFinalizationResult secondCommitted =
                repository.finalizeAssignmentTurnInReceipt(replacement.operationId(), NOW.plusSeconds(16));

        assertThat(secondPrepared.outcome()).isEqualTo(AssignmentTurnInReceiptPrepareResult.Outcome.PREPARED);
        assertThat(secondCommitted.outcome())
                .isEqualTo(AssignmentTurnInReceiptFinalizationResult.Outcome.COMMITTED);
        assertThat(repository.activeAssignmentTurnInReceipt(playerId)).isNull();
        assertThat(repository.unsettledAssignmentTurnInReceipts(playerId))
                .extracting(AssignmentTurnInReceipt::operationId)
                .containsExactly(first.operationId(), replacement.operationId());

        repository.settleAssignmentTurnInReceipt(first.operationId(), NOW.plusSeconds(17));
        assertThat(repository.unsettledAssignmentTurnInReceipts(playerId))
                .extracting(AssignmentTurnInReceipt::operationId)
                .containsExactly(replacement.operationId());
        repository.settleAssignmentTurnInReceipt(replacement.operationId(), NOW.plusSeconds(18));
        assertThat(repository.unsettledAssignmentTurnInReceipts(playerId)).isEmpty();
    }

    @Test
    void activeReceiptBlocksOverlappingDeliveryAndLegacyAssignmentMutation() {
        UUID playerId = joinedPlayer();
        ActiveAssignment assignment = issue(playerId, task("stone", 10, 50), 0);
        AssignmentTurnInMutation first = deliveryMutation(
                UUID.randomUUID(), playerId, assignment, 2, Material.STONE, NOW);
        AssignmentTurnInMutation second = deliveryMutation(
                UUID.randomUUID(), playerId, assignment, 3, Material.STONE, NOW.plusSeconds(1));
        repository.prepareAssignmentTurnInReceipt(first, NOW);

        AssignmentTurnInReceiptPrepareResult blocked =
                repository.prepareAssignmentTurnInReceipt(second, NOW.plusSeconds(1));

        assertThat(blocked.outcome())
                .isEqualTo(AssignmentTurnInReceiptPrepareResult.Outcome.PLAYER_HAS_UNSETTLED);
        assertThatThrownBy(() -> repository.updateAssignmentProgress(assignment.id(), 1))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("Could not update assignment progress");
        assertThat(repository.assignments(playerId).getFirst().progress()).isZero();
    }

    @Test
    void immutableAssignmentRowDriftRejectsFinalizationAfterDebit() throws Exception {
        UUID playerId = joinedPlayer();
        ActiveAssignment assignment = issue(playerId, task("stone", 5, 40), 2);
        AssignmentTurnInMutation mutation = deliveryMutation(
                UUID.randomUUID(), playerId, assignment, 5, Material.STONE, NOW);
        repository.prepareAssignmentTurnInReceipt(mutation, NOW);

        try (var connection = DriverManager.getConnection(
                "jdbc:sqlite:" + new File(tempDir, "guilds.db").getAbsolutePath());
             var statement = connection.prepareStatement(
                     "UPDATE assignments SET xp = ? WHERE id = ?")) {
            statement.setInt(1, 999);
            statement.setLong(2, assignment.id());
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }

        repository.markAssignmentTurnInReceiptApplying(mutation.operationId(), NOW.plusSeconds(1));
        repository.markAssignmentTurnInReceiptDebited(mutation.operationId(), NOW.plusSeconds(2));
        AssignmentTurnInReceiptFinalizationResult rejected =
                repository.finalizeAssignmentTurnInReceipt(mutation.operationId(), NOW.plusSeconds(3));

        assertThat(rejected.outcome())
                .isEqualTo(AssignmentTurnInReceiptFinalizationResult.Outcome.TURN_IN_REJECTED);
        assertThat(rejected.receipt().state()).isEqualTo(AssignmentTurnInReceipt.State.DEBITED);
        assertThat(repository.findPlayer(playerId).xp()).isZero();
        assertThat(repository.assignments(playerId).getFirst()).satisfies(stored -> {
            assertThat(stored.progress()).isEqualTo(2);
            assertThat(stored.turnedIn()).isFalse();
        });
        assertThat(repository.guildStock("miner")).isEmpty();
    }

    @Test
    void receiptPayloadMustMatchItsDurableHeaderFingerprint() throws Exception {
        UUID playerId = joinedPlayer();
        ActiveAssignment assignment = issue(playerId, task("stone", 5, 40), 2);
        AssignmentTurnInMutation mutation = deliveryMutation(
                UUID.randomUUID(), playerId, assignment, 5, Material.STONE, NOW);
        repository.prepareAssignmentTurnInReceipt(mutation, NOW);

        try (var connection = DriverManager.getConnection(
                "jdbc:sqlite:" + new File(tempDir, "guilds.db").getAbsolutePath());
             var statement = connection.prepareStatement("""
                     UPDATE assignment_turn_in_receipt_stock
                     SET amount = ?
                     WHERE operation_id = ? AND item_index = 0
                     """)) {
            statement.setInt(1, 2);
            statement.setString(2, mutation.operationId().toString());
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }

        assertThatThrownBy(() -> repository.assignmentTurnInReceipt(mutation.operationId()))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("Could not load assignment turn-in receipt");
    }

    @Test
    void activePaidMembershipReceiptBlocksLegacyAssignmentProgressAndStreakWrites() {
        UUID playerId = joinedPlayer();
        ActiveAssignment assignment = issue(playerId, task("stone", 10, 50), 0);
        MembershipMutation paidSwitch = MembershipMutation.switchGuild(
                UUID.randomUUID(),
                playerId,
                "Sam",
                "miner",
                "farmer",
                List.of(),
                List.of(task("wheat", 10, 50)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
        repository.preparePaidMembershipReceipt(
                paidSwitch, List.of(new ItemAmount(Material.EMERALD, 5)), NOW);

        assertThatThrownBy(() -> repository.setProgress(playerId, 20, 1, NOW.plusSeconds(1)))
                .isInstanceOf(StorageException.class);
        assertThatThrownBy(() -> repository.updateAssignmentProgress(assignment.id(), 2))
                .isInstanceOf(StorageException.class);
        assertThatThrownBy(() -> repository.saveAssignmentStreak(
                AssignmentStreak.empty(playerId, "miner", NOW.plusSeconds(1))))
                .isInstanceOf(StorageException.class);
        assertThat(repository.findPlayer(playerId).xp()).isZero();
        assertThat(repository.assignments(playerId).getFirst().progress()).isZero();

        repository.cancelPaidMembershipReceipt(paidSwitch.operationId(), NOW.plusSeconds(2));
        repository.setProgress(playerId, 20, 1, NOW.plusSeconds(3));
        repository.updateAssignmentProgress(assignment.id(), 2);
        assertThat(repository.findPlayer(playerId).xp()).isEqualTo(20);
        assertThat(repository.assignments(playerId).getFirst().progress()).isEqualTo(2);
    }

    @ParameterizedTest
    @EnumSource(value = GuildRepository.AssignmentTurnInCheckpoint.class, names = {
            "AFTER_DELIVERY_PROGRESS",
            "AFTER_MATERIAL_STOCK_CREDIT",
            "AFTER_POTION_STOCK_CREDIT",
            "AFTER_PLAYER_PROGRESS_WRITE",
            "AFTER_ASSIGNMENTS_TURNED_IN",
            "AFTER_STREAK_WRITE",
            "AFTER_OPERATION_RESULT_WRITE",
            "AFTER_COMMITTED_STATE_WRITE"
    })
    void injectedFinalizationFailureRollsBackEverySqlAggregateAndRetryCommits(
            GuildRepository.AssignmentTurnInCheckpoint failedCheckpoint
    ) {
        UUID playerId = joinedPlayer();
        ActiveAssignment assignment = issue(playerId, mixedDeliveryTask(), 0);
        AssignmentItemAmount stone = new AssignmentItemAmount(Material.STONE, null, 2);
        AssignmentItemAmount potion =
                new AssignmentItemAmount(Material.SPLASH_POTION, PotionType.HEALING, 1);
        AssignmentTurnInMutation mutation = mutation(
                UUID.randomUUID(),
                playerId,
                List.of(assignment),
                List.of(new AssignmentTurnInMutation.DeliveryProgress(
                        assignment.id(), 0, 3, List.of(stone, potion))),
                List.of(stone, potion),
                NOW
        );
        repository.prepareAssignmentTurnInReceipt(mutation, NOW);
        repository.markAssignmentTurnInReceiptApplying(mutation.operationId(), NOW.plusSeconds(1));
        repository.markAssignmentTurnInReceiptDebited(mutation.operationId(), NOW.plusSeconds(2));
        repository.setAssignmentTurnInFaultInjector(checkpoint -> {
            if (checkpoint == failedCheckpoint) {
                throw new SQLException("injected finalization failure");
            }
        });

        assertThatThrownBy(() -> repository.finalizeAssignmentTurnInReceipt(
                mutation.operationId(), NOW.plusSeconds(3)))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("Could not finalize assignment turn-in receipt");

        assertThat(repository.assignmentTurnInReceipt(mutation.operationId()).state())
                .isEqualTo(AssignmentTurnInReceipt.State.DEBITED);
        assertThat(repository.findPlayer(playerId).xp()).isZero();
        assertThat(repository.assignments(playerId).getFirst()).satisfies(stored -> {
            assertThat(stored.progress()).isZero();
            assertThat(stored.turnedIn()).isFalse();
        });
        assertThat(repository.guildStock("miner")).isEmpty();
        assertThat(repository.guildPotionStock("miner")).isEmpty();
        assertThat(repository.assignmentStreak(playerId, "miner", NOW).streakDays()).isZero();

        repository.setAssignmentTurnInFaultInjector(null);
        assertThat(repository.finalizeAssignmentTurnInReceipt(
                mutation.operationId(), NOW.plusSeconds(4)).outcome())
                .isEqualTo(AssignmentTurnInReceiptFinalizationResult.Outcome.COMMITTED);
        assertThat(repository.guildStock("miner")).containsExactly(Map.entry(Material.STONE, 2));
        assertThat(repository.guildPotionStock("miner")).singleElement().satisfies(entry -> {
            assertThat(entry.material()).isEqualTo(Material.SPLASH_POTION);
            assertThat(entry.potionType()).isEqualTo(PotionType.HEALING);
            assertThat(entry.amount()).isEqualTo(1);
        });
    }

    @Test
    void lostFinalizationAcknowledgementReplaysWithoutDuplicatingRewards() {
        UUID playerId = joinedPlayer();
        ActiveAssignment assignment = issue(playerId, task("stone", 5, 40), 2);
        AssignmentTurnInMutation mutation = deliveryMutation(
                UUID.randomUUID(), playerId, assignment, 5, Material.STONE, NOW);
        repository.prepareAssignmentTurnInReceipt(mutation, NOW);
        repository.markAssignmentTurnInReceiptApplying(mutation.operationId(), NOW.plusSeconds(1));
        repository.markAssignmentTurnInReceiptDebited(mutation.operationId(), NOW.plusSeconds(2));
        AtomicBoolean loseAcknowledgement = new AtomicBoolean(true);
        repository.setAssignmentTurnInFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.AssignmentTurnInCheckpoint.AFTER_FINALIZE_COMMIT
                    && loseAcknowledgement.getAndSet(false)) {
                throw new SQLException("injected lost acknowledgement");
            }
        });

        assertThatThrownBy(() -> repository.finalizeAssignmentTurnInReceipt(
                mutation.operationId(), NOW.plusSeconds(3)))
                .isInstanceOf(StorageException.class);
        AssignmentTurnInReceiptFinalizationResult replay = repository.finalizeAssignmentTurnInReceipt(
                mutation.operationId(), NOW.plusSeconds(4));

        assertThat(replay.outcome()).isEqualTo(AssignmentTurnInReceiptFinalizationResult.Outcome.REPLAYED);
        assertThat(repository.findPlayer(playerId).xp()).isEqualTo(55);
        assertThat(repository.guildStock("miner")).containsExactly(Map.entry(Material.STONE, 3));
    }

    @Test
    void fullReceiptPayloadAndRecoveryStateSurviveRepositoryReopen() {
        UUID playerId = joinedPlayer();
        ActiveAssignment assignment = issue(playerId, potionTask(), 0);
        AssignmentItemAmount debit = new AssignmentItemAmount(Material.SPLASH_POTION, PotionType.HEALING, 2);
        AssignmentTurnInMutation mutation = mutation(
                UUID.randomUUID(),
                playerId,
                List.of(assignment),
                List.of(new AssignmentTurnInMutation.DeliveryProgress(
                        assignment.id(), 0, 2, List.of(debit))),
                List.of(debit),
                NOW
        );
        repository.prepareAssignmentTurnInReceipt(mutation, NOW);
        repository.markAssignmentTurnInReceiptApplying(mutation.operationId(), NOW.plusSeconds(1));
        repository.markAssignmentTurnInReceiptDebited(mutation.operationId(), NOW.plusSeconds(2));
        repository.markAssignmentTurnInReceiptRecovering(mutation.operationId(), NOW.plusSeconds(3));

        reopenRepository();

        AssignmentTurnInReceipt reopened = repository.assignmentTurnInReceipt(mutation.operationId());
        assertThat(reopened.state()).isEqualTo(AssignmentTurnInReceipt.State.RECOVERING);
        assertThat(reopened.mutation()).isEqualTo(mutation);
        assertThat(reopened.debit()).containsExactly(debit);
        assertThat(repository.unsettledAssignmentTurnInReceipts(playerId)).containsExactly(reopened);
        assertThat(repository.completeAssignmentTurnInRecoveryDebit(
                mutation.operationId(), NOW.plusSeconds(4)).state())
                .isEqualTo(AssignmentTurnInReceipt.State.DEBITED);
    }

    @Test
    void committedOriginRecoverySurvivesReopenAndResumesCommittedBeforeSettlement() {
        UUID playerId = joinedPlayer();
        ActiveAssignment assignment = issue(playerId, task("stone", 5, 40), 2);
        AssignmentTurnInMutation mutation = deliveryMutation(
                UUID.randomUUID(), playerId, assignment, 5, Material.STONE, NOW);
        commitReceipt(mutation, NOW);
        Instant committedAt = repository.assignmentTurnInReceipt(mutation.operationId()).committedAt();

        repository.markAssignmentTurnInReceiptRecovering(
                mutation.operationId(), NOW.plusSeconds(4));
        reopenRepository();

        AssignmentTurnInReceipt recovering = repository.assignmentTurnInReceipt(mutation.operationId());
        assertThat(recovering.state()).isEqualTo(AssignmentTurnInReceipt.State.RECOVERING);
        assertThat(recovering.committedAt()).isEqualTo(committedAt);
        AssignmentTurnInReceipt recovered = repository.completeAssignmentTurnInRecoveryDebit(
                mutation.operationId(), NOW.plusSeconds(5));
        assertThat(recovered.state()).isEqualTo(AssignmentTurnInReceipt.State.COMMITTED);
        assertThat(recovered.committedAt()).isEqualTo(committedAt);

        AssignmentTurnInReceipt settled = repository.settleAssignmentTurnInReceipt(
                mutation.operationId(), NOW.plusSeconds(6));
        assertThat(settled.state()).isEqualTo(AssignmentTurnInReceipt.State.SETTLED);
        assertThat(repository.unsettledAssignmentTurnInReceipts(playerId)).isEmpty();
    }

    private UUID joinedPlayer() {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(60));
        return playerId;
    }

    private ActiveAssignment issue(UUID playerId, TaskDefinition task, int progress) {
        ActiveAssignment assignment = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(task),
                NOW.minusSeconds(30),
                NOW.plusSeconds(600)
        ).getFirst();
        if (progress > 0) {
            repository.updateAssignmentProgress(assignment.id(), progress);
        }
        return repository.assignments(playerId).getFirst();
    }

    private AssignmentTurnInMutation deliveryMutation(
            UUID operationId,
            UUID playerId,
            ActiveAssignment assignment,
            int newProgress,
            Material material,
            Instant occurredAt
    ) {
        int amount = newProgress - assignment.progress();
        AssignmentItemAmount debit = new AssignmentItemAmount(material, null, amount);
        return mutation(
                operationId,
                playerId,
                List.of(assignment),
                List.of(new AssignmentTurnInMutation.DeliveryProgress(
                        assignment.id(), assignment.progress(), newProgress, List.of(debit))),
                List.of(debit),
                occurredAt
        );
    }

    private AssignmentTurnInMutation mutation(
            UUID operationId,
            UUID playerId,
            List<ActiveAssignment> assignments,
            List<AssignmentTurnInMutation.DeliveryProgress> deliveryProgress,
            List<AssignmentItemAmount> stockCredit,
            Instant occurredAt
    ) {
        return new AssignmentTurnInMutation(
                operationId,
                playerId,
                "miner",
                occurredAt,
                LocalDate.of(2026, 7, 13),
                assignments.stream()
                        .map(AssignmentTurnInMutation.AssignmentExpectation::new)
                        .toList(),
                deliveryProgress,
                stockCredit,
                1,
                List.of(10),
                5,
                10D,
                Map.of(1, 0, 2, 100),
                occurredAt
        );
    }

    private void commitReceipt(AssignmentTurnInMutation mutation, Instant now) {
        repository.prepareAssignmentTurnInReceipt(mutation, now);
        repository.markAssignmentTurnInReceiptApplying(mutation.operationId(), now.plusSeconds(1));
        repository.markAssignmentTurnInReceiptDebited(mutation.operationId(), now.plusSeconds(2));
        assertThat(repository.finalizeAssignmentTurnInReceipt(
                mutation.operationId(), now.plusSeconds(3)).committed()).isTrue();
    }

    private void reopenRepository() {
        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);
    }

    private TaskDefinition task(String id, int goal, int xp) {
        return new TaskDefinition(
                id,
                TaskType.DELIVER_ITEM,
                "Deliver stone",
                1,
                goal,
                xp,
                Set.of(Material.STONE),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of()
        );
    }

    private TaskDefinition potionTask() {
        return new TaskDefinition(
                "healing",
                TaskType.DELIVER_ITEM,
                "Deliver healing potions",
                1,
                2,
                40,
                Set.of(Material.SPLASH_POTION),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(PotionType.HEALING)
        );
    }

    private TaskDefinition mixedDeliveryTask() {
        return new TaskDefinition(
                "mixed",
                TaskType.DELIVER_ITEM,
                "Deliver stone and a healing potion",
                1,
                3,
                40,
                Set.of(Material.STONE, Material.SPLASH_POTION),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of()
        );
    }
}
