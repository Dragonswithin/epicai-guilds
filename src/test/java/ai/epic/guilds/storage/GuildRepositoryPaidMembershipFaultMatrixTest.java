package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import java.io.File;
import java.sql.SQLException;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.bukkit.Material;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Proves every paid-membership receipt checkpoint on both sides of its commit.
 * Pre-commit faults must roll back completely; post-commit lost acknowledgements
 * must survive repository reopen and replay one durable transition or result.
 */
class GuildRepositoryPaidMembershipFaultMatrixTest {
    private static final Instant NOW = Instant.parse("2026-07-14T08:00:00Z");
    private static final Instant APPLYING_AT = NOW.plusSeconds(1);
    private static final Instant DEBITED_AT = NOW.plusSeconds(2);
    private static final Instant COMMITTED_AT = NOW.plusSeconds(3);
    private static final Instant RECOVERING_AT = NOW.plusSeconds(4);
    private static final Instant TRANSITION_AT = NOW.plusSeconds(5);
    private static final Instant RETRY_AT = NOW.plusSeconds(10);

    private static final Set<GuildRepository.PaidMembershipReceiptCheckpoint> PREPARE_CHECKPOINTS =
            Set.copyOf(EnumSet.of(
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_PREPARE_HEADER,
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_PREPARE_PAYLOAD,
                    GuildRepository.PaidMembershipReceiptCheckpoint.BEFORE_PREPARE_COMMIT,
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_PREPARE_COMMIT
            ));
    private static final Set<GuildRepository.PaidMembershipReceiptCheckpoint> APPLYING_CHECKPOINTS =
            Set.copyOf(EnumSet.of(
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_APPLYING_STATE_WRITE,
                    GuildRepository.PaidMembershipReceiptCheckpoint.BEFORE_APPLYING_COMMIT,
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_APPLYING_COMMIT
            ));
    private static final Set<GuildRepository.PaidMembershipReceiptCheckpoint> DEBIT_CHECKPOINTS =
            Set.copyOf(EnumSet.of(
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_DEBIT_STATE_WRITE,
                    GuildRepository.PaidMembershipReceiptCheckpoint.BEFORE_DEBIT_COMMIT,
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_DEBIT_COMMIT
            ));
    private static final Set<GuildRepository.PaidMembershipReceiptCheckpoint> RECOVERING_CHECKPOINTS =
            Set.copyOf(EnumSet.of(
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERING_STATE_WRITE,
                    GuildRepository.PaidMembershipReceiptCheckpoint.BEFORE_RECOVERING_COMMIT,
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERING_COMMIT
            ));
    private static final Set<GuildRepository.PaidMembershipReceiptCheckpoint> RECOVERY_DEBIT_CHECKPOINTS =
            Set.copyOf(EnumSet.of(
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERY_DEBIT_STATE_WRITE,
                    GuildRepository.PaidMembershipReceiptCheckpoint.BEFORE_RECOVERY_DEBIT_COMMIT,
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERY_DEBIT_COMMIT
            ));
    private static final Set<GuildRepository.PaidMembershipReceiptCheckpoint> RECOVERY_ABORT_CHECKPOINTS =
            Set.copyOf(EnumSet.of(
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERY_ABORT_STATE_WRITE,
                    GuildRepository.PaidMembershipReceiptCheckpoint.BEFORE_RECOVERY_ABORT_COMMIT,
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERY_ABORT_COMMIT
            ));
    private static final Set<GuildRepository.PaidMembershipReceiptCheckpoint> FINALIZE_CHECKPOINTS =
            Set.copyOf(EnumSet.of(
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_MEMBERSHIP_MUTATION,
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_COMMITTED_STATE_WRITE,
                    GuildRepository.PaidMembershipReceiptCheckpoint.BEFORE_FINALIZE_COMMIT,
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_FINALIZE_COMMIT
            ));
    private static final Set<GuildRepository.PaidMembershipReceiptCheckpoint> SETTLE_CHECKPOINTS =
            Set.copyOf(EnumSet.of(
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_SETTLED_STATE_WRITE,
                    GuildRepository.PaidMembershipReceiptCheckpoint.BEFORE_SETTLE_COMMIT,
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_SETTLE_COMMIT
            ));
    private static final Set<GuildRepository.PaidMembershipReceiptCheckpoint> CANCEL_CHECKPOINTS =
            Set.copyOf(EnumSet.of(
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_CANCEL_STATE_WRITE,
                    GuildRepository.PaidMembershipReceiptCheckpoint.BEFORE_CANCEL_COMMIT,
                    GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_CANCEL_COMMIT
            ));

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
    void checkpointGroupsCoverEveryValueExactlyOnce() {
        List<GuildRepository.PaidMembershipReceiptCheckpoint> covered = Stream.of(
                        PREPARE_CHECKPOINTS,
                        APPLYING_CHECKPOINTS,
                        DEBIT_CHECKPOINTS,
                        RECOVERING_CHECKPOINTS,
                        RECOVERY_DEBIT_CHECKPOINTS,
                        RECOVERY_ABORT_CHECKPOINTS,
                        FINALIZE_CHECKPOINTS,
                        SETTLE_CHECKPOINTS,
                        CANCEL_CHECKPOINTS
                )
                .flatMap(Set::stream)
                .toList();

        assertThat(covered).doesNotHaveDuplicates();
        assertThat(covered).containsExactlyInAnyOrder(
                GuildRepository.PaidMembershipReceiptCheckpoint.values());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("prepareCheckpoints")
    void prepareFaultsRollbackOrReplayOneDurableReceipt(
            GuildRepository.PaidMembershipReceiptCheckpoint checkpoint
    ) {
        MembershipMutation mutation = joinMutation();
        List<ItemAmount> debit = paidDebit();
        inject(checkpoint);

        assertThatThrownBy(() -> repository.preparePaidMembershipReceipt(mutation, debit, NOW))
                .isInstanceOf(StorageException.class);

        boolean committed = checkpoint
                == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_PREPARE_COMMIT;
        reopenRepository();
        PaidMembershipReceipt afterFault = repository.paidMembershipReceipt(mutation.operationId());
        if (committed) {
            assertThat(afterFault.state()).isEqualTo(PaidMembershipReceipt.State.PREPARED);
            assertThat(afterFault.preparedAt()).isEqualTo(NOW);
            assertThat(afterFault.mutation()).isEqualTo(mutation);
            assertThat(afterFault.debit()).containsExactlyElementsOf(debit);
        } else {
            assertThat(afterFault).isNull();
            assertThat(repository.unsettledPaidMembershipReceipt(mutation.playerUuid())).isNull();
        }

        PaidMembershipReceiptPrepareResult replay = repository.preparePaidMembershipReceipt(
                mutation, debit, RETRY_AT);

        assertThat(replay.outcome()).isEqualTo(committed
                ? PaidMembershipReceiptPrepareResult.Outcome.REPLAYED
                : PaidMembershipReceiptPrepareResult.Outcome.PREPARED);
        assertThat(replay.receipt().preparedAt()).isEqualTo(committed ? NOW : RETRY_AT);
        assertThat(replay.receipt().mutation()).isEqualTo(mutation);
        assertThat(replay.receipt().debit()).containsExactlyElementsOf(debit);
        reopenRepository();
        assertThat(repository.paidMembershipReceipt(mutation.operationId()))
                .isEqualTo(replay.receipt());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("applyingCheckpoints")
    void applyingFaultsRollbackOrReplayOneDurableTransition(
            GuildRepository.PaidMembershipReceiptCheckpoint checkpoint
    ) {
        MembershipMutation mutation = preparedMutation();
        inject(checkpoint);

        assertThatThrownBy(() -> repository.markPaidMembershipReceiptApplying(
                mutation.operationId(), APPLYING_AT)).isInstanceOf(StorageException.class);

        boolean committed = checkpoint
                == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_APPLYING_COMMIT;
        reopenRepository();
        PaidMembershipReceipt afterFault = repository.paidMembershipReceipt(mutation.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? PaidMembershipReceipt.State.APPLYING
                : PaidMembershipReceipt.State.PREPARED);
        assertThat(afterFault.applyingAt()).isEqualTo(committed ? APPLYING_AT : null);

        PaidMembershipReceipt replay = repository.markPaidMembershipReceiptApplying(
                mutation.operationId(), RETRY_AT);

        assertThat(replay.state()).isEqualTo(PaidMembershipReceipt.State.APPLYING);
        assertThat(replay.applyingAt()).isEqualTo(committed ? APPLYING_AT : RETRY_AT);
        reopenRepository();
        assertThat(repository.paidMembershipReceipt(mutation.operationId())).isEqualTo(replay);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("debitCheckpoints")
    void debitFaultsRollbackOrReplayOneDurableTransition(
            GuildRepository.PaidMembershipReceiptCheckpoint checkpoint
    ) {
        MembershipMutation mutation = applyingMutation();
        inject(checkpoint);

        assertThatThrownBy(() -> repository.markPaidMembershipReceiptDebited(
                mutation.operationId(), DEBITED_AT)).isInstanceOf(StorageException.class);

        boolean committed = checkpoint
                == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_DEBIT_COMMIT;
        reopenRepository();
        PaidMembershipReceipt afterFault = repository.paidMembershipReceipt(mutation.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? PaidMembershipReceipt.State.DEBITED
                : PaidMembershipReceipt.State.APPLYING);
        assertThat(afterFault.debitedAt()).isEqualTo(committed ? DEBITED_AT : null);

        PaidMembershipReceipt replay = repository.markPaidMembershipReceiptDebited(
                mutation.operationId(), RETRY_AT);

        assertThat(replay.state()).isEqualTo(PaidMembershipReceipt.State.DEBITED);
        assertThat(replay.debitedAt()).isEqualTo(committed ? DEBITED_AT : RETRY_AT);
        reopenRepository();
        assertThat(repository.paidMembershipReceipt(mutation.operationId())).isEqualTo(replay);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("recoveringCheckpoints")
    void recoveringFaultsRollbackOrReplayOneDurableTransition(
            GuildRepository.PaidMembershipReceiptCheckpoint checkpoint
    ) {
        MembershipMutation mutation = debitedMutation();
        inject(checkpoint);

        assertThatThrownBy(() -> repository.markPaidMembershipReceiptRecovering(
                mutation.operationId(), RECOVERING_AT)).isInstanceOf(StorageException.class);

        boolean committed = checkpoint
                == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERING_COMMIT;
        reopenRepository();
        PaidMembershipReceipt afterFault = repository.paidMembershipReceipt(mutation.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? PaidMembershipReceipt.State.RECOVERING
                : PaidMembershipReceipt.State.DEBITED);
        assertThat(afterFault.recoveringAt()).isEqualTo(committed ? RECOVERING_AT : null);

        PaidMembershipReceipt replay = repository.markPaidMembershipReceiptRecovering(
                mutation.operationId(), RETRY_AT);

        assertThat(replay.state()).isEqualTo(PaidMembershipReceipt.State.RECOVERING);
        assertThat(replay.recoveringAt()).isEqualTo(committed ? RECOVERING_AT : RETRY_AT);
        reopenRepository();
        assertThat(repository.paidMembershipReceipt(mutation.operationId())).isEqualTo(replay);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("recoveryDebitCheckpoints")
    void recoveryDebitFaultsRollbackOrReplayOneDurableTransition(
            GuildRepository.PaidMembershipReceiptCheckpoint checkpoint
    ) {
        MembershipMutation mutation = recoveringMutation();
        inject(checkpoint);

        assertThatThrownBy(() -> repository.completePaidMembershipRecoveryDebit(
                mutation.operationId(), TRANSITION_AT)).isInstanceOf(StorageException.class);

        boolean committed = checkpoint
                == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERY_DEBIT_COMMIT;
        reopenRepository();
        PaidMembershipReceipt afterFault = repository.paidMembershipReceipt(mutation.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? PaidMembershipReceipt.State.DEBITED
                : PaidMembershipReceipt.State.RECOVERING);
        assertThat(afterFault.debitedAt()).isEqualTo(committed ? TRANSITION_AT : DEBITED_AT);
        assertThat(afterFault.recoveringAt()).isEqualTo(committed ? null : RECOVERING_AT);

        PaidMembershipReceipt replay = repository.completePaidMembershipRecoveryDebit(
                mutation.operationId(), RETRY_AT);

        assertThat(replay.state()).isEqualTo(PaidMembershipReceipt.State.DEBITED);
        assertThat(replay.debitedAt()).isEqualTo(committed ? TRANSITION_AT : RETRY_AT);
        assertThat(replay.recoveringAt()).isNull();
        reopenRepository();
        assertThat(repository.paidMembershipReceipt(mutation.operationId())).isEqualTo(replay);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("recoveryAbortCheckpoints")
    void recoveryAbortFaultsRollbackOrReplayOneDurableTransition(
            GuildRepository.PaidMembershipReceiptCheckpoint checkpoint
    ) {
        MembershipMutation mutation = recoveringMutation();
        inject(checkpoint);

        assertThatThrownBy(() -> repository.abortPaidMembershipRecoveryDebit(
                mutation.operationId())).isInstanceOf(StorageException.class);

        boolean committed = checkpoint
                == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERY_ABORT_COMMIT;
        reopenRepository();
        PaidMembershipReceipt afterFault = repository.paidMembershipReceipt(mutation.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? PaidMembershipReceipt.State.DEBITED
                : PaidMembershipReceipt.State.RECOVERING);
        assertThat(afterFault.debitedAt()).isEqualTo(DEBITED_AT);
        assertThat(afterFault.recoveringAt()).isEqualTo(committed ? null : RECOVERING_AT);

        PaidMembershipReceipt replay = repository.abortPaidMembershipRecoveryDebit(
                mutation.operationId());

        assertThat(replay.state()).isEqualTo(PaidMembershipReceipt.State.DEBITED);
        assertThat(replay.debitedAt()).isEqualTo(DEBITED_AT);
        assertThat(replay.recoveringAt()).isNull();
        reopenRepository();
        assertThat(repository.paidMembershipReceipt(mutation.operationId())).isEqualTo(replay);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("finalizeCheckpoints")
    void finalizationFaultsRollbackOrReplayOneMembershipResult(
            GuildRepository.PaidMembershipReceiptCheckpoint checkpoint
    ) {
        MembershipMutation mutation = debitedMutation();
        inject(checkpoint);

        assertThatThrownBy(() -> repository.finalizePaidMembershipReceipt(
                mutation.operationId(), COMMITTED_AT)).isInstanceOf(StorageException.class);

        boolean committed = checkpoint
                == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_FINALIZE_COMMIT;
        reopenRepository();
        PaidMembershipReceipt afterFault = repository.paidMembershipReceipt(mutation.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? PaidMembershipReceipt.State.COMMITTED
                : PaidMembershipReceipt.State.DEBITED);
        assertThat(afterFault.committedAt()).isEqualTo(committed ? COMMITTED_AT : null);
        if (committed) {
            assertOneMembershipOutcome(mutation);
        } else {
            assertNoMembershipSideEffects(mutation);
        }

        PaidMembershipReceiptFinalizationResult replay = repository.finalizePaidMembershipReceipt(
                mutation.operationId(), RETRY_AT);

        assertThat(replay.outcome()).isEqualTo(committed
                ? PaidMembershipReceiptFinalizationResult.Outcome.REPLAYED
                : PaidMembershipReceiptFinalizationResult.Outcome.COMMITTED);
        assertThat(replay.membershipResult().outcome()).isEqualTo(committed
                ? MembershipMutationResult.Outcome.REPLAYED
                : MembershipMutationResult.Outcome.APPLIED);
        assertThat(replay.receipt().state()).isEqualTo(PaidMembershipReceipt.State.COMMITTED);
        assertThat(replay.receipt().committedAt()).isEqualTo(committed ? COMMITTED_AT : RETRY_AT);
        assertOneMembershipOutcome(mutation);
        reopenRepository();
        assertThat(repository.paidMembershipReceipt(mutation.operationId()))
                .isEqualTo(replay.receipt());
        assertOneMembershipOutcome(mutation);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("settleCheckpoints")
    void settlementFaultsRollbackOrReplayOneDurableTransition(
            GuildRepository.PaidMembershipReceiptCheckpoint checkpoint
    ) {
        MembershipMutation mutation = committedMutation();
        inject(checkpoint);

        assertThatThrownBy(() -> repository.settlePaidMembershipReceipt(
                mutation.operationId(), TRANSITION_AT)).isInstanceOf(StorageException.class);

        boolean committed = checkpoint
                == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_SETTLE_COMMIT;
        reopenRepository();
        PaidMembershipReceipt afterFault = repository.paidMembershipReceipt(mutation.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? PaidMembershipReceipt.State.SETTLED
                : PaidMembershipReceipt.State.COMMITTED);
        assertThat(afterFault.settledAt()).isEqualTo(committed ? TRANSITION_AT : null);
        assertOneMembershipOutcome(mutation);

        PaidMembershipReceipt replay = repository.settlePaidMembershipReceipt(
                mutation.operationId(), RETRY_AT);

        assertThat(replay.state()).isEqualTo(PaidMembershipReceipt.State.SETTLED);
        assertThat(replay.settledAt()).isEqualTo(committed ? TRANSITION_AT : RETRY_AT);
        assertOneMembershipOutcome(mutation);
        reopenRepository();
        assertThat(repository.paidMembershipReceipt(mutation.operationId())).isEqualTo(replay);
        assertOneMembershipOutcome(mutation);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cancelCheckpoints")
    void cancellationFaultsRollbackOrReplayOneDurableTransition(
            GuildRepository.PaidMembershipReceiptCheckpoint checkpoint
    ) {
        MembershipMutation mutation = preparedMutation();
        inject(checkpoint);

        assertThatThrownBy(() -> repository.cancelPaidMembershipReceipt(
                mutation.operationId(), TRANSITION_AT)).isInstanceOf(StorageException.class);

        boolean committed = checkpoint
                == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_CANCEL_COMMIT;
        reopenRepository();
        PaidMembershipReceipt afterFault = repository.paidMembershipReceipt(mutation.operationId());
        assertThat(afterFault.state()).isEqualTo(committed
                ? PaidMembershipReceipt.State.CANCELLED
                : PaidMembershipReceipt.State.PREPARED);
        assertThat(afterFault.cancelledAt()).isEqualTo(committed ? TRANSITION_AT : null);
        assertNoMembershipSideEffects(mutation);

        PaidMembershipReceipt replay = repository.cancelPaidMembershipReceipt(
                mutation.operationId(), RETRY_AT);

        assertThat(replay.state()).isEqualTo(PaidMembershipReceipt.State.CANCELLED);
        assertThat(replay.cancelledAt()).isEqualTo(committed ? TRANSITION_AT : RETRY_AT);
        assertNoMembershipSideEffects(mutation);
        reopenRepository();
        assertThat(repository.paidMembershipReceipt(mutation.operationId())).isEqualTo(replay);
        assertNoMembershipSideEffects(mutation);
    }

    private MembershipMutation preparedMutation() {
        MembershipMutation mutation = joinMutation();
        repository.preparePaidMembershipReceipt(mutation, paidDebit(), NOW);
        return mutation;
    }

    private MembershipMutation applyingMutation() {
        MembershipMutation mutation = preparedMutation();
        repository.markPaidMembershipReceiptApplying(mutation.operationId(), APPLYING_AT);
        return mutation;
    }

    private MembershipMutation debitedMutation() {
        MembershipMutation mutation = applyingMutation();
        repository.markPaidMembershipReceiptDebited(mutation.operationId(), DEBITED_AT);
        return mutation;
    }

    private MembershipMutation recoveringMutation() {
        MembershipMutation mutation = debitedMutation();
        repository.markPaidMembershipReceiptRecovering(mutation.operationId(), RECOVERING_AT);
        return mutation;
    }

    private MembershipMutation committedMutation() {
        MembershipMutation mutation = debitedMutation();
        PaidMembershipReceiptFinalizationResult result = repository.finalizePaidMembershipReceipt(
                mutation.operationId(), COMMITTED_AT);
        assertThat(result.outcome()).isEqualTo(PaidMembershipReceiptFinalizationResult.Outcome.COMMITTED);
        return mutation;
    }

    private MembershipMutation joinMutation() {
        return MembershipMutation.join(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Sam",
                "miner",
                List.of(new ItemAmount(Material.STONE, 4)),
                List.of(task()),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
    }

    private List<ItemAmount> paidDebit() {
        return List.of(
                new ItemAmount(Material.EMERALD, 5),
                new ItemAmount(Material.STONE, 4)
        );
    }

    private TaskDefinition task() {
        return new TaskDefinition(
                "stone",
                TaskType.BREAK_BLOCK,
                "Collect stone",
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

    private void assertNoMembershipSideEffects(MembershipMutation mutation) {
        assertThat(repository.findPlayer(mutation.playerUuid())).isNull();
        assertThat(repository.assignments(mutation.playerUuid())).isEmpty();
        assertThat(repository.guildStock(mutation.targetGuildId())).isEmpty();
    }

    private void assertOneMembershipOutcome(MembershipMutation mutation) {
        assertThat(repository.findPlayer(mutation.playerUuid())).satisfies(player ->
                assertThat(player.guildId()).isEqualTo(mutation.targetGuildId()));
        assertThat(repository.assignments(mutation.playerUuid()))
                .singleElement()
                .satisfies(assignment -> assertThat(assignment.taskId()).isEqualTo("stone"));
        assertThat(repository.guildStock(mutation.targetGuildId()))
                .containsEntry(Material.STONE, 4)
                .hasSize(1);
    }

    private void inject(GuildRepository.PaidMembershipReceiptCheckpoint checkpoint) {
        repository.setPaidMembershipReceiptFaultInjector(observed -> {
            if (observed == checkpoint) {
                throw new SQLException("injected " + checkpoint);
            }
        });
    }

    private void reopenRepository() {
        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);
    }

    private static Stream<GuildRepository.PaidMembershipReceiptCheckpoint> prepareCheckpoints() {
        return PREPARE_CHECKPOINTS.stream();
    }

    private static Stream<GuildRepository.PaidMembershipReceiptCheckpoint> applyingCheckpoints() {
        return APPLYING_CHECKPOINTS.stream();
    }

    private static Stream<GuildRepository.PaidMembershipReceiptCheckpoint> debitCheckpoints() {
        return DEBIT_CHECKPOINTS.stream();
    }

    private static Stream<GuildRepository.PaidMembershipReceiptCheckpoint> recoveringCheckpoints() {
        return RECOVERING_CHECKPOINTS.stream();
    }

    private static Stream<GuildRepository.PaidMembershipReceiptCheckpoint> recoveryDebitCheckpoints() {
        return RECOVERY_DEBIT_CHECKPOINTS.stream();
    }

    private static Stream<GuildRepository.PaidMembershipReceiptCheckpoint> recoveryAbortCheckpoints() {
        return RECOVERY_ABORT_CHECKPOINTS.stream();
    }

    private static Stream<GuildRepository.PaidMembershipReceiptCheckpoint> finalizeCheckpoints() {
        return FINALIZE_CHECKPOINTS.stream();
    }

    private static Stream<GuildRepository.PaidMembershipReceiptCheckpoint> settleCheckpoints() {
        return SETTLE_CHECKPOINTS.stream();
    }

    private static Stream<GuildRepository.PaidMembershipReceiptCheckpoint> cancelCheckpoints() {
        return CANCEL_CHECKPOINTS.stream();
    }
}
