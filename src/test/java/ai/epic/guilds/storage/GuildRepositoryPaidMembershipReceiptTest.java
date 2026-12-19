package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import ai.epic.guilds.service.PaidMembershipRecoveryPolicy;
import java.io.File;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Material;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuildRepositoryPaidMembershipReceiptTest {
    private static final Instant NOW = Instant.parse("2026-07-13T22:00:00Z");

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
    void prepareReplaysEquivalentPayloadAndRejectsSemanticConflict() {
        UUID operationId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        MembershipMutation mutation = joinMutation(
                operationId,
                playerId,
                "miner",
                List.of(new ItemAmount(Material.STONE, 2)),
                List.of(task("stone", Material.STONE))
        );
        List<ItemAmount> exactDebit = List.of(
                new ItemAmount(Material.EMERALD, 3),
                new ItemAmount(Material.STONE, 2),
                new ItemAmount(Material.EMERALD, 2)
        );

        PaidMembershipReceiptPrepareResult prepared = repository.preparePaidMembershipReceipt(
                mutation, exactDebit, NOW.minusSeconds(1));
        PaidMembershipReceiptPrepareResult replayed = repository.preparePaidMembershipReceipt(
                mutation,
                List.of(new ItemAmount(Material.STONE, 2), new ItemAmount(Material.EMERALD, 5)),
                NOW.plusSeconds(30)
        );
        MembershipMutation conflictingMutation = joinMutation(
                operationId,
                playerId,
                "farmer",
                List.of(new ItemAmount(Material.STONE, 2)),
                List.of(task("stone", Material.STONE))
        );
        PaidMembershipReceiptPrepareResult conflict = repository.preparePaidMembershipReceipt(
                conflictingMutation, exactDebit, NOW);

        assertThat(prepared.outcome()).isEqualTo(PaidMembershipReceiptPrepareResult.Outcome.PREPARED);
        assertThat(replayed.outcome()).isEqualTo(PaidMembershipReceiptPrepareResult.Outcome.REPLAYED);
        assertThat(replayed.receipt().debit()).containsExactlyElementsOf(exactDebit);
        assertThat(replayed.receipt().preparedAt()).isEqualTo(NOW.minusSeconds(1));
        assertThat(conflict.outcome())
                .isEqualTo(PaidMembershipReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT);
        assertThat(conflict.receipt().mutation().targetGuildId()).isEqualTo("miner");
    }

    @Test
    void oneUnsettledReceiptReservesPlayerAndBlocksOrdinaryMembershipMutation() {
        UUID playerId = UUID.randomUUID();
        MembershipMutation first = joinMutation(
                UUID.randomUUID(), playerId, "miner", List.of(), List.of(task("stone", Material.STONE)));
        MembershipMutation second = joinMutation(
                UUID.randomUUID(), playerId, "farmer", List.of(), List.of(task("wheat", Material.WHEAT)));

        assertThat(repository.preparePaidMembershipReceipt(
                first, List.of(new ItemAmount(Material.EMERALD, 5)), NOW).outcome())
                .isEqualTo(PaidMembershipReceiptPrepareResult.Outcome.PREPARED);

        PaidMembershipReceiptPrepareResult blockedPrepare = repository.preparePaidMembershipReceipt(
                second, List.of(new ItemAmount(Material.EMERALD, 5)), NOW.plusSeconds(1));
        MembershipMutationResult blockedMutation = repository.mutateMembership(second);

        assertThat(blockedPrepare.outcome())
                .isEqualTo(PaidMembershipReceiptPrepareResult.Outcome.PLAYER_HAS_UNSETTLED);
        assertThat(blockedPrepare.receipt().operationId()).isEqualTo(first.operationId());
        assertThat(blockedMutation.outcome()).isEqualTo(MembershipMutationResult.Outcome.PRECONDITION_FAILED);
        assertThat(repository.findPlayer(playerId)).isNull();
        assertThatThrownBy(() -> repository.joinGuild(
                playerId, "Sam", "farmer", NOW.plusSeconds(1)))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("Could not join guild");

        assertThat(repository.cancelPaidMembershipReceipt(first.operationId(), NOW.plusSeconds(2)).state())
                .isEqualTo(PaidMembershipReceipt.State.CANCELLED);
        assertThat(repository.unsettledPaidMembershipReceipt(playerId)).isNull();
        assertThat(repository.preparePaidMembershipReceipt(
                second, List.of(new ItemAmount(Material.EMERALD, 5)), NOW.plusSeconds(3)).outcome())
                .isEqualTo(PaidMembershipReceiptPrepareResult.Outcome.PREPARED);
    }

    @Test
    void ordinaryMutationCannotClaimAnOperationIdOwnedByAnotherPlayersReceipt() {
        UUID operationId = UUID.randomUUID();
        MembershipMutation paid = joinMutation(
                operationId,
                UUID.randomUUID(),
                "miner",
                List.of(),
                List.of(task("stone", Material.STONE))
        );
        repository.preparePaidMembershipReceipt(
                paid, List.of(new ItemAmount(Material.EMERALD, 5)), NOW);
        MembershipMutation colliding = joinMutation(
                operationId,
                UUID.randomUUID(),
                "farmer",
                List.of(),
                List.of(task("wheat", Material.WHEAT))
        );

        MembershipMutationResult result = repository.mutateMembership(colliding);

        assertThat(result.outcome()).isEqualTo(MembershipMutationResult.Outcome.OPERATION_ID_CONFLICT);
        assertThat(repository.findPlayer(colliding.playerUuid())).isNull();
        markPaidMembershipReceiptDebited(operationId, NOW.plusSeconds(1));
        assertThat(repository.finalizePaidMembershipReceipt(operationId, NOW.plusSeconds(2)).outcome())
                .isEqualTo(PaidMembershipReceiptFinalizationResult.Outcome.COMMITTED);
        assertThat(repository.findPlayer(paid.playerUuid()).guildId()).isEqualTo("miner");
    }

    @Test
    void prepareChecksMembershipPreconditionBeforeInventoryCanBeDebited() {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(60));
        MembershipMutation invalidJoin = joinMutation(
                UUID.randomUUID(), playerId, "farmer", List.of(), List.of(task("wheat", Material.WHEAT)));

        PaidMembershipReceiptPrepareResult result = repository.preparePaidMembershipReceipt(
                invalidJoin, List.of(new ItemAmount(Material.EMERALD, 5)), NOW);

        assertThat(result.outcome()).isEqualTo(PaidMembershipReceiptPrepareResult.Outcome.PRECONDITION_FAILED);
        assertThat(result.receipt()).isNull();
        assertThat(repository.unsettledPaidMembershipReceipt(playerId)).isNull();
        assertThat(repository.findPlayer(playerId).guildId()).isEqualTo("miner");
    }

    @Test
    void applyingStateDurablyQuarantinesAnyMarkerBeforeExactDebitConfirmation() {
        UUID playerId = UUID.randomUUID();
        MembershipMutation mutation = joinMutation(
                UUID.randomUUID(), playerId, "miner", List.of(), List.of(task("stone", Material.STONE)));
        repository.preparePaidMembershipReceipt(
                mutation, List.of(new ItemAmount(Material.EMERALD, 5)), NOW);

        PaidMembershipReceipt applying = repository.markPaidMembershipReceiptApplying(
                mutation.operationId(), NOW.plusSeconds(1));

        assertThat(applying.state()).isEqualTo(PaidMembershipReceipt.State.APPLYING);
        assertThat(repository.unsettledPaidMembershipReceipt(playerId)).isEqualTo(applying);
        assertThat(PaidMembershipRecoveryPolicy.decide(
                PaidMembershipRecoveryPolicy.Context.FRESH_JOIN,
                true,
                applying.state()
        )).isEqualTo(PaidMembershipRecoveryPolicy.Action.QUARANTINE);
        assertThat(PaidMembershipRecoveryPolicy.decide(
                PaidMembershipRecoveryPolicy.Context.CURRENT_SESSION,
                true,
                applying.state()
        )).isEqualTo(PaidMembershipRecoveryPolicy.Action.QUARANTINE);
        assertThat(repository.finalizePaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(2)).outcome())
                .isEqualTo(PaidMembershipReceiptFinalizationResult.Outcome.NOT_DEBITED);
        assertThat(repository.cancelPaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(3)).state())
                .isEqualTo(PaidMembershipReceipt.State.CANCELLED);
    }

    @Test
    void recoveryBoundaryPreservesPriorReceiptStateAndAlwaysQuarantinesInterruption() {
        UUID playerId = UUID.randomUUID();
        MembershipMutation mutation = joinMutation(
                UUID.randomUUID(), playerId, "miner", List.of(), List.of(task("stone", Material.STONE)));
        repository.preparePaidMembershipReceipt(
                mutation, List.of(new ItemAmount(Material.EMERALD, 5)), NOW);
        markPaidMembershipReceiptDebited(mutation.operationId(), NOW.plusSeconds(1));

        PaidMembershipReceipt recoveringDebit = repository.markPaidMembershipReceiptRecovering(
                mutation.operationId(), NOW.plusSeconds(2));

        assertThat(recoveringDebit.state()).isEqualTo(PaidMembershipReceipt.State.RECOVERING);
        assertThat(recoveringDebit.committedAt()).isNull();
        assertThat(recoveringDebit.recoveringAt()).isEqualTo(NOW.plusSeconds(2));
        assertThat(PaidMembershipRecoveryPolicy.decide(
                PaidMembershipRecoveryPolicy.Context.FRESH_JOIN,
                false,
                recoveringDebit.state()
        )).isEqualTo(PaidMembershipRecoveryPolicy.Action.QUARANTINE);
        assertThat(PaidMembershipRecoveryPolicy.decide(
                PaidMembershipRecoveryPolicy.Context.FRESH_JOIN,
                true,
                recoveringDebit.state()
        )).isEqualTo(PaidMembershipRecoveryPolicy.Action.QUARANTINE);
        assertThat(repository.finalizePaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(3)).outcome())
                .isEqualTo(PaidMembershipReceiptFinalizationResult.Outcome.NOT_DEBITED);

        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);
        assertThat(repository.unsettledPaidMembershipReceipt(playerId).state())
                .isEqualTo(PaidMembershipReceipt.State.RECOVERING);

        PaidMembershipReceipt recoveredDebit = repository.completePaidMembershipRecoveryDebit(
                mutation.operationId(), NOW.plusSeconds(4));
        assertThat(recoveredDebit.state()).isEqualTo(PaidMembershipReceipt.State.DEBITED);
        assertThat(recoveredDebit.recoveringAt()).isNull();
        assertThat(recoveredDebit.debitedAt()).isEqualTo(NOW.plusSeconds(4));
        PaidMembershipReceipt committed = repository.finalizePaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(5)).receipt();
        assertThat(committed.state()).isEqualTo(PaidMembershipReceipt.State.COMMITTED);

        PaidMembershipReceipt recoveringCommit = repository.markPaidMembershipReceiptRecovering(
                mutation.operationId(), NOW.plusSeconds(6));
        assertThat(recoveringCommit.state()).isEqualTo(PaidMembershipReceipt.State.RECOVERING);
        assertThat(recoveringCommit.committedAt()).isEqualTo(NOW.plusSeconds(5));

        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);
        PaidMembershipReceipt reopenedRecoveringCommit =
                repository.unsettledPaidMembershipReceipt(playerId);
        assertThat(reopenedRecoveringCommit.state())
                .isEqualTo(PaidMembershipReceipt.State.RECOVERING);
        assertThat(reopenedRecoveringCommit.committedAt()).isEqualTo(NOW.plusSeconds(5));

        assertThat(repository.abortPaidMembershipRecoveryDebit(mutation.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.COMMITTED);
        repository.markPaidMembershipReceiptRecovering(mutation.operationId(), NOW.plusSeconds(7));
        PaidMembershipReceipt recoveredCommit = repository.completePaidMembershipRecoveryDebit(
                mutation.operationId(), NOW.plusSeconds(8));
        assertThat(recoveredCommit.state()).isEqualTo(PaidMembershipReceipt.State.COMMITTED);
        assertThat(recoveredCommit.recoveringAt()).isNull();
        assertThat(recoveredCommit.committedAt()).isEqualTo(NOW.plusSeconds(5));
        assertThat(recoveredCommit.debitedAt()).isEqualTo(NOW.plusSeconds(8));
    }

    @Test
    void debitedReceiptFinalizesOnceRemainsReservedUntilSettledAndThenReleasesPlayer() {
        UUID playerId = UUID.randomUUID();
        MembershipMutation mutation = joinMutation(
                UUID.randomUUID(),
                playerId,
                "miner",
                List.of(new ItemAmount(Material.STONE, 4)),
                List.of(task("stone", Material.STONE))
        );
        repository.preparePaidMembershipReceipt(
                mutation,
                List.of(new ItemAmount(Material.EMERALD, 5), new ItemAmount(Material.STONE, 4)),
                NOW
        );

        assertThat(repository.finalizePaidMembershipReceipt(mutation.operationId(), NOW.plusSeconds(1)).outcome())
                .isEqualTo(PaidMembershipReceiptFinalizationResult.Outcome.NOT_DEBITED);
        assertThat(repository.findPlayer(playerId)).isNull();

        assertThat(markPaidMembershipReceiptDebited(
                mutation.operationId(), NOW.plusSeconds(2)).state())
                .isEqualTo(PaidMembershipReceipt.State.DEBITED);
        PaidMembershipReceiptFinalizationResult committed = repository.finalizePaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(3));
        PaidMembershipReceiptFinalizationResult replayed = repository.finalizePaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(4));

        assertThat(committed.outcome()).isEqualTo(PaidMembershipReceiptFinalizationResult.Outcome.COMMITTED);
        assertThat(committed.receipt().state()).isEqualTo(PaidMembershipReceipt.State.COMMITTED);
        assertThat(replayed.outcome()).isEqualTo(PaidMembershipReceiptFinalizationResult.Outcome.REPLAYED);
        assertThat(repository.unsettledPaidMembershipReceipt(playerId).state())
                .isEqualTo(PaidMembershipReceipt.State.COMMITTED);
        assertThat(repository.preparePaidMembershipReceipt(
                joinMutation(UUID.randomUUID(), playerId, "farmer", List.of(), List.of(task("wheat", Material.WHEAT))),
                List.of(new ItemAmount(Material.EMERALD, 5)),
                NOW.plusSeconds(4)
        ).outcome()).isEqualTo(PaidMembershipReceiptPrepareResult.Outcome.PLAYER_HAS_UNSETTLED);
        assertThat(repository.guildStock("miner")).containsEntry(Material.STONE, 4).hasSize(1);
        assertThat(repository.assignments(playerId))
                .extracting(ActiveAssignment::taskId)
                .containsExactly("stone");

        MembershipMutation leave = MembershipMutation.leave(
                UUID.randomUUID(), playerId, "Sam", "miner", NOW.plusSeconds(5));
        assertThat(repository.mutateMembership(leave).outcome())
                .isEqualTo(MembershipMutationResult.Outcome.PRECONDITION_FAILED);
        assertThat(repository.findPlayer(playerId).guildId()).isEqualTo("miner");

        repository.setPaidMembershipReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_SETTLED_STATE_WRITE) {
                throw new SQLException("injected settle failure");
            }
        });
        assertThatThrownBy(() -> repository.settlePaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(6)))
                .isInstanceOf(StorageException.class);
        assertThat(repository.unsettledPaidMembershipReceipt(playerId).state())
                .isEqualTo(PaidMembershipReceipt.State.COMMITTED);

        repository.setPaidMembershipReceiptFaultInjector(null);
        PaidMembershipReceipt settled = repository.settlePaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(6));
        assertThat(settled.state()).isEqualTo(PaidMembershipReceipt.State.SETTLED);
        assertThat(settled.terminal()).isTrue();
        assertThat(repository.settlePaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(7)).settledAt())
                .isEqualTo(NOW.plusSeconds(6));
        assertThat(repository.paidMembershipReceipt(mutation.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.SETTLED);
        assertThat(repository.unsettledPaidMembershipReceipt(playerId)).isNull();
        assertThat(repository.mutateMembership(leave).outcome())
                .isEqualTo(MembershipMutationResult.Outcome.APPLIED);
    }

    @Test
    void debitedReceiptAndFullImmutablePayloadSurviveRepositoryReopen() {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(60));
        MembershipMutation mutation = switchMutation(
                UUID.randomUUID(),
                playerId,
                "miner",
                "farmer",
                List.of(new ItemAmount(Material.STONE, 4), new ItemAmount(Material.COBBLESTONE, 7)),
                List.of(task("stone", Material.STONE), richTask("cobble", Material.COBBLESTONE))
        );
        List<ItemAmount> debit = List.of(
                new ItemAmount(Material.EMERALD, 5),
                new ItemAmount(Material.STONE, 4),
                new ItemAmount(Material.COBBLESTONE, 7)
        );
        repository.preparePaidMembershipReceipt(mutation, debit, NOW.minusSeconds(1));
        markPaidMembershipReceiptDebited(mutation.operationId(), NOW);

        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);

        PaidMembershipReceipt byId = repository.paidMembershipReceipt(mutation.operationId());
        PaidMembershipReceipt unsettled = repository.unsettledPaidMembershipReceipt(playerId);
        assertThat(byId).isEqualTo(unsettled);
        assertThat(byId.state()).isEqualTo(PaidMembershipReceipt.State.DEBITED);
        assertThat(byId.debit()).containsExactlyElementsOf(debit);
        assertThat(byId.mutation()).isEqualTo(mutation);
        assertThat(byId.debitedAt()).isEqualTo(NOW);
    }

    @Test
    void restartedDebitStaysReservedUntilALaterJoinReloadsItsMarker() {
        UUID playerId = UUID.randomUUID();
        MembershipMutation mutation = joinMutation(
                UUID.randomUUID(),
                playerId,
                "miner",
                List.of(new ItemAmount(Material.STONE, 4)),
                List.of(task("stone", Material.STONE))
        );
        repository.preparePaidMembershipReceipt(
                mutation,
                List.of(new ItemAmount(Material.EMERALD, 5), new ItemAmount(Material.STONE, 4)),
                NOW
        );
        markPaidMembershipReceiptDebited(mutation.operationId(), NOW.plusSeconds(1));

        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);

        PaidMembershipReceipt debited = repository.unsettledPaidMembershipReceipt(playerId);
        assertThat(PaidMembershipRecoveryPolicy.decide(
                PaidMembershipRecoveryPolicy.Context.FRESH_JOIN,
                false,
                debited.state()
        )).isEqualTo(PaidMembershipRecoveryPolicy.Action.REDEBIT_AND_RESUME);
        PaidMembershipReceiptFinalizationResult committed = repository.finalizePaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(2));
        assertThat(committed.outcome()).isEqualTo(PaidMembershipReceiptFinalizationResult.Outcome.COMMITTED);

        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);

        PaidMembershipReceipt reloaded = repository.unsettledPaidMembershipReceipt(playerId);
        assertThat(reloaded.state()).isEqualTo(PaidMembershipReceipt.State.COMMITTED);
        assertThat(PaidMembershipRecoveryPolicy.decide(
                PaidMembershipRecoveryPolicy.Context.CURRENT_SESSION,
                true,
                reloaded.state()
        )).isEqualTo(PaidMembershipRecoveryPolicy.Action.LOAD_PROVISIONAL);
        assertThat(PaidMembershipRecoveryPolicy.decide(
                PaidMembershipRecoveryPolicy.Context.FRESH_JOIN,
                true,
                reloaded.state()
        )).isEqualTo(PaidMembershipRecoveryPolicy.Action.SETTLE_LOAD);

        repository.settlePaidMembershipReceipt(mutation.operationId(), NOW.plusSeconds(3));
        assertThat(repository.unsettledPaidMembershipReceipt(playerId)).isNull();
    }

    @Test
    void receiptAndMembershipFaultsRollBackEveryWriteInTheirTransaction() {
        UUID playerId = UUID.randomUUID();
        MembershipMutation mutation = joinMutation(
                UUID.randomUUID(),
                playerId,
                "miner",
                List.of(new ItemAmount(Material.STONE, 4)),
                List.of(task("stone", Material.STONE))
        );
        List<ItemAmount> debit = List.of(
                new ItemAmount(Material.EMERALD, 5), new ItemAmount(Material.STONE, 4));

        repository.setPaidMembershipReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_PREPARE_PAYLOAD) {
                throw new SQLException("injected prepare failure");
            }
        });
        assertThatThrownBy(() -> repository.preparePaidMembershipReceipt(mutation, debit, NOW))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("Could not prepare paid membership receipt");
        assertThat(repository.paidMembershipReceipt(mutation.operationId())).isNull();
        assertThat(repository.unsettledPaidMembershipReceipt(playerId)).isNull();

        repository.setPaidMembershipReceiptFaultInjector(null);
        repository.preparePaidMembershipReceipt(mutation, debit, NOW);
        repository.setPaidMembershipReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_APPLYING_STATE_WRITE) {
                throw new SQLException("injected applying failure");
            }
        });
        assertThatThrownBy(() -> repository.markPaidMembershipReceiptApplying(
                mutation.operationId(), NOW.plusMillis(500)))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("Could not mark paid membership receipt applying");
        assertThat(repository.paidMembershipReceipt(mutation.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.PREPARED);
        repository.setPaidMembershipReceiptFaultInjector(null);
        markPaidMembershipReceiptDebited(mutation.operationId(), NOW.plusSeconds(1));
        repository.setPaidMembershipReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERING_STATE_WRITE) {
                throw new SQLException("injected recovery-boundary failure");
            }
        });
        assertThatThrownBy(() -> repository.markPaidMembershipReceiptRecovering(
                mutation.operationId(), NOW.plusMillis(1500)))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("Could not mark paid membership receipt recovering");
        assertThat(repository.paidMembershipReceipt(mutation.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.DEBITED);

        repository.setPaidMembershipReceiptFaultInjector(null);
        repository.markPaidMembershipReceiptRecovering(mutation.operationId(), NOW.plusSeconds(2));
        repository.setPaidMembershipReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERY_DEBIT_STATE_WRITE) {
                throw new SQLException("injected recovered-debit failure");
            }
        });
        assertThatThrownBy(() -> repository.completePaidMembershipRecoveryDebit(
                mutation.operationId(), NOW.plusMillis(2500)))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("Could not complete paid membership recovery debit");
        assertThat(repository.paidMembershipReceipt(mutation.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.RECOVERING);

        repository.setPaidMembershipReceiptFaultInjector(null);
        repository.completePaidMembershipRecoveryDebit(mutation.operationId(), NOW.plusSeconds(3));
        repository.markPaidMembershipReceiptRecovering(mutation.operationId(), NOW.plusMillis(3100));
        repository.setPaidMembershipReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERY_ABORT_STATE_WRITE) {
                throw new SQLException("injected recovery-abort failure");
            }
        });
        assertThatThrownBy(() -> repository.abortPaidMembershipRecoveryDebit(mutation.operationId()))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("Could not abort paid membership recovery debit");
        assertThat(repository.paidMembershipReceipt(mutation.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.RECOVERING);

        repository.setPaidMembershipReceiptFaultInjector(null);
        assertThat(repository.abortPaidMembershipRecoveryDebit(mutation.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.DEBITED);
        repository.setMembershipMutationFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.MembershipMutationCheckpoint.AFTER_ASSIGNMENT_ISSUE) {
                throw new SQLException("injected membership failure");
            }
        });
        assertThatThrownBy(() -> repository.finalizePaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(4)))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("Could not finalize paid membership receipt");
        assertDebitedWithNoMembershipSideEffects(mutation, playerId);

        repository.setMembershipMutationFaultInjector(null);
        repository.setPaidMembershipReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_COMMITTED_STATE_WRITE) {
                throw new SQLException("injected receipt commit failure");
            }
        });
        assertThatThrownBy(() -> repository.finalizePaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(5)))
                .isInstanceOf(StorageException.class);
        assertDebitedWithNoMembershipSideEffects(mutation, playerId);

        repository.setPaidMembershipReceiptFaultInjector(null);
        assertThat(repository.finalizePaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(6)).outcome())
                .isEqualTo(PaidMembershipReceiptFinalizationResult.Outcome.COMMITTED);
    }

    @Test
    void lostRecoveryAndFinalizeAcknowledgementsReplayWithoutDuplicatingSideEffects() {
        UUID playerId = UUID.randomUUID();
        MembershipMutation mutation = joinMutation(
                UUID.randomUUID(),
                playerId,
                "miner",
                List.of(new ItemAmount(Material.STONE, 4)),
                List.of(task("stone", Material.STONE))
        );
        repository.preparePaidMembershipReceipt(
                mutation,
                List.of(new ItemAmount(Material.EMERALD, 5), new ItemAmount(Material.STONE, 4)),
                NOW
        );
        markPaidMembershipReceiptDebited(mutation.operationId(), NOW.plusSeconds(1));

        AtomicBoolean loseRecoveryStartAcknowledgement = new AtomicBoolean(true);
        repository.setPaidMembershipReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERING_COMMIT
                    && loseRecoveryStartAcknowledgement.getAndSet(false)) {
                throw new SQLException("injected lost recovery-start acknowledgement");
            }
        });
        assertThatThrownBy(() -> repository.markPaidMembershipReceiptRecovering(
                mutation.operationId(), NOW.plusSeconds(2)))
                .isInstanceOf(StorageException.class);
        assertThat(repository.paidMembershipReceipt(mutation.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.RECOVERING);
        assertThat(repository.markPaidMembershipReceiptRecovering(
                mutation.operationId(), NOW.plusSeconds(2)).state())
                .isEqualTo(PaidMembershipReceipt.State.RECOVERING);

        AtomicBoolean loseRecoveryAbortAcknowledgement = new AtomicBoolean(true);
        repository.setPaidMembershipReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERY_ABORT_COMMIT
                    && loseRecoveryAbortAcknowledgement.getAndSet(false)) {
                throw new SQLException("injected lost recovery-abort acknowledgement");
            }
        });
        assertThatThrownBy(() -> repository.abortPaidMembershipRecoveryDebit(mutation.operationId()))
                .isInstanceOf(StorageException.class);
        assertThat(repository.paidMembershipReceipt(mutation.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.DEBITED);
        assertThat(repository.abortPaidMembershipRecoveryDebit(mutation.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.DEBITED);
        repository.markPaidMembershipReceiptRecovering(
                mutation.operationId(), NOW.plusMillis(2500));

        AtomicBoolean loseRecoveredDebitAcknowledgement = new AtomicBoolean(true);
        repository.setPaidMembershipReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_RECOVERY_DEBIT_COMMIT
                    && loseRecoveredDebitAcknowledgement.getAndSet(false)) {
                throw new SQLException("injected lost recovered-debit acknowledgement");
            }
        });
        assertThatThrownBy(() -> repository.completePaidMembershipRecoveryDebit(
                mutation.operationId(), NOW.plusSeconds(3)))
                .isInstanceOf(StorageException.class);
        assertThat(repository.paidMembershipReceipt(mutation.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.DEBITED);
        assertThat(repository.completePaidMembershipRecoveryDebit(
                mutation.operationId(), NOW.plusSeconds(3)).state())
                .isEqualTo(PaidMembershipReceipt.State.DEBITED);

        AtomicBoolean loseFinalizeAcknowledgement = new AtomicBoolean(true);
        repository.setPaidMembershipReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.PaidMembershipReceiptCheckpoint.AFTER_FINALIZE_COMMIT
                    && loseFinalizeAcknowledgement.getAndSet(false)) {
                throw new SQLException("injected lost finalize acknowledgement");
            }
        });

        assertThatThrownBy(() -> repository.finalizePaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(4)))
                .isInstanceOf(StorageException.class);
        assertThat(repository.paidMembershipReceipt(mutation.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.COMMITTED);

        PaidMembershipReceiptFinalizationResult replayed = repository.finalizePaidMembershipReceipt(
                mutation.operationId(), NOW.plusSeconds(5));
        assertThat(replayed.outcome()).isEqualTo(PaidMembershipReceiptFinalizationResult.Outcome.REPLAYED);
        assertThat(repository.guildStock("miner")).containsEntry(Material.STONE, 4).hasSize(1);
        assertThat(repository.assignments(playerId)).hasSize(1);
    }

    @Test
    void cancellationIsOnlyAvailableBeforeDebit() {
        MembershipMutation preparedMutation = joinMutation(
                UUID.randomUUID(), UUID.randomUUID(), "miner", List.of(), List.of(task("stone", Material.STONE)));
        repository.preparePaidMembershipReceipt(
                preparedMutation, List.of(new ItemAmount(Material.EMERALD, 5)), NOW);
        assertThat(repository.cancelPaidMembershipReceipt(
                preparedMutation.operationId(), NOW.plusSeconds(1)).state())
                .isEqualTo(PaidMembershipReceipt.State.CANCELLED);
        assertThat(repository.cancelPaidMembershipReceipt(
                preparedMutation.operationId(), NOW.plusSeconds(2)).cancelledAt())
                .isEqualTo(NOW.plusSeconds(1));

        MembershipMutation debitedMutation = joinMutation(
                UUID.randomUUID(), UUID.randomUUID(), "farmer", List.of(), List.of(task("wheat", Material.WHEAT)));
        repository.preparePaidMembershipReceipt(
                debitedMutation, List.of(new ItemAmount(Material.EMERALD, 5)), NOW);
        markPaidMembershipReceiptDebited(debitedMutation.operationId(), NOW.plusSeconds(1));

        assertThatThrownBy(() -> repository.cancelPaidMembershipReceipt(
                debitedMutation.operationId(), NOW.plusSeconds(2)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("only a pre-debit");
        assertThat(repository.unsettledPaidMembershipReceipt(debitedMutation.playerUuid()).state())
                .isEqualTo(PaidMembershipReceipt.State.DEBITED);
    }

    private void assertDebitedWithNoMembershipSideEffects(MembershipMutation mutation, UUID playerId) {
        assertThat(repository.paidMembershipReceipt(mutation.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.DEBITED);
        assertThat(repository.findPlayer(playerId)).isNull();
        assertThat(repository.assignments(playerId)).isEmpty();
        assertThat(repository.guildStock("miner")).isEmpty();
    }

    private PaidMembershipReceipt markPaidMembershipReceiptDebited(
            UUID operationId,
            Instant debitedAt
    ) {
        repository.markPaidMembershipReceiptApplying(operationId, debitedAt.minusNanos(1));
        return repository.markPaidMembershipReceiptDebited(operationId, debitedAt);
    }

    private static MembershipMutation joinMutation(
            UUID operationId,
            UUID playerId,
            String guildId,
            List<ItemAmount> stock,
            List<TaskDefinition> assignments
    ) {
        return MembershipMutation.join(
                operationId,
                playerId,
                "Sam",
                guildId,
                stock,
                assignments,
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
    }

    private static MembershipMutation switchMutation(
            UUID operationId,
            UUID playerId,
            String expectedGuildId,
            String targetGuildId,
            List<ItemAmount> stock,
            List<TaskDefinition> assignments
    ) {
        return MembershipMutation.switchGuild(
                operationId,
                playerId,
                "Sam",
                expectedGuildId,
                targetGuildId,
                stock,
                assignments,
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
    }

    private static TaskDefinition task(String id, Material material) {
        return new TaskDefinition(
                id,
                TaskType.BREAK_BLOCK,
                "Collect " + material.name(),
                1,
                10,
                25,
                Set.of(material),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of()
        );
    }

    private static TaskDefinition richTask(String id, Material material) {
        return new TaskDefinition(
                id,
                TaskType.BREAK_BLOCK,
                "Collect " + material.name(),
                2,
                12,
                30,
                Set.of(material),
                Set.of(),
                Set.of("minecraft:plains"),
                Set.of("minecraft:efficiency"),
                Set.of()
        );
    }
}
