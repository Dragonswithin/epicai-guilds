package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentItemAmount;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.PotionStockEntry;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import java.io.File;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Exercises every Assignment turn-in fault checkpoint through its owning
 * repository operation. A fault before commit must leave no partial write; a
 * fault after commit models a lost acknowledgement and must replay exactly one
 * durable transition or result, including after repository reopen.
 */
class GuildRepositoryAssignmentTurnInFaultMatrixTest {
    private static final Instant NOW = Instant.parse("2026-07-14T08:00:00Z");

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

    @ParameterizedTest(name = "{0}")
    @EnumSource(GuildRepository.AssignmentTurnInCheckpoint.class)
    void everyCheckpointRollsBackOrReplaysItsSingleDurableBoundary(
            GuildRepository.AssignmentTurnInCheckpoint checkpoint
    ) {
        switch (checkpoint) {
            case AFTER_PREPARE_HEADER,
                    AFTER_PREPARE_EXPECTATIONS,
                    AFTER_PREPARE_DELIVERIES,
                    AFTER_PREPARE_RULES,
                    BEFORE_PREPARE_COMMIT,
                    AFTER_PREPARE_COMMIT -> verifyPrepare(checkpoint);
            case AFTER_APPLYING_STATE_WRITE,
                    BEFORE_APPLYING_COMMIT,
                    AFTER_APPLYING_COMMIT -> verifyApplying(checkpoint);
            case AFTER_DEBIT_STATE_WRITE,
                    BEFORE_DEBIT_COMMIT,
                    AFTER_DEBIT_COMMIT -> verifyDebit(checkpoint);
            case AFTER_RECOVERING_STATE_WRITE,
                    BEFORE_RECOVERING_COMMIT,
                    AFTER_RECOVERING_COMMIT -> verifyRecovering(checkpoint);
            case AFTER_RECOVERY_DEBIT_STATE_WRITE,
                    BEFORE_RECOVERY_DEBIT_COMMIT,
                    AFTER_RECOVERY_DEBIT_COMMIT -> verifyRecoveryDebit(checkpoint);
            case AFTER_RECOVERY_ABORT_STATE_WRITE,
                    BEFORE_RECOVERY_ABORT_COMMIT,
                    AFTER_RECOVERY_ABORT_COMMIT -> verifyRecoveryAbort(checkpoint);
            case AFTER_OPERATION_CLAIM,
                    AFTER_DELIVERY_PROGRESS,
                    AFTER_MATERIAL_STOCK_CREDIT,
                    AFTER_POTION_STOCK_CREDIT,
                    AFTER_PLAYER_PROGRESS_WRITE,
                    AFTER_ASSIGNMENTS_TURNED_IN,
                    AFTER_STREAK_WRITE,
                    AFTER_OPERATION_RESULT_WRITE,
                    AFTER_COMMITTED_STATE_WRITE,
                    BEFORE_FINALIZE_COMMIT,
                    AFTER_FINALIZE_COMMIT -> verifyFinalization(checkpoint);
            case AFTER_SETTLED_STATE_WRITE,
                    BEFORE_SETTLE_COMMIT,
                    AFTER_SETTLE_COMMIT -> verifySettlement(checkpoint);
            case AFTER_CANCEL_STATE_WRITE,
                    BEFORE_CANCEL_COMMIT,
                    AFTER_CANCEL_COMMIT -> verifyCancellation(checkpoint);
            case BEFORE_DIRECT_COMMIT,
                    AFTER_DIRECT_COMMIT -> verifyDirectTurnIn(checkpoint);
        }
    }

    private void verifyPrepare(GuildRepository.AssignmentTurnInCheckpoint checkpoint) {
        Fixture fixture = mixedDeliveryFixture();
        inject(checkpoint);

        expectFault(() -> repository.prepareAssignmentTurnInReceipt(
                fixture.mutation(), NOW));

        boolean committed = checkpoint
                == GuildRepository.AssignmentTurnInCheckpoint.AFTER_PREPARE_COMMIT;
        if (committed) {
            clearFaultAndReopen();
            assertReceiptState(fixture, AssignmentTurnInReceipt.State.PREPARED);
        } else {
            assertThat(repository.assignmentTurnInReceipt(fixture.operationId())).isNull();
            assertThat(repository.unsettledAssignmentTurnInReceipts(fixture.playerId())).isEmpty();
            clearFault();
        }

        AssignmentTurnInReceiptPrepareResult retry =
                repository.prepareAssignmentTurnInReceipt(fixture.mutation(), NOW);

        assertThat(retry.outcome()).isEqualTo(committed
                ? AssignmentTurnInReceiptPrepareResult.Outcome.REPLAYED
                : AssignmentTurnInReceiptPrepareResult.Outcome.PREPARED);
        assertThat(retry.receipt().mutation()).isEqualTo(fixture.mutation());
        assertReceiptState(fixture, AssignmentTurnInReceipt.State.PREPARED);
        assertBaseline(fixture);
    }

    private void verifyApplying(GuildRepository.AssignmentTurnInCheckpoint checkpoint) {
        Fixture fixture = preparedFixture();
        Instant applyingAt = NOW.plusSeconds(1);
        inject(checkpoint);

        expectFault(() -> repository.markAssignmentTurnInReceiptApplying(
                fixture.operationId(), applyingAt));

        boolean committed = checkpoint
                == GuildRepository.AssignmentTurnInCheckpoint.AFTER_APPLYING_COMMIT;
        clearForDurabilityCheck(committed);
        AssignmentTurnInReceipt afterFault = repository.assignmentTurnInReceipt(
                fixture.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? AssignmentTurnInReceipt.State.APPLYING
                : AssignmentTurnInReceipt.State.PREPARED);
        assertThat(afterFault.applyingAt()).isEqualTo(committed ? applyingAt : null);

        AssignmentTurnInReceipt replay = repository.markAssignmentTurnInReceiptApplying(
                fixture.operationId(), applyingAt);
        assertThat(replay.state()).isEqualTo(AssignmentTurnInReceipt.State.APPLYING);
        assertThat(replay.applyingAt()).isEqualTo(applyingAt);
        assertReceiptState(fixture, AssignmentTurnInReceipt.State.APPLYING);
        assertBaseline(fixture);
    }

    private void verifyDebit(GuildRepository.AssignmentTurnInCheckpoint checkpoint) {
        Fixture fixture = applyingFixture();
        Instant debitedAt = NOW.plusSeconds(2);
        inject(checkpoint);

        expectFault(() -> repository.markAssignmentTurnInReceiptDebited(
                fixture.operationId(), debitedAt));

        boolean committed = checkpoint
                == GuildRepository.AssignmentTurnInCheckpoint.AFTER_DEBIT_COMMIT;
        clearForDurabilityCheck(committed);
        AssignmentTurnInReceipt afterFault = repository.assignmentTurnInReceipt(
                fixture.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? AssignmentTurnInReceipt.State.DEBITED
                : AssignmentTurnInReceipt.State.APPLYING);
        assertThat(afterFault.debitedAt()).isEqualTo(committed ? debitedAt : null);

        AssignmentTurnInReceipt replay = repository.markAssignmentTurnInReceiptDebited(
                fixture.operationId(), debitedAt);
        assertThat(replay.state()).isEqualTo(AssignmentTurnInReceipt.State.DEBITED);
        assertThat(replay.debitedAt()).isEqualTo(debitedAt);
        assertReceiptState(fixture, AssignmentTurnInReceipt.State.DEBITED);
        assertBaseline(fixture);
    }

    private void verifyRecovering(GuildRepository.AssignmentTurnInCheckpoint checkpoint) {
        Fixture fixture = debitedFixture();
        Instant recoveringAt = NOW.plusSeconds(3);
        inject(checkpoint);

        expectFault(() -> repository.markAssignmentTurnInReceiptRecovering(
                fixture.operationId(), recoveringAt));

        boolean committed = checkpoint
                == GuildRepository.AssignmentTurnInCheckpoint.AFTER_RECOVERING_COMMIT;
        clearForDurabilityCheck(committed);
        AssignmentTurnInReceipt afterFault = repository.assignmentTurnInReceipt(
                fixture.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? AssignmentTurnInReceipt.State.RECOVERING
                : AssignmentTurnInReceipt.State.DEBITED);
        assertThat(afterFault.recoveringAt()).isEqualTo(committed ? recoveringAt : null);

        AssignmentTurnInReceipt replay = repository.markAssignmentTurnInReceiptRecovering(
                fixture.operationId(), recoveringAt);
        assertThat(replay.state()).isEqualTo(AssignmentTurnInReceipt.State.RECOVERING);
        assertThat(replay.recoveringAt()).isEqualTo(recoveringAt);
        assertReceiptState(fixture, AssignmentTurnInReceipt.State.RECOVERING);
        assertBaseline(fixture);
    }

    private void verifyRecoveryDebit(GuildRepository.AssignmentTurnInCheckpoint checkpoint) {
        Fixture fixture = recoveringFixture();
        Instant recoveredDebitAt = NOW.plusSeconds(4);
        inject(checkpoint);

        expectFault(() -> repository.completeAssignmentTurnInRecoveryDebit(
                fixture.operationId(), recoveredDebitAt));

        boolean committed = checkpoint
                == GuildRepository.AssignmentTurnInCheckpoint.AFTER_RECOVERY_DEBIT_COMMIT;
        clearForDurabilityCheck(committed);
        AssignmentTurnInReceipt afterFault = repository.assignmentTurnInReceipt(
                fixture.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? AssignmentTurnInReceipt.State.DEBITED
                : AssignmentTurnInReceipt.State.RECOVERING);
        assertThat(afterFault.debitedAt()).isEqualTo(committed
                ? recoveredDebitAt
                : NOW.plusSeconds(2));

        AssignmentTurnInReceipt replay = repository.completeAssignmentTurnInRecoveryDebit(
                fixture.operationId(), recoveredDebitAt);
        assertThat(replay.state()).isEqualTo(AssignmentTurnInReceipt.State.DEBITED);
        assertThat(replay.debitedAt()).isEqualTo(recoveredDebitAt);
        assertThat(replay.recoveringAt()).isNull();
        assertReceiptState(fixture, AssignmentTurnInReceipt.State.DEBITED);
        assertBaseline(fixture);
    }

    private void verifyRecoveryAbort(GuildRepository.AssignmentTurnInCheckpoint checkpoint) {
        Fixture fixture = recoveringFixture();
        inject(checkpoint);

        expectFault(() -> repository.abortAssignmentTurnInRecoveryDebit(
                fixture.operationId()));

        boolean committed = checkpoint
                == GuildRepository.AssignmentTurnInCheckpoint.AFTER_RECOVERY_ABORT_COMMIT;
        clearForDurabilityCheck(committed);
        AssignmentTurnInReceipt afterFault = repository.assignmentTurnInReceipt(
                fixture.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? AssignmentTurnInReceipt.State.DEBITED
                : AssignmentTurnInReceipt.State.RECOVERING);

        AssignmentTurnInReceipt replay = repository.abortAssignmentTurnInRecoveryDebit(
                fixture.operationId());
        assertThat(replay.state()).isEqualTo(AssignmentTurnInReceipt.State.DEBITED);
        assertThat(replay.debitedAt()).isEqualTo(NOW.plusSeconds(2));
        assertThat(replay.recoveringAt()).isNull();
        assertReceiptState(fixture, AssignmentTurnInReceipt.State.DEBITED);
        assertBaseline(fixture);
    }

    private void verifyFinalization(GuildRepository.AssignmentTurnInCheckpoint checkpoint) {
        Fixture fixture = debitedFixture();
        Instant committedAt = NOW.plusSeconds(3);
        inject(checkpoint);

        expectFault(() -> repository.finalizeAssignmentTurnInReceipt(
                fixture.operationId(), committedAt));

        boolean committed = checkpoint
                == GuildRepository.AssignmentTurnInCheckpoint.AFTER_FINALIZE_COMMIT;
        if (committed) {
            clearFaultAndReopen();
            assertReceiptState(fixture, AssignmentTurnInReceipt.State.COMMITTED);
        } else {
            assertReceiptState(fixture, AssignmentTurnInReceipt.State.DEBITED);
            assertBaseline(fixture);
            clearFault();
        }

        AssignmentTurnInReceiptFinalizationResult retry =
                repository.finalizeAssignmentTurnInReceipt(
                        fixture.operationId(), committedAt);
        assertThat(retry.outcome()).isEqualTo(committed
                ? AssignmentTurnInReceiptFinalizationResult.Outcome.REPLAYED
                : AssignmentTurnInReceiptFinalizationResult.Outcome.COMMITTED);
        assertThat(retry.receipt().state()).isEqualTo(AssignmentTurnInReceipt.State.COMMITTED);
        assertCommittedOnce(fixture, retry.turnInResult());

        AssignmentTurnInReceiptFinalizationResult secondReplay =
                repository.finalizeAssignmentTurnInReceipt(
                        fixture.operationId(), committedAt.plusSeconds(1));
        assertThat(secondReplay.outcome())
                .isEqualTo(AssignmentTurnInReceiptFinalizationResult.Outcome.REPLAYED);
        assertSameHistoricalResult(secondReplay.turnInResult(), retry.turnInResult());
        assertCommittedOnce(fixture, secondReplay.turnInResult());
    }

    private void verifySettlement(GuildRepository.AssignmentTurnInCheckpoint checkpoint) {
        Fixture fixture = committedFixture();
        int xpBefore = repository.findPlayer(fixture.playerId()).xp();
        Instant settledAt = NOW.plusSeconds(4);
        inject(checkpoint);

        expectFault(() -> repository.settleAssignmentTurnInReceipt(
                fixture.operationId(), settledAt));

        boolean committed = checkpoint
                == GuildRepository.AssignmentTurnInCheckpoint.AFTER_SETTLE_COMMIT;
        clearForDurabilityCheck(committed);
        AssignmentTurnInReceipt afterFault = repository.assignmentTurnInReceipt(
                fixture.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? AssignmentTurnInReceipt.State.SETTLED
                : AssignmentTurnInReceipt.State.COMMITTED);
        assertThat(afterFault.settledAt()).isEqualTo(committed ? settledAt : null);

        AssignmentTurnInReceipt replay = repository.settleAssignmentTurnInReceipt(
                fixture.operationId(), settledAt);
        assertThat(replay.state()).isEqualTo(AssignmentTurnInReceipt.State.SETTLED);
        assertThat(replay.settledAt()).isEqualTo(settledAt);
        assertThat(repository.unsettledAssignmentTurnInReceipts(fixture.playerId())).isEmpty();
        assertThat(repository.findPlayer(fixture.playerId()).xp()).isEqualTo(xpBefore);
        assertCommittedSideEffects(fixture);
    }

    private void verifyCancellation(GuildRepository.AssignmentTurnInCheckpoint checkpoint) {
        Fixture fixture = preparedFixture();
        Instant cancelledAt = NOW.plusSeconds(1);
        inject(checkpoint);

        expectFault(() -> repository.cancelAssignmentTurnInReceipt(
                fixture.operationId(), cancelledAt));

        boolean committed = checkpoint
                == GuildRepository.AssignmentTurnInCheckpoint.AFTER_CANCEL_COMMIT;
        clearForDurabilityCheck(committed);
        AssignmentTurnInReceipt afterFault = repository.assignmentTurnInReceipt(
                fixture.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? AssignmentTurnInReceipt.State.CANCELLED
                : AssignmentTurnInReceipt.State.PREPARED);
        assertThat(afterFault.cancelledAt()).isEqualTo(committed ? cancelledAt : null);

        AssignmentTurnInReceipt replay = repository.cancelAssignmentTurnInReceipt(
                fixture.operationId(), cancelledAt);
        assertThat(replay.state()).isEqualTo(AssignmentTurnInReceipt.State.CANCELLED);
        assertThat(replay.cancelledAt()).isEqualTo(cancelledAt);
        assertThat(repository.unsettledAssignmentTurnInReceipts(fixture.playerId())).isEmpty();
        assertBaseline(fixture);
    }

    private void verifyDirectTurnIn(GuildRepository.AssignmentTurnInCheckpoint checkpoint) {
        Fixture fixture = directFixture();
        inject(checkpoint);

        expectFault(() -> repository.mutateAssignmentTurnIn(fixture.mutation()));

        boolean committed = checkpoint
                == GuildRepository.AssignmentTurnInCheckpoint.AFTER_DIRECT_COMMIT;
        if (committed) {
            clearFaultAndReopen();
        } else {
            assertDirectBaseline(fixture);
            clearFault();
        }

        AssignmentTurnInResult retry = repository.mutateAssignmentTurnIn(fixture.mutation());
        assertThat(retry.outcome()).isEqualTo(committed
                ? AssignmentTurnInResult.Outcome.REPLAYED
                : AssignmentTurnInResult.Outcome.APPLIED);
        assertDirectCommittedOnce(fixture, retry);

        AssignmentTurnInResult secondReplay =
                repository.mutateAssignmentTurnIn(fixture.mutation());
        assertThat(secondReplay.outcome()).isEqualTo(AssignmentTurnInResult.Outcome.REPLAYED);
        assertSameHistoricalResult(secondReplay, retry);
        assertDirectCommittedOnce(fixture, secondReplay);
    }

    private Fixture preparedFixture() {
        Fixture fixture = mixedDeliveryFixture();
        assertThat(repository.prepareAssignmentTurnInReceipt(
                fixture.mutation(), NOW).outcome())
                .isEqualTo(AssignmentTurnInReceiptPrepareResult.Outcome.PREPARED);
        return fixture;
    }

    private Fixture applyingFixture() {
        Fixture fixture = preparedFixture();
        repository.markAssignmentTurnInReceiptApplying(
                fixture.operationId(), NOW.plusSeconds(1));
        return fixture;
    }

    private Fixture debitedFixture() {
        Fixture fixture = applyingFixture();
        repository.markAssignmentTurnInReceiptDebited(
                fixture.operationId(), NOW.plusSeconds(2));
        return fixture;
    }

    private Fixture recoveringFixture() {
        Fixture fixture = debitedFixture();
        repository.markAssignmentTurnInReceiptRecovering(
                fixture.operationId(), NOW.plusSeconds(3));
        return fixture;
    }

    private Fixture committedFixture() {
        Fixture fixture = debitedFixture();
        AssignmentTurnInReceiptFinalizationResult result =
                repository.finalizeAssignmentTurnInReceipt(
                        fixture.operationId(), NOW.plusSeconds(3));
        assertThat(result.outcome())
                .isEqualTo(AssignmentTurnInReceiptFinalizationResult.Outcome.COMMITTED);
        return fixture;
    }

    private Fixture mixedDeliveryFixture() {
        UUID playerId = joinedPlayer();
        ActiveAssignment assignment = issue(playerId, mixedTask(), 0);
        AssignmentItemAmount stone =
                new AssignmentItemAmount(Material.STONE, null, 2);
        AssignmentItemAmount potion =
                new AssignmentItemAmount(Material.SPLASH_POTION, PotionType.HEALING, 1);
        AssignmentTurnInMutation mutation = mutation(
                UUID.randomUUID(),
                playerId,
                assignment,
                List.of(new AssignmentTurnInMutation.DeliveryProgress(
                        assignment.id(), 0, 3, List.of(stone, potion))),
                List.of(stone, potion),
                NOW
        );
        return new Fixture(playerId, assignment, mutation);
    }

    private Fixture directFixture() {
        UUID playerId = joinedPlayer();
        ActiveAssignment assignment = issue(playerId, mixedTask(), 3);
        AssignmentTurnInMutation mutation = mutation(
                UUID.randomUUID(),
                playerId,
                assignment,
                List.of(),
                List.of(),
                NOW
        );
        return new Fixture(playerId, assignment, mutation);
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

    private AssignmentTurnInMutation mutation(
            UUID operationId,
            UUID playerId,
            ActiveAssignment assignment,
            List<AssignmentTurnInMutation.DeliveryProgress> deliveryProgress,
            List<AssignmentItemAmount> stockCredit,
            Instant occurredAt
    ) {
        return new AssignmentTurnInMutation(
                operationId,
                playerId,
                "miner",
                occurredAt,
                LocalDate.of(2026, 7, 14),
                List.of(new AssignmentTurnInMutation.AssignmentExpectation(assignment)),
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

    private TaskDefinition mixedTask() {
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

    private void assertReceiptState(
            Fixture fixture,
            AssignmentTurnInReceipt.State state
    ) {
        AssignmentTurnInReceipt receipt = repository.assignmentTurnInReceipt(
                fixture.operationId());
        assertThat(receipt.state()).isEqualTo(state);
        assertThat(receipt.mutation()).isEqualTo(fixture.mutation());
        if (state == AssignmentTurnInReceipt.State.CANCELLED
                || state == AssignmentTurnInReceipt.State.SETTLED) {
            assertThat(repository.unsettledAssignmentTurnInReceipts(fixture.playerId()))
                    .isEmpty();
        } else {
            assertThat(repository.unsettledAssignmentTurnInReceipts(fixture.playerId()))
                    .extracting(AssignmentTurnInReceipt::operationId)
                    .containsExactly(fixture.operationId());
        }
    }

    private void assertBaseline(Fixture fixture) {
        assertThat(repository.findPlayer(fixture.playerId()).xp()).isZero();
        assertThat(repository.assignments(fixture.playerId())).singleElement().satisfies(stored -> {
            assertThat(stored.progress()).isZero();
            assertThat(stored.turnedIn()).isFalse();
        });
        assertThat(repository.guildStock("miner")).isEmpty();
        assertThat(repository.guildPotionStock("miner")).isEmpty();
        assertThat(repository.assignmentStreak(
                fixture.playerId(), "miner", NOW).streakDays()).isZero();
    }

    private void assertCommittedOnce(
            Fixture fixture,
            AssignmentTurnInResult result
    ) {
        assertThat(result.committed()).isTrue();
        assertThat(result.turnedInAssignmentIds())
                .containsExactly(fixture.assignment().id());
        assertThat(repository.findPlayer(fixture.playerId()).xp())
                .isEqualTo(result.playerState().xp())
                .isEqualTo(result.totalXp());
        assertCommittedSideEffects(fixture);
        assertReceiptState(fixture, AssignmentTurnInReceipt.State.COMMITTED);
    }

    private void assertCommittedSideEffects(Fixture fixture) {
        assertThat(repository.assignments(fixture.playerId())).singleElement().satisfies(stored -> {
            assertThat(stored.progress()).isEqualTo(3);
            assertThat(stored.turnedIn()).isTrue();
        });
        assertThat(repository.guildStock("miner"))
                .containsExactly(Map.entry(Material.STONE, 2));
        assertThat(repository.guildPotionStock("miner"))
                .containsExactly(new PotionStockEntry(
                        Material.SPLASH_POTION, PotionType.HEALING, 1));
        assertThat(repository.assignmentStreak(
                fixture.playerId(), "miner", NOW).streakDays()).isEqualTo(1);
    }

    private void assertDirectBaseline(Fixture fixture) {
        assertThat(repository.findPlayer(fixture.playerId()).xp()).isZero();
        assertThat(repository.assignments(fixture.playerId())).singleElement().satisfies(stored -> {
            assertThat(stored.progress()).isEqualTo(3);
            assertThat(stored.turnedIn()).isFalse();
        });
        assertThat(repository.assignmentStreak(
                fixture.playerId(), "miner", NOW).streakDays()).isZero();
    }

    private void assertDirectCommittedOnce(
            Fixture fixture,
            AssignmentTurnInResult result
    ) {
        assertThat(result.committed()).isTrue();
        assertThat(result.turnedInAssignmentIds())
                .containsExactly(fixture.assignment().id());
        assertThat(repository.findPlayer(fixture.playerId()).xp())
                .isEqualTo(result.playerState().xp())
                .isEqualTo(result.totalXp());
        assertThat(repository.assignments(fixture.playerId())).singleElement().satisfies(stored -> {
            assertThat(stored.progress()).isEqualTo(3);
            assertThat(stored.turnedIn()).isTrue();
        });
        assertThat(repository.assignmentStreak(
                fixture.playerId(), "miner", NOW).streakDays()).isEqualTo(1);
    }

    private void assertSameHistoricalResult(
            AssignmentTurnInResult actual,
            AssignmentTurnInResult expected
    ) {
        assertThat(actual)
                .usingRecursiveComparison()
                .ignoringFields("outcome")
                .isEqualTo(expected);
    }

    private void inject(GuildRepository.AssignmentTurnInCheckpoint checkpoint) {
        repository.setAssignmentTurnInFaultInjector(observed -> {
            if (observed == checkpoint) {
                throw new SQLException("injected " + checkpoint);
            }
        });
    }

    private void clearFault() {
        repository.setAssignmentTurnInFaultInjector(null);
    }

    private void clearForDurabilityCheck(boolean committed) {
        if (committed) {
            clearFaultAndReopen();
        } else {
            clearFault();
        }
    }

    private void clearFaultAndReopen() {
        clearFault();
        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);
    }

    private void expectFault(Runnable operation) {
        assertThatThrownBy(operation::run)
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("Could not");
    }

    private record Fixture(
            UUID playerId,
            ActiveAssignment assignment,
            AssignmentTurnInMutation mutation
    ) {
        private UUID operationId() {
            return mutation.operationId();
        }
    }
}
