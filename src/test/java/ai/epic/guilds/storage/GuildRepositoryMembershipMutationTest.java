package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import java.io.File;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Material;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuildRepositoryMembershipMutationTest {
    private static final Instant NOW = Instant.parse("2026-07-13T20:00:00Z");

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
    void injectedFailureRollsBackPlayerAssignmentsStreakStockAndOperationClaim() {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(60));
        repository.setProgress(playerId, 450, 3, NOW.minusSeconds(30));
        repository.replaceAssignments(
                playerId,
                "miner",
                List.of(task("old-stone", Material.STONE)),
                NOW.minusSeconds(60),
                NOW.plusSeconds(300)
        );
        repository.saveAssignmentStreak(new AssignmentStreak(
                playerId, "miner", 4, LocalDate.of(2026, 7, 12), NOW.minusSeconds(30)));

        MembershipMutation mutation = MembershipMutation.switchGuild(
                UUID.randomUUID(),
                playerId,
                "Sam",
                "miner",
                "farmer",
                List.of(new ItemAmount(Material.WHEAT, 12)),
                List.of(task("new-wheat", Material.WHEAT)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
        repository.setMembershipMutationFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.MembershipMutationCheckpoint.AFTER_ASSIGNMENT_ISSUE) {
                throw new SQLException("injected before commit");
            }
        });

        assertThatThrownBy(() -> repository.mutateMembership(mutation))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("Could not mutate guild membership");

        assertThat(repository.findPlayer(playerId)).satisfies(state -> {
            assertThat(state.guildId()).isEqualTo("miner");
            assertThat(state.xp()).isEqualTo(450);
            assertThat(state.level()).isEqualTo(3);
        });
        assertThat(repository.assignments(playerId))
                .extracting(ActiveAssignment::taskId)
                .containsExactly("old-stone");
        assertThat(repository.assignmentStreak(playerId, "miner", NOW).streakDays()).isEqualTo(4);
        assertThat(repository.guildStock("farmer")).isEmpty();

        repository.setMembershipMutationFaultInjector(null);
        assertThat(repository.mutateMembership(mutation).outcome())
                .isEqualTo(MembershipMutationResult.Outcome.APPLIED);
    }

    @Test
    void uncheckedFailureAlsoRollsBackInsteadOfCommittingWhenAutoCommitIsRestored() {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(60));
        repository.replaceAssignments(
                playerId,
                "miner",
                List.of(task("old-stone", Material.STONE)),
                NOW.minusSeconds(60),
                NOW.plusSeconds(300)
        );
        MembershipMutation mutation = MembershipMutation.switchGuild(
                UUID.randomUUID(),
                playerId,
                "Sam",
                "miner",
                "farmer",
                List.of(new ItemAmount(Material.WHEAT, 12)),
                List.of(task("new-wheat", Material.WHEAT)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
        repository.setMembershipMutationFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.MembershipMutationCheckpoint.AFTER_STOCK_CREDIT) {
                throw new IllegalStateException("injected unchecked failure");
            }
        });

        assertThatThrownBy(() -> repository.mutateMembership(mutation))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("injected unchecked failure");
        assertThat(repository.findPlayer(playerId).guildId()).isEqualTo("miner");
        assertThat(repository.assignments(playerId))
                .extracting(ActiveAssignment::taskId)
                .containsExactly("old-stone");
        assertThat(repository.guildStock("farmer")).isEmpty();

        repository.setMembershipMutationFaultInjector(null);
        assertThat(repository.mutateMembership(mutation).outcome())
                .isEqualTo(MembershipMutationResult.Outcome.APPLIED);
    }

    @Test
    void retryAfterLostAcknowledgementReplaysCommittedStateWithoutDuplicatingStockOrAssignments() {
        UUID operationId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        TaskDefinition task = task("stone", Material.STONE);
        MembershipMutation original = MembershipMutation.join(
                operationId,
                playerId,
                "Sam",
                "miner",
                List.of(new ItemAmount(Material.STONE, 9)),
                List.of(task),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
        AtomicBoolean loseAcknowledgement = new AtomicBoolean(true);
        repository.setMembershipMutationFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.MembershipMutationCheckpoint.AFTER_COMMIT
                    && loseAcknowledgement.getAndSet(false)) {
                throw new SQLException("injected lost acknowledgement");
            }
        });

        assertThatThrownBy(() -> repository.mutateMembership(original))
                .isInstanceOf(StorageException.class);

        MembershipMutation retryWithIncidentalFieldsChanged = MembershipMutation.join(
                operationId,
                playerId,
                "Sam Renamed",
                "miner",
                List.of(new ItemAmount(Material.STONE, 9)),
                List.of(task),
                NOW.plusSeconds(30),
                NOW.plusSeconds(900),
                NOW.plusSeconds(30)
        );
        MembershipMutationResult replayed = repository.mutateMembership(retryWithIncidentalFieldsChanged);

        assertThat(replayed.outcome()).isEqualTo(MembershipMutationResult.Outcome.REPLAYED);
        assertThat(replayed.playerState().playerName()).isEqualTo("Sam");
        assertThat(replayed.assignments()).extracting(ActiveAssignment::taskId).containsExactly("stone");
        assertThat(repository.assignments(playerId)).hasSize(1);
        assertThat(repository.guildStock("miner")).containsEntry(Material.STONE, 9);
    }

    @Test
    void sameOperationIdAndCanonicalRequestReplayWithStockCreditedOnce() {
        UUID operationId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        MembershipMutation first = MembershipMutation.join(
                operationId,
                playerId,
                "Sam",
                "MINER",
                List.of(
                        new ItemAmount(Material.STONE, 2),
                        new ItemAmount(Material.COBBLESTONE, 3),
                        new ItemAmount(Material.STONE, 4)
                ),
                List.of(task("stone", Material.STONE)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
        MembershipMutation canonicalRetry = MembershipMutation.join(
                operationId,
                playerId,
                "Another Name",
                "miner",
                List.of(
                        new ItemAmount(Material.COBBLESTONE, 3),
                        new ItemAmount(Material.STONE, 6)
                ),
                List.of(task("stone", Material.STONE)),
                NOW.plusSeconds(10),
                NOW.plusSeconds(900),
                NOW.plusSeconds(10)
        );

        assertThat(repository.mutateMembership(first).outcome())
                .isEqualTo(MembershipMutationResult.Outcome.APPLIED);
        assertThat(repository.mutateMembership(canonicalRetry).outcome())
                .isEqualTo(MembershipMutationResult.Outcome.REPLAYED);

        assertThat(repository.guildStock("miner"))
                .containsEntry(Material.STONE, 6)
                .containsEntry(Material.COBBLESTONE, 3)
                .hasSize(2);
        assertThat(repository.assignments(playerId)).hasSize(1);
    }

    @Test
    void differentOperationIdAgainstAlreadyChangedStateFailsPreconditionWithoutSideEffects() {
        UUID playerId = UUID.randomUUID();
        MembershipMutation first = MembershipMutation.join(
                UUID.randomUUID(),
                playerId,
                "Sam",
                "miner",
                List.of(new ItemAmount(Material.STONE, 5)),
                List.of(task("stone", Material.STONE)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
        MembershipMutation duplicateIntent = MembershipMutation.join(
                UUID.randomUUID(),
                playerId,
                "Sam",
                "miner",
                List.of(new ItemAmount(Material.STONE, 5)),
                List.of(task("stone", Material.STONE)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );

        assertThat(repository.mutateMembership(first).outcome())
                .isEqualTo(MembershipMutationResult.Outcome.APPLIED);
        MembershipMutationResult rejected = repository.mutateMembership(duplicateIntent);

        assertThat(rejected.outcome()).isEqualTo(MembershipMutationResult.Outcome.PRECONDITION_FAILED);
        assertThat(rejected.playerState().guildId()).isEqualTo("miner");
        assertThat(repository.guildStock("miner")).containsEntry(Material.STONE, 5);
        assertThat(repository.assignments(playerId)).hasSize(1);
    }

    @Test
    void reusingOperationIdForDifferentSemanticRequestReportsConflict() {
        UUID operationId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        MembershipMutation original = MembershipMutation.join(
                operationId,
                playerId,
                "Sam",
                "miner",
                List.of(new ItemAmount(Material.STONE, 5)),
                List.of(task("stone", Material.STONE)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
        MembershipMutation conflicting = MembershipMutation.join(
                operationId,
                playerId,
                "Sam",
                "farmer",
                List.of(new ItemAmount(Material.WHEAT, 5)),
                List.of(task("wheat", Material.WHEAT)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );

        assertThat(repository.mutateMembership(original).outcome())
                .isEqualTo(MembershipMutationResult.Outcome.APPLIED);
        MembershipMutationResult conflict = repository.mutateMembership(conflicting);

        assertThat(conflict.outcome()).isEqualTo(MembershipMutationResult.Outcome.OPERATION_ID_CONFLICT);
        assertThat(conflict.playerState().guildId()).isEqualTo("miner");
        assertThat(repository.guildStock("miner")).containsEntry(Material.STONE, 5);
        assertThat(repository.guildStock("farmer")).isEmpty();
        assertThat(repository.assignments(playerId))
                .extracting(ActiveAssignment::taskId)
                .containsExactly("stone");
    }

    @Test
    void replayReturnsTheExactHistoricalOperationSnapshot() {
        UUID joinOperationId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        MembershipMutation join = MembershipMutation.join(
                joinOperationId,
                playerId,
                "Sam",
                "miner",
                List.of(),
                List.of(task("stone", Material.STONE)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
        repository.mutateMembership(join);
        repository.mutateMembership(MembershipMutation.leave(
                UUID.randomUUID(), playerId, "Sam", "miner", NOW.plusSeconds(30)));

        MembershipMutationResult replay = repository.mutateMembership(join);

        assertThat(replay.outcome()).isEqualTo(MembershipMutationResult.Outcome.REPLAYED);
        assertThat(replay.playerState().guildId()).isEqualTo("miner");
        assertThat(replay.assignments())
                .extracting(ActiveAssignment::taskId)
                .containsExactly("stone");
    }

    @Test
    void overlappingAsyncRequestsWithSameIdApplyThenReplay() {
        UUID playerId = UUID.randomUUID();
        MembershipMutation mutation = MembershipMutation.join(
                UUID.randomUUID(),
                playerId,
                "Sam",
                "miner",
                List.of(new ItemAmount(Material.STONE, 7)),
                List.of(task("stone", Material.STONE)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );

        try (AsyncGuildRepository async = new AsyncGuildRepository(repository)) {
            var first = async.supply(repo -> repo.mutateMembership(mutation));
            var second = async.supply(repo -> repo.mutateMembership(mutation));

            assertThat(List.of(first.join().outcome(), second.join().outcome()))
                    .containsExactly(
                            MembershipMutationResult.Outcome.APPLIED,
                            MembershipMutationResult.Outcome.REPLAYED
                    );
        }
        assertThat(repository.guildStock("miner")).containsEntry(Material.STONE, 7);
        assertThat(repository.assignments(playerId)).hasSize(1);
    }

    @Test
    void overlappingAsyncRequestsWithDifferentIdsApplyThenFailPrecondition() {
        UUID playerId = UUID.randomUUID();
        MembershipMutation firstMutation = MembershipMutation.join(
                UUID.randomUUID(),
                playerId,
                "Sam",
                "miner",
                List.of(new ItemAmount(Material.STONE, 7)),
                List.of(task("stone", Material.STONE)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
        MembershipMutation secondMutation = MembershipMutation.join(
                UUID.randomUUID(),
                playerId,
                "Sam",
                "miner",
                List.of(new ItemAmount(Material.STONE, 7)),
                List.of(task("stone", Material.STONE)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );

        try (AsyncGuildRepository async = new AsyncGuildRepository(repository)) {
            var first = async.supply(repo -> repo.mutateMembership(firstMutation));
            var second = async.supply(repo -> repo.mutateMembership(secondMutation));

            assertThat(List.of(first.join().outcome(), second.join().outcome()))
                    .containsExactly(
                            MembershipMutationResult.Outcome.APPLIED,
                            MembershipMutationResult.Outcome.PRECONDITION_FAILED
                    );
        }
        assertThat(repository.guildStock("miner")).containsEntry(Material.STONE, 7);
        assertThat(repository.assignments(playerId)).hasSize(1);
    }

    @Test
    void switchAndLeaveReturnTheirFullyCommittedStateAndAssignments() {
        UUID playerId = UUID.randomUUID();
        repository.mutateMembership(MembershipMutation.join(
                UUID.randomUUID(),
                playerId,
                "Sam",
                "miner",
                List.of(),
                List.of(task("stone", Material.STONE)),
                NOW,
                NOW.plusSeconds(600),
                NOW
        ));
        repository.saveAssignmentStreak(new AssignmentStreak(
                playerId, "miner", 3, LocalDate.of(2026, 7, 12), NOW));

        MembershipMutationResult switched = repository.mutateMembership(MembershipMutation.switchGuild(
                UUID.randomUUID(),
                playerId,
                "Sam",
                "miner",
                "farmer",
                List.of(new ItemAmount(Material.WHEAT, 11)),
                List.of(task("wheat", Material.WHEAT)),
                NOW.plusSeconds(30),
                NOW.plusSeconds(630),
                NOW.plusSeconds(30)
        ));

        assertThat(switched.outcome()).isEqualTo(MembershipMutationResult.Outcome.APPLIED);
        assertThat(switched.playerState()).satisfies(state -> {
            assertThat(state.guildId()).isEqualTo("farmer");
            assertThat(state.xp()).isZero();
            assertThat(state.level()).isEqualTo(1);
            assertThat(state.lastSwitchAt()).isEqualTo(NOW.plusSeconds(30));
        });
        assertThat(switched.assignments()).extracting(ActiveAssignment::taskId).containsExactly("wheat");
        assertThat(repository.assignmentStreak(playerId, "miner", NOW.plusSeconds(30)).streakDays()).isZero();
        assertThat(repository.guildStock("farmer")).containsEntry(Material.WHEAT, 11);

        MembershipMutationResult left = repository.mutateMembership(MembershipMutation.leave(
                UUID.randomUUID(), playerId, "Sam", "farmer", NOW.plusSeconds(60)));

        assertThat(left.outcome()).isEqualTo(MembershipMutationResult.Outcome.APPLIED);
        assertThat(left.playerState().guildId()).isNull();
        assertThat(left.playerState().joinedAt()).isNull();
        assertThat(left.assignments()).isEmpty();
        assertThat(repository.assignments(playerId)).isEmpty();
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
}
