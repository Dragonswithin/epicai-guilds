package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.MannequinDefinition;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import ai.epic.guilds.storage.AssignmentProgressMutationResult;
import ai.epic.guilds.storage.CallerOperationLookup;
import ai.epic.guilds.storage.GuildRepository;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Covers trusted and internal Assignment progress in {@code GuildService}: operation-id ownership
 * and replay, conflicts and races that invalidate the cached snapshot, progress buffered across
 * hydration and membership mutations, and lost acknowledgements.
 */
class GuildServiceAssignmentProgressTrustedReplayTest {
    private static final Instant NOW = Instant.parse("2026-07-13T23:30:00Z");

    @TempDir
    File tempDir;

    private GuildRepository repository;
    private GuildService service;

    @BeforeEach
    void openRepository() {
        repository = new GuildRepository();
        repository.open(tempDir);
        service = new GuildService(
                repository,
                new MessageService(),
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
        service.setCatalog(catalog());
        service.setEconomy(ai.epic.guilds.economy.TestEconomy.seedEconomy());
    }

    @AfterEach
    void closeRepository() {
        repository.close();
    }

    @Test
    void trustedNoopOwnsOperationIdAndReplaysHistoricalAssignmentsBeforePreflight()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment original = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(original));

        UUID operationId = UUID.randomUUID();
        Player player = offlinePlayer(playerId);
        AtomicInteger preflights = new AtomicInteger();
        List<GuildService.TrustedResult<List<ActiveAssignment>>> first = new ArrayList<>();

        service.trustedRecordProgress(
                operationId,
                player,
                TaskType.BREAK_BLOCK,
                Material.DIRT,
                null,
                null,
                Set.of(),
                null,
                1,
                (state, assignments) -> {
                    preflights.incrementAndGet();
                    return true;
                },
                first::add
        );

        assertThat(first).singleElement().satisfies(result -> {
            assertThat(result.success()).isTrue();
            assertThat(result.code()).isEqualTo("ok");
            assertThat(result.value()).containsExactly(original);
        });
        String fingerprint = TrustedMutationFingerprint.assignmentProgress(
                playerId,
                TaskType.BREAK_BLOCK,
                Material.DIRT,
                null,
                null,
                Set.of(),
                null,
                1
        );
        assertThat(repository.lookupAssignmentProgressCallerOperation(
                operationId, fingerprint).outcome())
                .isEqualTo(CallerOperationLookup.Outcome.REPLAYED);

        repository.updateAssignmentProgress(original.id(), 7);
        assertThat(repository.assignments(playerId).getFirst().progress()).isEqualTo(7);

        List<GuildService.TrustedResult<List<ActiveAssignment>>> replay = new ArrayList<>();
        service.trustedRecordProgress(
                operationId,
                player,
                TaskType.BREAK_BLOCK,
                Material.DIRT,
                null,
                null,
                Set.of(),
                null,
                1,
                (state, assignments) -> {
                    preflights.incrementAndGet();
                    throw new AssertionError("no-op replay must not run preflight");
                },
                replay::add
        );

        assertThat(replay).singleElement().satisfies(result -> {
            assertThat(result.success()).isTrue();
            assertThat(result.code()).isEqualTo("replayed");
            assertThat(result.value()).containsExactly(original);
        });

        List<GuildService.TrustedResult<List<ActiveAssignment>>> conflict = new ArrayList<>();
        service.trustedRecordProgress(
                operationId,
                player,
                TaskType.BREAK_BLOCK,
                Material.DIRT,
                null,
                null,
                Set.of(),
                null,
                2,
                (state, assignments) -> {
                    preflights.incrementAndGet();
                    throw new AssertionError("operation-ID conflict must not run preflight");
                },
                conflict::add
        );

        assertThat(conflict).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("operation_id_conflict");
        });
        assertThat(preflights).hasValue(1);
    }

    @Test
    void trustedNoopStateDriftInvalidatesWholeCacheBeforeBufferedReplay()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment original = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(original));
        Player player = offlinePlayer(playerId);
        List<GuildService.TrustedResult<List<ActiveAssignment>>> results = new ArrayList<>();

        service.trustedRecordProgress(
                UUID.randomUUID(),
                player,
                TaskType.BREAK_BLOCK,
                Material.DIRT,
                null,
                null,
                Set.of(),
                null,
                1,
                (state, assignments) -> {
                    service.recordProgress(
                            player, TaskType.BREAK_BLOCK, Material.STONE, null, 1);
                    repository.leaveGuild(playerId, "Sam", NOW);
                    return true;
                },
                results::add
        );

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("progress_conflict");
        });
        assertThat(repository.findPlayer(playerId).hasGuild()).isFalse();
        assertCoreCachesInvalidated(playerId);
        assertThat(progressBuffer().hasPending(playerId)).isTrue();
    }

    @Test
    void trustedNoopOperationConflictInvalidatesWholeCachedSnapshot()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment original = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(original));
        UUID operationId = UUID.randomUUID();
        Player player = offlinePlayer(playerId);
        List<GuildService.TrustedResult<List<ActiveAssignment>>> results = new ArrayList<>();

        service.trustedRecordProgress(
                operationId,
                player,
                TaskType.BREAK_BLOCK,
                Material.DIRT,
                null,
                null,
                Set.of(),
                null,
                1,
                (state, assignments) -> {
                    repository.recordMembershipCallerNoop(
                            operationId,
                            "cross-domain-test",
                            playerId,
                            "miner",
                            NOW
                    );
                    return true;
                },
                results::add
        );

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("operation_id_conflict");
        });
        assertCoreCachesInvalidated(playerId);
    }

    @Test
    void trustedProgressPreconditionConflictKeepsCallerIdAndDoesNotRetryRandomly()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment original = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(original));
        repository.updateAssignmentProgress(original.id(), 5);

        UUID operationId = UUID.randomUUID();
        Player player = offlinePlayer(playerId);
        List<GuildService.TrustedResult<List<ActiveAssignment>>> first = new ArrayList<>();
        service.trustedRecordProgress(
                operationId,
                player,
                TaskType.BREAK_BLOCK,
                Material.STONE,
                null,
                null,
                Set.of(),
                null,
                1,
                null,
                first::add
        );

        assertThat(first).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("progress_conflict");
        });
        assertThat(repository.assignments(playerId).getFirst().progress()).isEqualTo(5);
        assertCoreCachesInvalidated(playerId);

        String fingerprint = TrustedMutationFingerprint.assignmentProgress(
                playerId,
                TaskType.BREAK_BLOCK,
                Material.STONE,
                null,
                null,
                Set.of(),
                null,
                1
        );
        CallerOperationLookup<AssignmentProgressMutationResult> lookup =
                repository.lookupAssignmentProgressCallerOperation(operationId, fingerprint);
        assertThat(lookup.outcome()).isEqualTo(CallerOperationLookup.Outcome.REPLAYED);
        assertThat(lookup.result().outcome())
                .isEqualTo(AssignmentProgressMutationResult.Outcome.PRECONDITION_FAILED);

        AtomicInteger preflights = new AtomicInteger();
        List<GuildService.TrustedResult<List<ActiveAssignment>>> replay = new ArrayList<>();
        service.trustedRecordProgress(
                operationId,
                player,
                TaskType.BREAK_BLOCK,
                Material.STONE,
                null,
                null,
                Set.of(),
                null,
                1,
                (state, assignments) -> {
                    preflights.incrementAndGet();
                    throw new AssertionError("conflict replay must not run preflight");
                },
                replay::add
        );

        assertThat(replay).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("progress_conflict");
        });
        assertThat(preflights).hasValue(0);
        assertThat(repository.assignments(playerId).getFirst().progress()).isEqualTo(5);
    }

    @Test
    void trustedProgressOperationRaceReturnsOperationIdConflictAndInvalidatesWholeSnapshot()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment original = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(original));
        UUID operationId = UUID.randomUUID();
        Player player = offlinePlayer(playerId);
        List<GuildService.TrustedResult<List<ActiveAssignment>>> results = new ArrayList<>();

        service.trustedRecordProgress(
                operationId,
                player,
                TaskType.BREAK_BLOCK,
                Material.STONE,
                null,
                null,
                Set.of(),
                null,
                1,
                (state, assignments) -> {
                    repository.recordMembershipCallerNoop(
                            operationId,
                            "cross-domain-test",
                            playerId,
                            "miner",
                            NOW
                    );
                    return true;
                },
                results::add
        );

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("operation_id_conflict");
        });
        assertThat(repository.assignments(playerId).getFirst().progress()).isZero();
        assertCoreCachesInvalidated(playerId);
    }

    @Test
    void internalProgressConflictRetainsInitiatingEventForHydrationReplay()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment original = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(original));
        repository.updateAssignmentProgress(original.id(), 5);

        service.recordProgress(
                offlinePlayer(playerId),
                TaskType.BREAK_BLOCK,
                Material.STONE,
                null,
                1
        );

        assertThat(repository.assignments(playerId).getFirst().progress()).isEqualTo(5);
        assertCoreCachesInvalidated(playerId);
        assertThat(progressBuffer().hasPending(playerId)).isTrue();
    }

    @Test
    void internalProgressDuringHydrationWindowIsBufferedInsteadOfDropped()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment assignment = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();

        service.recordProgress(
                offlinePlayer(playerId),
                TaskType.BREAK_BLOCK,
                Material.STONE,
                null,
                1
        );

        assertThat(repository.assignments(playerId)).containsExactly(assignment);
        assertCoreCachesInvalidated(playerId);
        assertThat(progressBuffer().hasPending(playerId)).isTrue();
    }

    @Test
    void internalProgressDuringDirectMembershipMutationIsBufferedInsteadOfDropped()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment assignment = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(assignment));
        PlayerMutationGate mutationGate = membershipMutationGate();
        assertThat(mutationGate.tryBegin(playerId)).isTrue();

        service.recordProgress(
                offlinePlayer(playerId),
                TaskType.BREAK_BLOCK,
                Material.STONE,
                null,
                1
        );

        assertThat(repository.assignments(playerId)).containsExactly(assignment);
        assertThat(progressBuffer().hasPending(playerId)).isTrue();
        mutationGate.end(playerId);
        assertThat(progressBuffer().hasPending(playerId)).isTrue();
    }

    @Test
    void repeatedLostAcknowledgementRetainsTheOriginalInternalOperation()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment original = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(original));
        setPersistentTrustedMutationLostAcknowledgement(
                "ASSIGNMENT_PROGRESS_AFTER_COMMIT");

        service.recordProgress(
                offlinePlayer(playerId),
                TaskType.BREAK_BLOCK,
                Material.STONE,
                null,
                1
        );

        assertThat(repository.assignments(playerId).getFirst().progress()).isEqualTo(1);
        assertCoreCachesInvalidated(playerId);
        assertThat(mapField("pendingAssignmentProgressRecoveries"))
                .containsKey(playerId);
        assertThat(progressBuffer().hasPending(playerId)).isFalse();
        clearTrustedMutationFault();

        cache(repository.findPlayer(playerId), repository.assignments(playerId));
        Method resume = GuildService.class.getDeclaredMethod(
                "resumePendingAssignmentProgressRecovery", Player.class);
        resume.setAccessible(true);
        resume.invoke(service, offlinePlayer(playerId));

        assertThat(repository.assignments(playerId).getFirst().progress()).isEqualTo(1);
        assertThat(mapField("pendingAssignmentProgressRecoveries"))
                .doesNotContainKey(playerId);
        @SuppressWarnings("unchecked")
        List<ActiveAssignment> recovered = (List<ActiveAssignment>)
                mapField("assignmentCache").get(playerId);
        assertThat(recovered.getFirst().progress()).isEqualTo(1);
    }

    @Test
    void repeatedPlayerStateLostAcknowledgementInvalidatesTheWholeSnapshot()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment assignment = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(assignment));
        setPersistentTrustedMutationLostAcknowledgement("PLAYER_STATE_AFTER_COMMIT");
        List<GuildService.TrustedResult<PlayerGuildState>> results = new ArrayList<>();

        service.trustedSetGuildXp(
                UUID.randomUUID(),
                playerId,
                "Sam",
                100,
                false,
                null,
                results::add
        );

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("storage_error");
        });
        assertThat(repository.findPlayer(playerId).xp()).isEqualTo(100);
        assertCoreCachesInvalidated(playerId);
        clearTrustedMutationFault();
    }

    @Test
    void repeatedAssignmentSetLostAcknowledgementInvalidatesTheWholeSnapshot()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment assignment = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(assignment));
        setPersistentTrustedMutationLostAcknowledgement("PLAYER_STATE_AFTER_COMMIT");
        List<GuildService.TrustedResult<List<ActiveAssignment>>> results = new ArrayList<>();

        service.trustedClearAssignments(UUID.randomUUID(), playerId, results::add);

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("storage_error");
        });
        assertThat(repository.assignments(playerId)).isEmpty();
        assertCoreCachesInvalidated(playerId);
        clearTrustedMutationFault();
    }

    @Test
    void guildXpConflictInvalidatesWholeSnapshotAndDefersBufferedProgress()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment original = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(original));
        Player player = offlinePlayer(playerId);
        List<GuildService.TrustedResult<PlayerGuildState>> results = new ArrayList<>();

        service.trustedSetGuildXp(
                UUID.randomUUID(),
                playerId,
                "Sam",
                100,
                false,
                (state, newXp, newLevel) -> {
                    service.recordProgress(
                            player, TaskType.BREAK_BLOCK, Material.STONE, null, 1);
                    repository.setProgress(playerId, 25, 1, NOW);
                    return true;
                },
                results::add
        );

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("mutation_conflict");
        });
        assertThat(repository.findPlayer(playerId).xp()).isEqualTo(25);
        assertCoreCachesInvalidated(playerId);
        assertThat(progressBuffer().hasPending(playerId)).isTrue();
    }

    @Test
    void assignmentSetConflictInvalidatesWholeCachedSnapshot()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment original = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(original));
        repository.setProgress(playerId, 25, 1, NOW);
        List<GuildService.TrustedResult<List<ActiveAssignment>>> results = new ArrayList<>();

        service.trustedClearAssignments(UUID.randomUUID(), playerId, results::add);

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("mutation_conflict");
        });
        assertThat(repository.assignments(playerId)).containsExactly(original);
        assertCoreCachesInvalidated(playerId);
    }

    private TaskDefinition blockTask() {
        return new TaskDefinition(
                "stone",
                TaskType.BREAK_BLOCK,
                "Break stone",
                1,
                20,
                20,
                Set.of(Material.STONE),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of()
        );
    }

    private GuildCatalog catalog() {
        GuildDefinition guild = new GuildDefinition(
                "miner",
                "Mining",
                "Miner",
                Material.DIAMOND_PICKAXE,
                Map.of(1, 0, 2, 800),
                List.of(),
                List.of(blockTask()),
                List.of(),
                Map.of(),
                java.util.Set.of(),
                java.util.Set.of(),
                List.of(),
                new MannequinDefinition(
                        "Leader",
                        "",
                        "",
                        null,
                        org.bukkit.profile.PlayerTextures.SkinModel.CLASSIC,
                        null,
                        Map.of()
                )
        );
        return new GuildCatalog(
                Map.of("miner", guild),
                1,
                Duration.ofHours(24),
                4.5,
                Duration.ofSeconds(30),
                true,
                true,
                Duration.ofSeconds(5),
                List.of(2),
                5,
                0.5,
                Material.DIAMOND
        );
    }

    @SuppressWarnings("unchecked")
    private void cache(PlayerGuildState state, List<ActiveAssignment> assignments)
            throws Exception {
        mapField("stateCache").put(state.playerUuid(), state);
        mapField("assignmentCache").put(state.playerUuid(), List.copyOf(assignments));
        mapField("kitCooldownCache").put(
                state.playerUuid(), Map.of("starter", NOW.minusSeconds(30)));
        mapField("assignmentStreakCache").put(
                state.playerUuid(), AssignmentStreak.empty(
                        state.playerUuid(), state.guildId(), NOW));
    }

    private void assertCoreCachesInvalidated(UUID playerId) throws Exception {
        assertThat(mapField("stateCache")).doesNotContainKey(playerId);
        assertThat(mapField("assignmentCache")).doesNotContainKey(playerId);
        assertThat(mapField("kitCooldownCache")).doesNotContainKey(playerId);
        assertThat(mapField("assignmentStreakCache")).doesNotContainKey(playerId);
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, Object> mapField(String name) throws Exception {
        Field field = GuildService.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<UUID, Object>) field.get(service);
    }

    private AssignmentProgressBuffer progressBuffer() throws Exception {
        Field field = GuildService.class.getDeclaredField("assignmentProgressBuffer");
        field.setAccessible(true);
        return (AssignmentProgressBuffer) field.get(service);
    }

    private PlayerMutationGate membershipMutationGate() throws Exception {
        Field field = GuildService.class.getDeclaredField("membershipMutationGate");
        field.setAccessible(true);
        return (PlayerMutationGate) field.get(service);
    }

    private void setPersistentTrustedMutationLostAcknowledgement(String checkpointName)
            throws Exception {
        Class<?> injectorType = Class.forName(
                "ai.epic.guilds.storage.GuildRepository$TrustedMutationFaultInjector");
        Object injector = Proxy.newProxyInstance(
                injectorType.getClassLoader(),
                new Class<?>[] {injectorType},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("inject")
                            && arguments[0].toString().equals(checkpointName)) {
                        throw new SQLException("injected persistent lost acknowledgement");
                    }
                    return null;
                }
        );
        trustedMutationFaultSetter(injectorType).invoke(repository, injector);
    }

    private void clearTrustedMutationFault() throws Exception {
        Class<?> injectorType = Class.forName(
                "ai.epic.guilds.storage.GuildRepository$TrustedMutationFaultInjector");
        trustedMutationFaultSetter(injectorType).invoke(repository, new Object[] {null});
    }

    private Method trustedMutationFaultSetter(Class<?> injectorType) throws Exception {
        Method setter = GuildRepository.class.getDeclaredMethod(
                "setTrustedMutationFaultInjector", injectorType);
        setter.setAccessible(true);
        return setter;
    }

    private Player offlinePlayer(UUID playerId) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "isConnected", "isOnline" -> false;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "OfflinePlayer[" + playerId + "]";
                    default -> throw new AssertionError(
                            "Trusted Assignment-progress no-op touched Player#"
                                    + method.getName());
                }
        );
    }
}
