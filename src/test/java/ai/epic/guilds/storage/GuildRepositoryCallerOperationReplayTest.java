package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentItemAmount;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.ItemAmount;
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
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Material;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class GuildRepositoryCallerOperationReplayTest {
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
    void membershipCallerLookupSurvivesLostAckAndReopenWithExactAssignments() {
        UUID operationId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        String callerFingerprint = "trusted-membership:join:" + playerId + ":miner";
        Instant committedClaim = NOW.minusSeconds(30);
        repository.recordKitClaim(
                playerId, "miner", "starter", committedClaim);
        repository.saveAssignmentStreak(new AssignmentStreak(
                playerId,
                "miner",
                5,
                LocalDate.parse("2026-07-12"),
                NOW.minusSeconds(20)
        ));
        assertThat(repository.lookupMembershipCallerOperation(operationId, callerFingerprint).outcome())
                .isEqualTo(CallerOperationLookup.Outcome.NOT_FOUND);
        MembershipMutation original = MembershipMutation.join(
                operationId,
                playerId,
                "Sam",
                "miner",
                List.of(),
                List.of(task("original", 8)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
        AtomicBoolean loseAcknowledgement = new AtomicBoolean(true);
        repository.setMembershipMutationFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.MembershipMutationCheckpoint.AFTER_COMMIT
                    && loseAcknowledgement.getAndSet(false)) {
                throw new SQLException("injected caller membership lost acknowledgement");
            }
        });

        assertThatThrownBy(() -> repository.mutateMembershipForCaller(
                original, callerFingerprint))
                .isInstanceOf(StorageException.class);

        repository.setMembershipMutationFaultInjector(null);
        assertThat(repository.mutateMembership(MembershipMutation.leave(
                UUID.randomUUID(), playerId, "Sam", "miner", NOW.plusSeconds(30))).committed())
                .isTrue();
        Instant changedClaim = NOW.plusSeconds(40);
        AssignmentStreak changedStreak = new AssignmentStreak(
                playerId,
                "miner",
                9,
                LocalDate.parse("2026-07-13"),
                NOW.plusSeconds(50)
        );
        repository.recordKitClaim(
                playerId, "miner", "starter", changedClaim);
        repository.saveAssignmentStreak(changedStreak);
        reopenRepository();

        CallerOperationLookup<MembershipMutationResult> lookup =
                repository.lookupMembershipCallerOperation(operationId, callerFingerprint);
        assertThat(lookup.outcome()).isEqualTo(CallerOperationLookup.Outcome.REPLAYED);
        assertThat(lookup.result().outcome()).isEqualTo(MembershipMutationResult.Outcome.REPLAYED);
        assertThat(lookup.result().playerState().guildId()).isEqualTo("miner");
        assertThat(lookup.result().assignments())
                .extracting(ActiveAssignment::taskId)
                .containsExactly("original");
        assertThat(lookup.result().kitCooldowns())
                .isEqualTo(Map.of("starter", committedClaim));
        assertThat(lookup.result().assignmentStreak())
                .isEqualTo(AssignmentStreak.empty(playerId, "miner", NOW));
        assertThat(repository.kitCooldowns(playerId, "miner"))
                .isEqualTo(Map.of("starter", changedClaim));
        assertThat(repository.assignmentStreak(playerId, "miner", NOW))
                .isEqualTo(changedStreak);

        MembershipMutation reconstructedWithDifferentRandomAssignment = MembershipMutation.join(
                operationId,
                playerId,
                "Sam renamed",
                "miner",
                List.of(),
                List.of(task("different-random-result", 12)),
                NOW.plusSeconds(60),
                NOW.plusSeconds(900),
                NOW.plusSeconds(60)
        );
        MembershipMutationResult directReplay = repository.mutateMembershipForCaller(
                reconstructedWithDifferentRandomAssignment, callerFingerprint);
        assertThat(directReplay.outcome()).isEqualTo(MembershipMutationResult.Outcome.REPLAYED);
        assertThat(directReplay.assignments())
                .extracting(ActiveAssignment::taskId)
                .containsExactly("original");
        assertThat(repository.lookupMembershipCallerOperation(operationId, callerFingerprint + ":changed")
                .outcome()).isEqualTo(CallerOperationLookup.Outcome.OPERATION_ID_CONFLICT);
    }

    @Test
    void satisfiedMembershipCallerOperationSurvivesLostAckAndOwnsItsId() {
        UUID playerId = member(40, 3);
        ActiveAssignment original = issue(playerId, task("satisfied-switch", 20), 4);
        Instant originalClaim = NOW.minusSeconds(30);
        AssignmentStreak originalStreak = new AssignmentStreak(
                playerId,
                "miner",
                3,
                LocalDate.parse("2026-07-12"),
                NOW.minusSeconds(20)
        );
        repository.recordKitClaim(
                playerId, "miner", "starter", originalClaim);
        repository.saveAssignmentStreak(originalStreak);
        UUID operationId = UUID.randomUUID();
        String callerFingerprint = "trusted-membership:switch:" + playerId + ":miner";
        AtomicBoolean loseAcknowledgement = new AtomicBoolean(true);
        repository.setMembershipMutationFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.MembershipMutationCheckpoint.AFTER_COMMIT
                    && loseAcknowledgement.getAndSet(false)) {
                throw new SQLException("injected satisfied-switch lost acknowledgement");
            }
        });

        assertThatThrownBy(() -> repository.recordMembershipCallerNoop(
                operationId,
                callerFingerprint,
                playerId,
                "miner",
                NOW
        )).isInstanceOf(StorageException.class);

        repository.setMembershipMutationFaultInjector(null);
        repository.mutateMembership(MembershipMutation.leave(
                UUID.randomUUID(), playerId, "LaterName", "miner", NOW.plusSeconds(30)));
        Instant changedClaim = NOW.plusSeconds(40);
        AssignmentStreak changedStreak = new AssignmentStreak(
                playerId,
                "miner",
                8,
                LocalDate.parse("2026-07-13"),
                NOW.plusSeconds(50)
        );
        repository.recordKitClaim(
                playerId, "miner", "starter", changedClaim);
        repository.saveAssignmentStreak(changedStreak);
        reopenRepository();

        CallerOperationLookup<MembershipMutationResult> replay =
                repository.lookupMembershipCallerOperation(operationId, callerFingerprint);
        assertThat(replay.outcome()).isEqualTo(CallerOperationLookup.Outcome.REPLAYED);
        assertThat(replay.result().committed()).isTrue();
        assertThat(replay.result().playerState().guildId()).isEqualTo("miner");
        assertThat(replay.result().assignments()).containsExactly(original);
        assertThat(replay.result().kitCooldowns())
                .isEqualTo(Map.of("starter", originalClaim));
        assertThat(replay.result().assignmentStreak()).isEqualTo(originalStreak);
        assertThat(repository.findPlayer(playerId).hasGuild()).isFalse();
        assertThat(repository.kitCooldowns(playerId, "miner"))
                .isEqualTo(Map.of("starter", changedClaim));
        assertThat(repository.assignmentStreak(playerId, "miner", NOW))
                .isEqualTo(changedStreak);
        assertThat(repository.lookupMembershipCallerOperation(
                operationId, callerFingerprint + ":changed").outcome())
                .isEqualTo(CallerOperationLookup.Outcome.OPERATION_ID_CONFLICT);
    }

    @Test
    void playerStateCallerLookupSurvivesLostAckAndReopenBeforeReconstruction() {
        UUID playerId = member(10, 2);
        ActiveAssignment assignment = issue(playerId, task("stone", 20), 1);
        UUID operationId = UUID.randomUUID();
        String callerFingerprint = "trusted-progress:set:" + playerId + ":120";
        assertThat(repository.lookupPlayerStateCallerOperation(operationId, callerFingerprint).outcome())
                .isEqualTo(CallerOperationLookup.Outcome.NOT_FOUND);
        PlayerStateMutation mutation = PlayerStateMutation.setProgress(
                operationId, playerId, "Sam", "miner", 10, 2, 120, 4, NOW);
        AtomicBoolean loseAcknowledgement = new AtomicBoolean(true);
        repository.setTrustedMutationFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.TrustedMutationCheckpoint.PLAYER_STATE_AFTER_COMMIT
                    && loseAcknowledgement.getAndSet(false)) {
                throw new SQLException("injected caller player-state lost acknowledgement");
            }
        });

        assertThatThrownBy(() -> repository.mutatePlayerStateForCaller(
                mutation, callerFingerprint))
                .isInstanceOf(StorageException.class);

        repository.setTrustedMutationFaultInjector(null);
        repository.setProgress(playerId, 250, 6, NOW.plusSeconds(1));
        reopenRepository();

        CallerOperationLookup<PlayerStateMutationResult> lookup =
                repository.lookupPlayerStateCallerOperation(operationId, callerFingerprint);
        assertThat(lookup.outcome()).isEqualTo(CallerOperationLookup.Outcome.REPLAYED);
        assertThat(lookup.result().outcome()).isEqualTo(PlayerStateMutationResult.Outcome.REPLAYED);
        assertThat(lookup.result().playerState().xp()).isEqualTo(120);
        assertThat(lookup.result().assignments()).containsExactly(assignment);
        assertThat(repository.findPlayer(playerId).xp()).isEqualTo(250);

        PlayerStateMutation rebuiltFromCurrentState = PlayerStateMutation.setProgress(
                operationId, playerId, "Renamed", "miner", 250, 6, 500, 8, NOW.plusSeconds(2));
        PlayerStateMutationResult directReplay = repository.mutatePlayerStateForCaller(
                rebuiltFromCurrentState, callerFingerprint);
        assertThat(directReplay.outcome()).isEqualTo(PlayerStateMutationResult.Outcome.REPLAYED);
        assertThat(directReplay.playerState().xp()).isEqualTo(120);
        assertThat(repository.lookupPlayerStateCallerOperation(operationId, callerFingerprint + ":changed")
                .outcome()).isEqualTo(CallerOperationLookup.Outcome.OPERATION_ID_CONFLICT);
    }

    @Test
    void assignmentProgressCallerLookupSurvivesLostAckAndReopenBeforeRowReconstruction() {
        UUID playerId = member(0, 2);
        ActiveAssignment assignment = issue(playerId, task("stone", 20), 0);
        UUID operationId = UUID.randomUUID();
        String callerFingerprint = "trusted-assignment-progress:" + playerId + ":stone:2";
        assertThat(repository.lookupAssignmentProgressCallerOperation(
                operationId, callerFingerprint).outcome())
                .isEqualTo(CallerOperationLookup.Outcome.NOT_FOUND);
        AssignmentProgressMutation mutation = new AssignmentProgressMutation(
                operationId,
                playerId,
                "miner",
                NOW,
                List.of(new AssignmentProgressMutation.Update(assignment, 2))
        );
        AtomicBoolean loseAcknowledgement = new AtomicBoolean(true);
        repository.setTrustedMutationFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.TrustedMutationCheckpoint.ASSIGNMENT_PROGRESS_AFTER_COMMIT
                    && loseAcknowledgement.getAndSet(false)) {
                throw new SQLException("injected caller Assignment-progress lost acknowledgement");
            }
        });

        assertThatThrownBy(() -> repository.mutateAssignmentProgressForCaller(
                mutation, callerFingerprint))
                .isInstanceOf(StorageException.class);

        repository.setTrustedMutationFaultInjector(null);
        repository.updateAssignmentProgress(assignment.id(), 5);
        reopenRepository();

        CallerOperationLookup<AssignmentProgressMutationResult> lookup =
                repository.lookupAssignmentProgressCallerOperation(operationId, callerFingerprint);
        assertThat(lookup.outcome()).isEqualTo(CallerOperationLookup.Outcome.REPLAYED);
        assertThat(lookup.result().outcome())
                .isEqualTo(AssignmentProgressMutationResult.Outcome.REPLAYED);
        assertThat(lookup.result().assignments())
                .extracting(ActiveAssignment::progress)
                .containsExactly(2);
        assertThat(repository.assignments(playerId).getFirst().progress()).isEqualTo(5);

        ActiveAssignment current = repository.assignments(playerId).getFirst();
        AssignmentProgressMutation rebuiltFromCurrentRows = new AssignmentProgressMutation(
                operationId,
                playerId,
                "miner",
                NOW.plusSeconds(2),
                List.of(new AssignmentProgressMutation.Update(current, 6))
        );
        AssignmentProgressMutationResult directReplay =
                repository.mutateAssignmentProgressForCaller(
                        rebuiltFromCurrentRows, callerFingerprint);
        assertThat(directReplay.outcome())
                .isEqualTo(AssignmentProgressMutationResult.Outcome.REPLAYED);
        assertThat(directReplay.assignments())
                .extracting(ActiveAssignment::progress)
                .containsExactly(2);
        assertThat(repository.lookupAssignmentProgressCallerOperation(
                operationId, callerFingerprint + ":changed").outcome())
                .isEqualTo(CallerOperationLookup.Outcome.OPERATION_ID_CONFLICT);
    }

    @Test
    void assignmentProgressCallerNoopOwnsItsIdAndReplaysExactHistoricalSnapshot() {
        UUID playerId = member(0, 2);
        ActiveAssignment original = issue(playerId, task("no-match", 20), 4);
        UUID operationId = UUID.randomUUID();
        String callerFingerprint = "trusted-assignment-progress:no-match:" + playerId;
        AtomicBoolean loseAcknowledgement = new AtomicBoolean(true);
        repository.setTrustedMutationFaultInjector(checkpoint -> {
            if (checkpoint
                    == GuildRepository.TrustedMutationCheckpoint.ASSIGNMENT_PROGRESS_AFTER_COMMIT
                    && loseAcknowledgement.getAndSet(false)) {
                throw new SQLException("injected caller Assignment-progress no-op lost acknowledgement");
            }
        });

        assertThatThrownBy(() -> repository.recordAssignmentProgressCallerNoop(
                operationId,
                callerFingerprint,
                playerId,
                "miner",
                NOW,
                List.of(original)
        )).isInstanceOf(StorageException.class);

        repository.setTrustedMutationFaultInjector(null);
        repository.updateAssignmentProgress(original.id(), 9);
        ActiveAssignment changed = repository.assignments(playerId).getFirst();
        reopenRepository();

        CallerOperationLookup<AssignmentProgressMutationResult> lookup =
                repository.lookupAssignmentProgressCallerOperation(
                        operationId, callerFingerprint);
        assertThat(lookup.outcome()).isEqualTo(CallerOperationLookup.Outcome.REPLAYED);
        assertThat(lookup.result().outcome())
                .isEqualTo(AssignmentProgressMutationResult.Outcome.REPLAYED);
        assertThat(lookup.result().assignments()).containsExactly(original);
        assertThat(repository.assignments(playerId)).containsExactly(changed);

        AssignmentProgressMutationResult directReplay =
                repository.recordAssignmentProgressCallerNoop(
                        operationId,
                        callerFingerprint,
                        playerId,
                        "miner",
                        NOW.plusSeconds(30),
                        List.of(changed)
                );
        assertThat(directReplay.outcome())
                .isEqualTo(AssignmentProgressMutationResult.Outcome.REPLAYED);
        assertThat(directReplay.assignments()).containsExactly(original);
        assertThat(repository.lookupAssignmentProgressCallerOperation(
                operationId, callerFingerprint + ":changed").outcome())
                .isEqualTo(CallerOperationLookup.Outcome.OPERATION_ID_CONFLICT);
    }

    @Test
    void callerOwnedTrustedRecordsSurviveWhileInternalHistoryRemainsBounded() throws Exception {
        UUID playerId = member(0, 2);
        ActiveAssignment initial = issue(playerId, task("long-running", 1_000), 0);
        UUID stateCallerId = UUID.randomUUID();
        UUID progressCallerId = UUID.randomUUID();
        String stateFingerprint = "retained-state:" + playerId;
        String progressFingerprint = "retained-progress:" + playerId;

        assertThat(repository.mutatePlayerStateForCaller(
                PlayerStateMutation.setProgress(
                        stateCallerId, playerId, "Sam", "miner", 0, 2, 1, 2, NOW),
                stateFingerprint
        ).committed()).isTrue();
        assertThat(repository.mutateAssignmentProgressForCaller(
                new AssignmentProgressMutation(
                        progressCallerId,
                        playerId,
                        "miner",
                        NOW,
                        List.of(new AssignmentProgressMutation.Update(initial, 1))
                ),
                progressFingerprint
        ).committed()).isTrue();

        for (int index = 0; index < GuildRepository.PLAYER_STATE_OPERATION_RETENTION + 1; index++) {
            PlayerGuildState current = repository.findPlayer(playerId);
            assertThat(repository.mutatePlayerState(PlayerStateMutation.setProgress(
                    UUID.randomUUID(),
                    playerId,
                    "Sam",
                    "miner",
                    current.xp(),
                    current.level(),
                    current.xp() + 1,
                    current.level(),
                    NOW.plusSeconds(100L + index)
            )).committed()).isTrue();
        }
        for (int index = 0;
             index < GuildRepository.ASSIGNMENT_PROGRESS_OPERATION_RETENTION + 1;
             index++) {
            ActiveAssignment current = repository.assignments(playerId).getFirst();
            assertThat(repository.mutateAssignmentProgress(new AssignmentProgressMutation(
                    UUID.randomUUID(),
                    playerId,
                    "miner",
                    NOW.plusSeconds(1_000L + index),
                    List.of(new AssignmentProgressMutation.Update(
                            current, current.progress() + 1))
            )).committed()).isTrue();
        }

        assertThat(rowCount("player_state_operations"))
                .isEqualTo(GuildRepository.PLAYER_STATE_OPERATION_RETENTION + 1);
        assertThat(rowCount("assignment_progress_operations"))
                .isEqualTo(GuildRepository.ASSIGNMENT_PROGRESS_OPERATION_RETENTION + 1);
        assertThat(repository.lookupPlayerStateCallerOperation(stateCallerId, stateFingerprint).outcome())
                .isEqualTo(CallerOperationLookup.Outcome.REPLAYED);
        assertThat(repository.lookupAssignmentProgressCallerOperation(
                progressCallerId, progressFingerprint).outcome())
                .isEqualTo(CallerOperationLookup.Outcome.REPLAYED);
    }

    @ParameterizedTest
    @EnumSource(
            value = GuildRepository.MembershipMutationCheckpoint.class,
            names = "AFTER_COMMIT",
            mode = EnumSource.Mode.EXCLUDE
    )
    void everyCallerMembershipPrecommitCheckpointRollsBackClaimAndState(
            GuildRepository.MembershipMutationCheckpoint checkpoint
    ) {
        UUID playerId = member(40, 3);
        ActiveAssignment original = issue(playerId, task("original", 20), 4);
        UUID operationId = UUID.randomUUID();
        String callerFingerprint = "fault-membership:" + operationId;
        MembershipMutation mutation = MembershipMutation.switchGuild(
                operationId,
                playerId,
                "Sam",
                "miner",
                "farmer",
                List.of(new ItemAmount(Material.EMERALD, 3)),
                List.of(task("replacement", 10)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
        repository.setMembershipMutationFaultInjector(candidate -> {
            if (candidate == checkpoint) {
                throw new SQLException("injected caller Membership rollback at " + checkpoint);
            }
        });

        assertThatThrownBy(() -> repository.mutateMembershipForCaller(
                mutation, callerFingerprint))
                .isInstanceOf(StorageException.class);
        repository.setMembershipMutationFaultInjector(null);

        assertThat(repository.findPlayer(playerId).guildId()).isEqualTo("miner");
        assertThat(repository.findPlayer(playerId).xp()).isEqualTo(40);
        assertThat(repository.assignments(playerId)).containsExactly(original);
        assertThat(repository.guildStock("farmer")).isEmpty();
        assertThat(repository.lookupMembershipCallerOperation(
                operationId, callerFingerprint).outcome())
                .isEqualTo(CallerOperationLookup.Outcome.NOT_FOUND);
    }

    @ParameterizedTest
    @EnumSource(
            value = GuildRepository.TrustedMutationCheckpoint.class,
            names = {
                    "PLAYER_STATE_AFTER_OPERATION_CLAIM",
                    "PLAYER_STATE_AFTER_PLAYER_WRITE",
                    "PLAYER_STATE_AFTER_RESULT_WRITE",
                    "PLAYER_STATE_BEFORE_COMMIT"
            }
    )
    void everyCallerPlayerStatePrecommitCheckpointRollsBackClaimSnapshotAndState(
            GuildRepository.TrustedMutationCheckpoint checkpoint
    ) {
        UUID playerId = member(10, 2);
        ActiveAssignment original = issue(playerId, task("state-fault", 20), 3);
        UUID operationId = UUID.randomUUID();
        String callerFingerprint = "fault-player-state:" + operationId;
        PlayerStateMutation mutation = PlayerStateMutation.setProgress(
                operationId, playerId, "Sam", "miner", 10, 2, 120, 4, NOW);
        repository.setTrustedMutationFaultInjector(candidate -> {
            if (candidate == checkpoint) {
                throw new SQLException("injected caller player-state rollback at " + checkpoint);
            }
        });

        assertThatThrownBy(() -> repository.mutatePlayerStateForCaller(
                mutation, callerFingerprint))
                .isInstanceOf(StorageException.class);
        repository.setTrustedMutationFaultInjector(null);

        assertThat(repository.findPlayer(playerId).xp()).isEqualTo(10);
        assertThat(repository.findPlayer(playerId).level()).isEqualTo(2);
        assertThat(repository.assignments(playerId)).containsExactly(original);
        assertThat(repository.lookupPlayerStateCallerOperation(
                operationId, callerFingerprint).outcome())
                .isEqualTo(CallerOperationLookup.Outcome.NOT_FOUND);
    }

    @ParameterizedTest
    @EnumSource(
            value = GuildRepository.TrustedMutationCheckpoint.class,
            names = {
                    "ASSIGNMENT_PROGRESS_AFTER_OPERATION_CLAIM",
                    "ASSIGNMENT_PROGRESS_AFTER_ROW_WRITE",
                    "ASSIGNMENT_PROGRESS_AFTER_RESULT_WRITE",
                    "ASSIGNMENT_PROGRESS_BEFORE_COMMIT"
            }
    )
    void everyCallerAssignmentProgressPrecommitCheckpointRollsBackClaimSnapshotAndRows(
            GuildRepository.TrustedMutationCheckpoint checkpoint
    ) {
        UUID playerId = member(0, 2);
        ActiveAssignment original = issue(playerId, task("progress-fault", 20), 2);
        UUID operationId = UUID.randomUUID();
        String callerFingerprint = "fault-assignment-progress:" + operationId;
        AssignmentProgressMutation mutation = new AssignmentProgressMutation(
                operationId,
                playerId,
                "miner",
                NOW,
                List.of(new AssignmentProgressMutation.Update(original, 7))
        );
        repository.setTrustedMutationFaultInjector(candidate -> {
            if (candidate == checkpoint) {
                throw new SQLException("injected caller Assignment-progress rollback at " + checkpoint);
            }
        });

        assertThatThrownBy(() -> repository.mutateAssignmentProgressForCaller(
                mutation, callerFingerprint))
                .isInstanceOf(StorageException.class);
        repository.setTrustedMutationFaultInjector(null);

        assertThat(repository.assignments(playerId)).containsExactly(original);
        assertThat(repository.lookupAssignmentProgressCallerOperation(
                operationId, callerFingerprint).outcome())
                .isEqualTo(CallerOperationLookup.Outcome.NOT_FOUND);
    }

    @Test
    void retainedCallerIdsCannotCrossTheNewTrustedMutationDomains() {
        UUID membershipPlayer = UUID.randomUUID();
        UUID membershipId = UUID.randomUUID();
        String membershipFingerprint = "domain-membership:" + membershipPlayer;
        assertThat(repository.mutateMembershipForCaller(
                MembershipMutation.join(
                        membershipId,
                        membershipPlayer,
                        "Member",
                        "miner",
                        List.of(),
                        List.of(task("member-task", 20)),
                        NOW,
                        NOW.plusSeconds(600),
                        NOW
                ),
                membershipFingerprint
        ).committed()).isTrue();

        UUID statePlayer = member(0, 2);
        UUID stateId = UUID.randomUUID();
        String stateFingerprint = "domain-state:" + statePlayer;
        assertThat(repository.mutatePlayerStateForCaller(
                PlayerStateMutation.setProgress(
                        stateId, statePlayer, "State", "miner", 0, 2, 5, 2, NOW),
                stateFingerprint
        ).committed()).isTrue();

        UUID progressPlayer = member(0, 2);
        ActiveAssignment progressAssignment = issue(
                progressPlayer, task("domain-progress", 20), 0);
        UUID progressId = UUID.randomUUID();
        String progressFingerprint = "domain-progress:" + progressPlayer;
        assertThat(repository.mutateAssignmentProgressForCaller(
                new AssignmentProgressMutation(
                        progressId,
                        progressPlayer,
                        "miner",
                        NOW,
                        List.of(new AssignmentProgressMutation.Update(progressAssignment, 1))
                ),
                progressFingerprint
        ).committed()).isTrue();

        UUID stockId = UUID.randomUUID();
        String stockFingerprint = "domain-stock";
        assertThat(repository.mutateGuildShopStock(new TrustedShopStockMutation(
                stockId,
                stockFingerprint,
                GuildRepository.ShopStockBatchAction.ADD,
                "miner",
                List.of(new ItemAmount(Material.DIAMOND, 1)),
                List.of(),
                NOW
        )).committed()).isTrue();

        assertForeignCallerDomainsConflict(
                membershipId, false, true, true, true);
        assertForeignCallerDomainsConflict(
                stateId, true, false, true, true);
        assertForeignCallerDomainsConflict(
                progressId, true, true, false, true);
        assertForeignCallerDomainsConflict(
                stockId, true, true, true, false);
    }

    @Test
    void callerLookupsRejectIdsOwnedByEveryLegacyDurableMutationDomain() {
        UUID paidId = UUID.randomUUID();
        UUID paidPlayer = UUID.randomUUID();
        MembershipMutation paidMutation = MembershipMutation.join(
                paidId,
                paidPlayer,
                "Paid",
                "miner",
                List.of(),
                List.of(task("paid-task", 10)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
        assertThat(repository.preparePaidMembershipReceipt(
                paidMutation,
                List.of(new ItemAmount(Material.EMERALD, 1)),
                NOW
        ).outcome()).isEqualTo(PaidMembershipReceiptPrepareResult.Outcome.PREPARED);

        UUID directTurnInPlayer = member(0, 1);
        ActiveAssignment completed = issue(
                directTurnInPlayer, task("direct-turn-in", 1), 1);
        UUID directTurnInId = UUID.randomUUID();
        assertThat(repository.mutateAssignmentTurnIn(turnInMutation(
                directTurnInId,
                directTurnInPlayer,
                completed,
                List.of(),
                List.of()
        )).committed()).isTrue();

        UUID receiptPlayer = member(0, 1);
        ActiveAssignment delivery = issue(receiptPlayer, deliveryTask("receipt-turn-in", 3), 0);
        UUID receiptId = UUID.randomUUID();
        AssignmentItemAmount debit = new AssignmentItemAmount(Material.STONE, null, 1);
        AssignmentTurnInMutation receiptMutation = turnInMutation(
                receiptId,
                receiptPlayer,
                delivery,
                List.of(new AssignmentTurnInMutation.DeliveryProgress(
                        delivery.id(), 0, 1, List.of(debit))),
                List.of(debit)
        );
        assertThat(repository.prepareAssignmentTurnInReceipt(receiptMutation, NOW).outcome())
                .isEqualTo(AssignmentTurnInReceiptPrepareResult.Outcome.PREPARED);

        UUID atomicPlayer = member(0, 1);
        UUID atomicId = UUID.randomUUID();
        assertThat(repository.prepareKitClaimReceipt(
                atomicId,
                atomicPlayer,
                "miner",
                "starter",
                1,
                0L,
                new byte[] {1},
                NOW
        ).outcome()).isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.PREPARED);

        assertAllCallerLookupsConflict(paidId);
        assertAllCallerLookupsConflict(directTurnInId);
        assertAllCallerLookupsConflict(receiptId);
        assertAllCallerLookupsConflict(atomicId);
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
                NOW.plusSeconds(3_600)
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

    private TaskDefinition deliveryTask(String id, int goal) {
        return new TaskDefinition(
                id,
                TaskType.DELIVER_ITEM,
                "Deliver stone",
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

    private AssignmentTurnInMutation turnInMutation(
            UUID operationId,
            UUID playerId,
            ActiveAssignment assignment,
            List<AssignmentTurnInMutation.DeliveryProgress> deliveryProgress,
            List<AssignmentItemAmount> stockCredit
    ) {
        return new AssignmentTurnInMutation(
                operationId,
                playerId,
                "miner",
                NOW,
                LocalDate.of(2026, 7, 13),
                List.of(new AssignmentTurnInMutation.AssignmentExpectation(assignment)),
                deliveryProgress,
                stockCredit,
                1,
                List.of(0),
                5,
                0D,
                Map.of(1, 0, 2, 100),
                NOW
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
                "assignment_progress_operations"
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

    private void assertForeignCallerDomainsConflict(
            UUID operationId,
            boolean membershipConflict,
            boolean stateConflict,
            boolean progressConflict,
            boolean stockConflict
    ) {
        if (membershipConflict) {
            assertThat(repository.lookupMembershipCallerOperation(
                    operationId, "foreign-membership").outcome())
                    .isEqualTo(CallerOperationLookup.Outcome.OPERATION_ID_CONFLICT);
        }
        if (stateConflict) {
            assertThat(repository.lookupPlayerStateCallerOperation(
                    operationId, "foreign-state").outcome())
                    .isEqualTo(CallerOperationLookup.Outcome.OPERATION_ID_CONFLICT);
        }
        if (progressConflict) {
            assertThat(repository.lookupAssignmentProgressCallerOperation(
                    operationId, "foreign-progress").outcome())
                    .isEqualTo(CallerOperationLookup.Outcome.OPERATION_ID_CONFLICT);
        }
        if (stockConflict) {
            assertThat(repository.trustedShopStockOperation(
                    operationId, "foreign-stock").outcome())
                    .isEqualTo(TrustedShopStockMutationResult.Outcome.OPERATION_ID_CONFLICT);
        }
    }

    private void assertAllCallerLookupsConflict(UUID operationId) {
        assertThat(repository.lookupMembershipCallerOperation(
                operationId, "foreign-membership").outcome())
                .isEqualTo(CallerOperationLookup.Outcome.OPERATION_ID_CONFLICT);
        assertThat(repository.lookupPlayerStateCallerOperation(
                operationId, "foreign-state").outcome())
                .isEqualTo(CallerOperationLookup.Outcome.OPERATION_ID_CONFLICT);
        assertThat(repository.lookupAssignmentProgressCallerOperation(
                operationId, "foreign-progress").outcome())
                .isEqualTo(CallerOperationLookup.Outcome.OPERATION_ID_CONFLICT);
        assertThat(repository.trustedShopStockOperation(
                operationId, "foreign-stock").outcome())
                .isEqualTo(TrustedShopStockMutationResult.Outcome.OPERATION_ID_CONFLICT);
    }
}
