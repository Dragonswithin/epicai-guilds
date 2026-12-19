package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.MannequinDefinition;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.storage.GuildRepository;
import ai.epic.guilds.storage.MembershipMutation;
import ai.epic.guilds.storage.MembershipMutationResult;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Covers trusted join, switch and leave replay in {@code GuildService}: historical results survive
 * a rename and return before preflight, changed intent conflicts, an already-current switch
 * consumes its operation id, the membership gate is always released, and a committed snapshot
 * publishes without another read.
 */
class GuildServiceMembershipTrustedReplayTest {
    private static final Instant NOW = Instant.parse("2026-07-13T23:00:00Z");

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
                Clock.fixed(NOW.plusSeconds(120), ZoneOffset.UTC)
        );
        service.setCatalog(catalog());
        service.setEconomy(ai.epic.guilds.economy.TestEconomy.seedEconomy());
    }

    @AfterEach
    void closeRepository() {
        repository.close();
    }

    @Test
    void joinReplaySurvivesRenameAndReturnsHistoricalResultBeforePreflight() {
        UUID playerId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        String fingerprint = TrustedMutationFingerprint.membership(
                "join", playerId, "miner");
        repository.mutateMembershipForCaller(
                join(operationId, playerId, "Sam", "miner", NOW),
                fingerprint
        );
        repository.mutateMembership(MembershipMutation.leave(
                UUID.randomUUID(), playerId, "LaterName", "miner", NOW.plusSeconds(30)));

        ReplayProbe probe = new ReplayProbe(playerId, "RenamedSam");
        AtomicInteger preflights = new AtomicInteger();
        List<GuildService.TrustedResult<PlayerGuildState>> results = new ArrayList<>();

        service.trustedJoinGuild(
                operationId,
                probe.player(),
                "MINER",
                (state, target) -> {
                    preflights.incrementAndGet();
                    throw new AssertionError("replay must not run membership preflight");
                },
                results::add
        );

        assertHistoricalReplay(results, "miner", "Sam");
        assertThat(repository.findPlayer(playerId).hasGuild()).isFalse();
        assertReplayOnly(probe, preflights);
    }

    @Test
    void switchReplaySurvivesRenameAndReturnsHistoricalResultBeforePreflight() {
        UUID playerId = member("miner", "Sam");
        UUID operationId = UUID.randomUUID();
        String fingerprint = TrustedMutationFingerprint.membership(
                "switch", playerId, "builder");
        repository.mutateMembershipForCaller(
                MembershipMutation.switchGuild(
                        operationId,
                        playerId,
                        "Sam",
                        "miner",
                        "builder",
                        List.of(),
                        List.of(),
                        NOW,
                        NOW.plusSeconds(600),
                        NOW
                ),
                fingerprint
        );
        repository.mutateMembership(MembershipMutation.leave(
                UUID.randomUUID(), playerId, "LaterName", "builder", NOW.plusSeconds(30)));

        ReplayProbe probe = new ReplayProbe(playerId, "RenamedSam");
        AtomicInteger preflights = new AtomicInteger();
        List<GuildService.TrustedResult<PlayerGuildState>> results = new ArrayList<>();

        service.trustedSwitchGuild(
                operationId,
                probe.player(),
                "BUILDER",
                (state, target) -> {
                    preflights.incrementAndGet();
                    throw new AssertionError("replay must not run membership preflight");
                },
                results::add
        );

        assertHistoricalReplay(results, "builder", "Sam");
        assertThat(repository.findPlayer(playerId).hasGuild()).isFalse();
        assertReplayOnly(probe, preflights);
    }

    @Test
    void leaveReplaySurvivesRenameAndReturnsHistoricalResultBeforePreflight() {
        UUID playerId = member("miner", "Sam");
        UUID operationId = UUID.randomUUID();
        String fingerprint = TrustedMutationFingerprint.membership(
                "leave", playerId, null);
        repository.mutateMembershipForCaller(
                MembershipMutation.leave(operationId, playerId, "Sam", "miner", NOW),
                fingerprint
        );
        repository.mutateMembership(join(
                UUID.randomUUID(), playerId, "LaterName", "builder", NOW.plusSeconds(30)));

        ReplayProbe probe = new ReplayProbe(playerId, "RenamedSam");
        AtomicInteger preflights = new AtomicInteger();
        List<GuildService.TrustedResult<PlayerGuildState>> results = new ArrayList<>();

        service.trustedLeaveGuild(
                operationId,
                probe.player(),
                (state, target) -> {
                    preflights.incrementAndGet();
                    throw new AssertionError("replay must not run membership preflight");
                },
                results::add
        );

        assertHistoricalReplay(results, null, "Sam");
        assertThat(repository.findPlayer(playerId).guildId()).isEqualTo("builder");
        assertReplayOnly(probe, preflights);
    }

    @Test
    void changedActionOrTargetConflictsBeforePreflight() {
        UUID playerId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        repository.mutateMembershipForCaller(
                join(operationId, playerId, "Sam", "miner", NOW),
                TrustedMutationFingerprint.membership("join", playerId, "miner")
        );
        ReplayProbe probe = new ReplayProbe(playerId, "RenamedSam");
        AtomicInteger preflights = new AtomicInteger();
        List<GuildService.TrustedResult<PlayerGuildState>> changedTarget = new ArrayList<>();
        List<GuildService.TrustedResult<PlayerGuildState>> changedAction = new ArrayList<>();

        service.trustedJoinGuild(
                operationId,
                probe.player(),
                "builder",
                (state, target) -> preflights.incrementAndGet() > 0,
                changedTarget::add
        );
        service.trustedLeaveGuild(
                operationId,
                probe.player(),
                (state, target) -> preflights.incrementAndGet() > 0,
                changedAction::add
        );

        assertConflict(changedTarget);
        assertConflict(changedAction);
        assertReplayOnly(probe, preflights);
    }

    @Test
    void alreadyCurrentSwitchDurablyConsumesItsCallerOperationId() throws Exception {
        UUID playerId = member("miner", "Sam");
        repository.recordKitClaim(playerId, "miner", "starter", NOW.minusSeconds(30));
        AssignmentStreak storedStreak = new AssignmentStreak(
                playerId, "miner", 3, LocalDate.parse("2026-07-13"), NOW.minusSeconds(20));
        repository.saveAssignmentStreak(storedStreak);
        cacheMember(repository.findPlayer(playerId));
        UUID operationId = UUID.randomUUID();
        ReplayProbe probe = new ReplayProbe(playerId, "RenamedSam");
        AtomicInteger preflights = new AtomicInteger();
        List<GuildService.TrustedResult<PlayerGuildState>> first = new ArrayList<>();

        service.trustedSwitchGuild(
                operationId,
                probe.player(),
                "miner",
                (state, target) -> {
                    preflights.incrementAndGet();
                    return true;
                },
                first::add
        );

        assertThat(first).singleElement().satisfies(result -> {
            assertThat(result.success()).isTrue();
            assertThat(result.code()).isEqualTo("ok");
            assertThat(result.value().guildId()).isEqualTo("miner");
        });
        assertThat(preflights).hasValue(0);
        assertThat(mapField("kitCooldownCache").get(playerId))
                .isEqualTo(Map.of("starter", NOW.minusSeconds(30)));
        assertThat(mapField("assignmentStreakCache").get(playerId)).isEqualTo(storedStreak);
        assertThat(repository.lookupMembershipCallerOperation(
                operationId,
                TrustedMutationFingerprint.membership("switch", playerId, "miner")
        ).outcome()).isEqualTo(
                ai.epic.guilds.storage.CallerOperationLookup.Outcome.REPLAYED);

        repository.mutateMembership(MembershipMutation.leave(
                UUID.randomUUID(), playerId, "LaterName", "miner", NOW.plusSeconds(30)));
        List<GuildService.TrustedResult<PlayerGuildState>> replay = new ArrayList<>();
        service.trustedSwitchGuild(
                operationId,
                probe.player(),
                "miner",
                (state, target) -> {
                    throw new AssertionError("satisfied replay must not run preflight");
                },
                replay::add
        );

        assertHistoricalReplay(replay, "miner", "Sam");
        assertThat(repository.findPlayer(playerId).hasGuild()).isFalse();
    }

    @Test
    void listenerFailureAndCancellationBothReleaseMembershipGate() throws Exception {
        UUID playerId = member("miner", "Sam");
        cacheMember(repository.findPlayer(playerId));
        ReplayProbe probe = new ReplayProbe(playerId, "RenamedSam");
        AtomicInteger preflights = new AtomicInteger();
        List<GuildService.TrustedResult<PlayerGuildState>> failedListener = new ArrayList<>();
        List<GuildService.TrustedResult<PlayerGuildState>> firstCancellation = new ArrayList<>();
        List<GuildService.TrustedResult<PlayerGuildState>> secondCancellation = new ArrayList<>();

        service.trustedLeaveGuild(
                UUID.randomUUID(),
                probe.player(),
                (state, target) -> {
                    preflights.incrementAndGet();
                    throw new IllegalStateException("listener failed");
                },
                failedListener::add
        );
        service.trustedLeaveGuild(
                UUID.randomUUID(),
                probe.player(),
                (state, target) -> {
                    preflights.incrementAndGet();
                    return false;
                },
                firstCancellation::add
        );
        service.trustedLeaveGuild(
                UUID.randomUUID(),
                probe.player(),
                (state, target) -> {
                    preflights.incrementAndGet();
                    return false;
                },
                secondCancellation::add
        );

        assertThat(failedListener).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("event_error");
        });
        assertCancelled(firstCancellation);
        assertCancelled(secondCancellation);
        assertThat(preflights).hasValue(3);
        assertThat(probe.unexpectedCalls()).hasValue(0);
    }

    @Test
    void committedMembershipSnapshotPublishesWithoutAnotherStorageRead() throws Exception {
        UUID playerId = member("miner", "Sam");
        PlayerGuildState priorState = repository.findPlayer(playerId);
        Object priorAssignments = List.of("prior-assignment-sentinel");
        Object priorCooldowns = Map.of("prior-kit", NOW.minusSeconds(60));
        Object priorStreak = new AssignmentStreak(playerId, "miner", 3, null, NOW.minusSeconds(60));
        mapField("stateCache").put(playerId, priorState);
        mapField("assignmentCache").put(playerId, priorAssignments);
        mapField("kitCooldownCache").put(playerId, priorCooldowns);
        mapField("assignmentStreakCache").put(playerId, priorStreak);

        PlayerGuildState committedState = new PlayerGuildState(
                playerId,
                "ChangedName",
                "miner",
                priorState.xp() + 100,
                priorState.level(),
                priorState.joinedAt(),
                NOW,
                priorState.lastSwitchAt()
        );
        MembershipMutationResult committed = new MembershipMutationResult(
                MembershipMutationResult.Outcome.APPLIED,
                committedState,
                List.of(),
                Map.of("committed-kit", NOW),
                new AssignmentStreak(playerId, "miner", 4, null, NOW)
        );
        ReplayProbe probe = new ReplayProbe(playerId, "ChangedName");

        repository.close();
        Method publish = GuildService.class.getDeclaredMethod(
                "cacheCommittedMembership", Player.class, MembershipMutationResult.class);
        publish.setAccessible(true);
        publish.invoke(service, probe.player(), committed);

        assertThat(mapField("stateCache").get(playerId)).isSameAs(committedState);
        assertThat(mapField("assignmentCache").get(playerId)).isEqualTo(List.of());
        assertThat(mapField("kitCooldownCache").get(playerId))
                .isEqualTo(Map.of("committed-kit", NOW));
        assertThat(mapField("assignmentStreakCache").get(playerId))
                .isEqualTo(committed.assignmentStreak());
        assertThat(probe.unexpectedCalls()).hasValue(0);
    }

    private MembershipMutation join(
            UUID operationId,
            UUID playerId,
            String playerName,
            String guildId,
            Instant occurredAt
    ) {
        return MembershipMutation.join(
                operationId,
                playerId,
                playerName,
                guildId,
                List.of(),
                List.of(),
                occurredAt,
                occurredAt.plusSeconds(600),
                occurredAt
        );
    }

    private UUID member(String guildId, String playerName) {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, playerName, guildId, NOW.minusSeconds(60));
        return playerId;
    }

    private GuildCatalog catalog() {
        GuildDefinition guild = new GuildDefinition(
                "miner",
                "Mining",
                "Miner",
                Material.DIAMOND_PICKAXE,
                Map.of(1, 0, 2, 800, 3, 5_000, 4, 18_500, 5, 50_000),
                List.of(),
                List.of(),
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
                4,
                Duration.ofHours(24),
                4.5,
                Duration.ofSeconds(30),
                true,
                true,
                Duration.ofSeconds(5),
                List.of(2, 4, 6, 8),
                5,
                0.5D,
                Material.DIAMOND
        );
    }

    private void assertHistoricalReplay(
            List<GuildService.TrustedResult<PlayerGuildState>> results,
            String expectedGuildId,
            String expectedPlayerName
    ) {
        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isTrue();
            assertThat(result.code()).isEqualTo("replayed");
            assertThat(result.value().guildId()).isEqualTo(expectedGuildId);
            assertThat(result.value().playerName()).isEqualTo(expectedPlayerName);
        });
    }

    private void assertConflict(List<GuildService.TrustedResult<PlayerGuildState>> results) {
        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("operation_id_conflict");
        });
    }

    private void assertCancelled(List<GuildService.TrustedResult<PlayerGuildState>> results) {
        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("cancelled");
        });
    }

    private void assertReplayOnly(ReplayProbe probe, AtomicInteger preflights) {
        assertThat(preflights).hasValue(0);
        assertThat(probe.nameCalls()).hasValue(0);
        assertThat(probe.unexpectedCalls()).hasValue(0);
    }

    private void cacheMember(PlayerGuildState state) throws Exception {
        mapField("stateCache").put(state.playerUuid(), state);
        mapField("assignmentCache").put(state.playerUuid(), List.of());
        mapField("kitCooldownCache").put(state.playerUuid(), new HashMap<>());
        mapField("assignmentStreakCache").put(
                state.playerUuid(),
                AssignmentStreak.empty(state.playerUuid(), state.guildId(), NOW)
        );
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, Object> mapField(String name) throws Exception {
        Field field = GuildService.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<UUID, Object>) field.get(service);
    }

    private static final class ReplayProbe {
        private final AtomicInteger nameCalls = new AtomicInteger();
        private final AtomicInteger unexpectedCalls = new AtomicInteger();
        private final Player player;

        private ReplayProbe(UUID playerId, String playerName) {
            player = replayOnlyPlayer(playerId, playerName, nameCalls, unexpectedCalls);
        }

        private Player player() {
            return player;
        }

        private AtomicInteger nameCalls() {
            return nameCalls;
        }

        private AtomicInteger unexpectedCalls() {
            return unexpectedCalls;
        }

        private static Player replayOnlyPlayer(
                UUID playerId,
                String playerName,
                AtomicInteger nameCalls,
                AtomicInteger unexpectedCalls
        ) {
            return (Player) Proxy.newProxyInstance(
                    Player.class.getClassLoader(),
                    new Class<?>[] {Player.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "getUniqueId" -> playerId;
                        case "getName" -> {
                            nameCalls.incrementAndGet();
                            yield playerName;
                        }
                        case "isOnline" -> false;
                        case "equals" -> proxy == arguments[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> "ReplayOnlyPlayer[" + playerId + "]";
                        default -> {
                            unexpectedCalls.incrementAndGet();
                            throw new AssertionError(
                                    "Trusted membership replay touched Player#" + method.getName());
                        }
                    }
            );
        }
    }
}
