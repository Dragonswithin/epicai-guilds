package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.api.GuildApiResult;
import ai.epic.guilds.api.GuildApiResponse;
import ai.epic.guilds.api.GuildAssignmentProgressRequest;
import ai.epic.guilds.api.GuildAssignmentSnapshot;
import ai.epic.guilds.api.GuildMemberSnapshot;
import ai.epic.guilds.api.GuildPotionStockKey;
import ai.epic.guilds.api.GuildShopStockSnapshot;
import ai.epic.guilds.api.event.GuildAssignmentCompleteEvent;
import ai.epic.guilds.api.event.GuildAssignmentProgressEvent;
import ai.epic.guilds.api.event.GuildBoostUseCommittedEvent;
import ai.epic.guilds.api.event.GuildBoostUseEvent;
import ai.epic.guilds.api.event.GuildJoinEvent;
import ai.epic.guilds.api.event.GuildKitClaimCommittedEvent;
import ai.epic.guilds.api.event.GuildKitClaimEvent;
import ai.epic.guilds.api.event.GuildLeaveEvent;
import ai.epic.guilds.api.event.GuildShopStockChangeEvent;
import ai.epic.guilds.api.event.GuildShopStockChangedEvent;
import ai.epic.guilds.api.event.GuildSwitchEvent;
import ai.epic.guilds.api.event.GuildXpChangeEvent;
import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.BuffDefinition;
import ai.epic.guilds.domain.BuffType;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.KitDefinition;
import ai.epic.guilds.domain.MannequinDefinition;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import ai.epic.guilds.storage.AtomicBenefitReceipt;
import ai.epic.guilds.storage.GuildRepository;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Keyed;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Server;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionEffectTypeCategory;
import org.bukkit.potion.PotionType;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import sun.misc.Unsafe;

/**
 * Drives the public trusted API ({@code BukkitEpicAiGuildsApi}) against a real repository and a
 * stub registry: membership, Assignment, Kit, Boost, Guild XP and stock mutations commit once and
 * replay by operation id without a second publication.
 */
@ResourceLock("bukkit-server-singleton")
class BukkitEpicAiGuildsApiMutationIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-07-14T18:00:00Z");
    private static final Logger TEST_LOGGER = Logger.getLogger(
            BukkitEpicAiGuildsApiMutationIntegrationTest.class.getName());
    private static boolean registryAccessInstalled;

    static {
        TEST_LOGGER.setUseParentHandlers(false);
    }

    @TempDir
    File tempDir;

    private final Map<Class<?>, AtomicInteger> eventCounts = new ConcurrentHashMap<>();
    private final Map<UUID, Player> onlinePlayers = new ConcurrentHashMap<>();
    private GuildRepository repository;
    private GuildService service;
    private BukkitEpicAiGuildsApi api;
    private JavaPlugin plugin;
    private Server server;
    private Field bukkitServerField;
    private Object previousBukkitServer;

    @BeforeEach
    void setUp() throws Exception {
        installRegistryAccess();
        installBukkitServer();
        repository = new GuildRepository();
        repository.open(tempDir);
        plugin = testPlugin();
        service = new GuildService(
                repository,
                new MessageService(),
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
        service.setCatalog(catalog());
        service.setEconomy(ai.epic.guilds.economy.TestEconomy.seedEconomy());
        api = new BukkitEpicAiGuildsApi(plugin, service, null);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (repository != null) {
            repository.close();
        }
        if (bukkitServerField != null) {
            bukkitServerField.set(null, previousBukkitServer);
        }
    }

    @Test
    void publicMembershipApiCommitsOnceAndReplaySkipsTheCancellableEvent() {
        UUID playerId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        Player player = player(playerId, "Sam");
        onlinePlayers.put(playerId, player);
        cache(repository.getOrCreatePlayer(playerId, "Sam", NOW));
        List<GuildApiResponse<GuildMemberSnapshot>> responses = new ArrayList<>();

        api.joinGuild(operationId, player, "miner", "integration-test", responses::add);
        api.joinGuild(operationId, player, "miner", "retry-source", responses::add);

        assertThat(responses).hasSize(2);
        assertThat(responses.get(0).success()).isTrue();
        assertThat(responses.get(0).result().code()).isEqualTo("ok");
        assertThat(responses.get(1).success()).isTrue();
        assertThat(responses.get(1).result().code()).isEqualTo("replayed");
        assertThat(repository.findPlayer(playerId).guildId()).isEqualTo("miner");
        assertThat(eventCount(GuildJoinEvent.class)).isEqualTo(1);
    }

    @Test
    void concurrentPublicMembershipRetriesProduceOneCommitAndOneEvent() throws Exception {
        UUID playerId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        Player player = player(playerId, "Sam");
        onlinePlayers.put(playerId, player);
        cache(repository.getOrCreatePlayer(playerId, "Sam", NOW));
        ConcurrentLinkedQueue<GuildApiResponse<GuildMemberSnapshot>> responses =
                new ConcurrentLinkedQueue<>();
        CountDownLatch ready = new CountDownLatch(8);
        CountDownLatch start = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(8)) {
            var calls = new ArrayList<java.util.concurrent.Future<?>>();
            for (int index = 0; index < 8; index++) {
                calls.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    api.joinGuild(
                            operationId,
                            player,
                            "miner",
                            "concurrent-test",
                            responses::add
                    );
                    return null;
                }));
            }
            assertThat(ready.await(2, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (var call : calls) {
                call.get(5, TimeUnit.SECONDS);
            }
        }

        assertThat(responses).hasSize(8);
        assertThat(responses)
                .extracting(response -> response.result().code())
                .allMatch(code -> code.equals("ok")
                        || code.equals("replayed")
                        || code.equals("mutation_in_progress"));
        assertThat(responses)
                .extracting(response -> response.result().code())
                .contains("ok");
        assertThat(responses.stream()
                .filter(response -> response.result().code().equals("ok")))
                .hasSize(1);
        assertThat(repository.findPlayer(playerId).guildId()).isEqualTo("miner");
        assertThat(eventCount(GuildJoinEvent.class)).isEqualTo(1);

        List<GuildApiResponse<GuildMemberSnapshot>> settledRetry = new ArrayList<>();
        api.joinGuild(
                operationId,
                player,
                "miner",
                "settled-retry",
                settledRetry::add
        );
        assertThat(settledRetry).singleElement().satisfies(response -> {
            assertThat(response.success()).isTrue();
            assertThat(response.result().code()).isEqualTo("replayed");
        });
        assertThat(eventCount(GuildJoinEvent.class)).isEqualTo(1);
    }

    @Test
    void publicSwitchAndLeaveApisReplayHistoricalCommitsAndRejectChangedIntent() {
        UUID playerId = UUID.randomUUID();
        Player player = player(playerId, "Sam");
        onlinePlayers.put(playerId, player);
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(60));
        cache(repository.findPlayer(playerId));

        UUID switchOperationId = UUID.randomUUID();
        List<GuildApiResponse<GuildMemberSnapshot>> switchResponses = new ArrayList<>();
        api.switchGuild(
                switchOperationId,
                player,
                "builder",
                "integration-test",
                switchResponses::add
        );
        api.switchGuild(
                switchOperationId,
                player,
                "builder",
                "retry-source",
                switchResponses::add
        );
        api.switchGuild(
                switchOperationId,
                player,
                "miner",
                "changed-intent",
                switchResponses::add
        );

        assertThat(switchResponses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed", "operation_id_conflict");
        assertThat(repository.findPlayer(playerId).guildId()).isEqualTo("builder");
        assertThat(eventCount(GuildSwitchEvent.class)).isEqualTo(1);

        UUID leaveOperationId = UUID.randomUUID();
        List<GuildApiResponse<GuildMemberSnapshot>> leaveResponses = new ArrayList<>();
        api.leaveGuild(
                leaveOperationId,
                player,
                "integration-test",
                leaveResponses::add
        );
        api.leaveGuild(
                leaveOperationId,
                player,
                "retry-source",
                leaveResponses::add
        );

        assertThat(leaveResponses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed");
        assertThat(leaveResponses).allSatisfy(response ->
                assertThat(response.value().guildId()).isNull());
        assertThat(repository.findPlayer(playerId).hasGuild()).isFalse();
        assertThat(eventCount(GuildLeaveEvent.class)).isEqualTo(1);

        List<GuildApiResponse<GuildMemberSnapshot>> crossDomainConflict = new ArrayList<>();
        api.joinGuild(
                leaveOperationId,
                player,
                "miner",
                "changed-action",
                crossDomainConflict::add
        );
        assertThat(crossDomainConflict).singleElement().satisfies(response -> {
            assertThat(response.success()).isFalse();
            assertThat(response.result().code()).isEqualTo("operation_id_conflict");
        });
        assertThat(eventCount(GuildJoinEvent.class)).isZero();
        assertThat(repository.findPlayer(playerId).hasGuild()).isFalse();
    }

    @Test
    void everyPublicAssignmentSetOverloadReplaysExactResultsAndKeepsCacheCoherent() {
        UUID playerId = UUID.randomUUID();
        Player player = player(playerId, "Sam");
        onlinePlayers.put(playerId, player);
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        cache(repository.findPlayer(playerId));

        UUID playerRerollOperationId = UUID.randomUUID();
        List<GuildApiResponse<Collection<GuildAssignmentSnapshot>>> playerRerollResponses =
                new ArrayList<>();
        api.rerollAssignments(
                playerRerollOperationId,
                player,
                "integration-test",
                playerRerollResponses::add
        );
        api.rerollAssignments(
                playerRerollOperationId,
                player,
                "retry-source",
                playerRerollResponses::add
        );
        api.clearAssignments(
                playerRerollOperationId,
                player,
                "changed-action",
                playerRerollResponses::add
        );

        assertThat(playerRerollResponses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed", "operation_id_conflict");
        assertThat(playerRerollResponses.get(0).value())
                .isEqualTo(playerRerollResponses.get(1).value())
                .hasSize(1);
        assertAssignmentCacheMatchesRepository(playerId, 1);

        UUID playerClearOperationId = UUID.randomUUID();
        List<GuildApiResponse<Collection<GuildAssignmentSnapshot>>> playerClearResponses =
                new ArrayList<>();
        api.clearAssignments(
                playerClearOperationId,
                player,
                "integration-test",
                playerClearResponses::add
        );
        api.clearAssignments(
                playerClearOperationId,
                player,
                "retry-source",
                playerClearResponses::add
        );
        api.rerollAssignments(
                playerClearOperationId,
                player,
                "changed-action",
                playerClearResponses::add
        );

        assertThat(playerClearResponses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed", "operation_id_conflict");
        assertThat(playerClearResponses.get(0).value())
                .isEqualTo(playerClearResponses.get(1).value())
                .isEmpty();
        assertAssignmentCacheMatchesRepository(playerId, 0);

        UUID uuidRerollOperationId = UUID.randomUUID();
        List<GuildApiResponse<Collection<GuildAssignmentSnapshot>>> uuidRerollResponses =
                new ArrayList<>();
        api.rerollAssignments(
                uuidRerollOperationId,
                playerId,
                "integration-test",
                uuidRerollResponses::add
        );
        api.rerollAssignments(
                uuidRerollOperationId,
                playerId,
                "retry-source",
                uuidRerollResponses::add
        );
        api.clearAssignments(
                uuidRerollOperationId,
                playerId,
                "changed-action",
                uuidRerollResponses::add
        );

        assertThat(uuidRerollResponses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed", "operation_id_conflict");
        assertThat(uuidRerollResponses.get(0).value())
                .isEqualTo(uuidRerollResponses.get(1).value())
                .hasSize(1);
        assertAssignmentCacheMatchesRepository(playerId, 1);

        UUID uuidClearOperationId = UUID.randomUUID();
        List<GuildApiResponse<Collection<GuildAssignmentSnapshot>>> uuidClearResponses =
                new ArrayList<>();
        api.clearAssignments(
                uuidClearOperationId,
                playerId,
                "integration-test",
                uuidClearResponses::add
        );
        api.clearAssignments(
                uuidClearOperationId,
                playerId,
                "retry-source",
                uuidClearResponses::add
        );
        api.rerollAssignments(
                uuidClearOperationId,
                playerId,
                "changed-action",
                uuidClearResponses::add
        );

        assertThat(uuidClearResponses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed", "operation_id_conflict");
        assertThat(uuidClearResponses.get(0).value())
                .isEqualTo(uuidClearResponses.get(1).value())
                .isEmpty();
        assertAssignmentCacheMatchesRepository(playerId, 0);
        assertThat(eventCounts).as("Assignment reroll/clear has no public lifecycle event")
                .isEmpty();
    }

    @Test
    void publicAssignmentProgressApiCommitsOnceAndReplaysTheExactSnapshot() {
        UUID playerId = UUID.randomUUID();
        Player player = player(playerId, "Sam");
        onlinePlayers.put(playerId, player);
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment assignment = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plus(Duration.ofDays(1))
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(assignment));

        UUID operationId = UUID.randomUUID();
        GuildAssignmentProgressRequest request = new GuildAssignmentProgressRequest(
                TaskType.BREAK_BLOCK,
                Material.STONE,
                null,
                null,
                Set.of(),
                null,
                3
        );
        List<GuildApiResponse<java.util.Collection<GuildAssignmentSnapshot>>> responses =
                new ArrayList<>();
        api.recordAssignmentProgress(
                operationId,
                player,
                request,
                "integration-test",
                responses::add
        );
        api.recordAssignmentProgress(
                operationId,
                player,
                request,
                "retry-source",
                responses::add
        );
        api.recordAssignmentProgress(
                operationId,
                player,
                new GuildAssignmentProgressRequest(
                        TaskType.BREAK_BLOCK,
                        Material.STONE,
                        null,
                        null,
                        Set.of(),
                        null,
                        1
                ),
                "changed-intent",
                responses::add
        );

        assertThat(responses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed", "operation_id_conflict");
        assertThat(responses.get(0).value()).isEqualTo(responses.get(1).value());
        assertThat(responses.get(0).value()).singleElement().satisfies(snapshot -> {
            assertThat(snapshot.progress()).isEqualTo(3);
            assertThat(snapshot.complete()).isTrue();
        });
        assertThat(repository.assignments(playerId)).singleElement().satisfies(stored -> {
            assertThat(stored.progress()).isEqualTo(3);
            assertThat(stored.complete()).isTrue();
        });
        assertThat(eventCount(GuildAssignmentProgressEvent.class)).isEqualTo(1);
        assertThat(eventCount(GuildAssignmentCompleteEvent.class)).isEqualTo(1);
    }

    @Test
    void publicKitApiCrossesThePlayerBoundaryOnceThenReplaysWithoutPublication() {
        useLivePlayerService();
        UUID playerId = UUID.randomUUID();
        LivePlayerHarness livePlayer = livePlayer(playerId, "Sam");
        onlinePlayers.put(playerId, livePlayer.player());
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        repository.setProgress(playerId, 0, 1, NOW.minusSeconds(60));
        cache(repository.findPlayer(playerId));

        UUID operationId = UUID.randomUUID();
        List<GuildApiResponse<GuildApiResult>> responses = new ArrayList<>();
        api.claimKit(
                operationId,
                livePlayer.player(),
                "starter",
                "integration-test",
                responses::add
        );
        assertThat(responses).as("initial Kit callback").singleElement()
                .extracting(response -> response.result().code()).isEqualTo("ok");
        api.claimKit(
                operationId,
                livePlayer.player(),
                "STARTER",
                "retry-source",
                responses::add
        );
        api.claimKit(
                operationId,
                livePlayer.player(),
                "different-kit",
                "changed-intent",
                responses::add
        );

        assertThat(responses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed", "operation_id_conflict");
        AtomicBenefitReceipt receipt = repository.atomicBenefitReceipt(operationId);
        assertThat(receipt.state()).isEqualTo(AtomicBenefitReceipt.State.SETTLED);
        assertThat(repository.kitCooldowns(playerId, "miner"))
                .containsOnlyKeys("starter");
        assertThat(livePlayer.inventoryWrites()).isEqualTo(1);
        assertThat(livePlayer.saveCalls()).isEqualTo(1);
        assertThat(eventCount(GuildKitClaimEvent.class)).isEqualTo(1);
        assertThat(eventCount(GuildKitClaimCommittedEvent.class)).isEqualTo(1);
    }

    @Test
    void publicBoostApiAppliesAndCountsOneEffectThenReplaysWithoutPublication() {
        useLivePlayerService();
        UUID playerId = UUID.randomUUID();
        LivePlayerHarness livePlayer = livePlayer(playerId, "Sam");
        onlinePlayers.put(playerId, livePlayer.player());
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        repository.setProgress(playerId, 0, 1, NOW.minusSeconds(60));
        cache(repository.findPlayer(playerId));

        UUID operationId = UUID.randomUUID();
        List<GuildApiResponse<GuildApiResult>> responses = new ArrayList<>();
        api.activateBoost(
                operationId,
                livePlayer.player(),
                "haste",
                "integration-test",
                responses::add
        );
        assertThat(responses).as(
                        "initial Boost callback; receipt=%s, effectWrites=%s, saves=%s",
                        repository.atomicBenefitReceipt(operationId),
                        livePlayer.effectWrites(),
                        livePlayer.saveCalls()
                ).singleElement()
                .extracting(response -> response.result().code()).isEqualTo("ok");
        api.activateBoost(
                operationId,
                livePlayer.player(),
                "HASTE",
                "retry-source",
                responses::add
        );
        api.activateBoost(
                operationId,
                livePlayer.player(),
                "speed",
                "changed-intent",
                responses::add
        );

        assertThat(responses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed", "operation_id_conflict");
        AtomicBenefitReceipt receipt = repository.atomicBenefitReceipt(operationId);
        assertThat(receipt.state()).isEqualTo(AtomicBenefitReceipt.State.SETTLED);
        assertThat(repository.boostUses(playerId, "miner", receipt.boostDate()))
                .containsEntry("haste", 1);
        assertThat(livePlayer.effectWrites()).isEqualTo(1);
        assertThat(livePlayer.saveCalls()).isEqualTo(1);
        assertThat(eventCount(GuildBoostUseEvent.class)).isEqualTo(1);
        assertThat(eventCount(GuildBoostUseCommittedEvent.class)).isEqualTo(1);
    }

    @Test
    void everyPublicGuildXpOverloadReplaysConflictsAndPublishesOnlyCommittedAttempts() {
        UUID playerId = UUID.randomUUID();
        Player player = player(playerId, "Sam");
        onlinePlayers.put(playerId, player);
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(60));
        cache(repository.findPlayer(playerId));

        UUID playerSetOperationId = UUID.randomUUID();
        List<GuildApiResponse<GuildMemberSnapshot>> playerSetResponses = new ArrayList<>();
        api.setGuildXp(
                playerSetOperationId,
                player,
                125,
                "integration-test",
                playerSetResponses::add
        );
        api.setGuildXp(
                playerSetOperationId,
                player,
                125,
                "retry-source",
                playerSetResponses::add
        );
        api.setGuildXp(
                playerSetOperationId,
                player,
                126,
                "changed-intent",
                playerSetResponses::add
        );
        assertXpMutation(playerSetResponses, 125);
        assertThat(service.cachedState(player).xp()).isEqualTo(125);
        assertThat(eventCount(GuildXpChangeEvent.class)).isEqualTo(1);

        UUID uuidSetOperationId = UUID.randomUUID();
        List<GuildApiResponse<GuildMemberSnapshot>> uuidSetResponses = new ArrayList<>();
        api.setGuildXp(
                uuidSetOperationId,
                playerId,
                "Renamed Sam",
                175,
                "integration-test",
                uuidSetResponses::add
        );
        api.setGuildXp(
                uuidSetOperationId,
                playerId,
                "Ignored Replay Name",
                175,
                "retry-source",
                uuidSetResponses::add
        );
        api.setGuildXp(
                uuidSetOperationId,
                playerId,
                "Changed Intent Name",
                176,
                "changed-intent",
                uuidSetResponses::add
        );
        assertXpMutation(uuidSetResponses, 175);
        assertThat(repository.findPlayer(playerId).playerName()).isEqualTo("Renamed Sam");
        assertThat(service.cachedState(player).xp()).isEqualTo(175);
        assertThat(eventCount(GuildXpChangeEvent.class)).isEqualTo(2);

        UUID playerAddOperationId = UUID.randomUUID();
        List<GuildApiResponse<GuildMemberSnapshot>> playerAddResponses = new ArrayList<>();
        api.addGuildXp(
                playerAddOperationId,
                player,
                25,
                "integration-test",
                playerAddResponses::add
        );
        api.addGuildXp(
                playerAddOperationId,
                player,
                25,
                "retry-source",
                playerAddResponses::add
        );
        api.addGuildXp(
                playerAddOperationId,
                player,
                26,
                "changed-intent",
                playerAddResponses::add
        );
        assertXpMutation(playerAddResponses, 200);
        assertThat(service.cachedState(player).xp()).isEqualTo(200);
        assertThat(eventCount(GuildXpChangeEvent.class)).isEqualTo(3);

        UUID uuidAddOperationId = UUID.randomUUID();
        List<GuildApiResponse<GuildMemberSnapshot>> uuidAddResponses = new ArrayList<>();
        api.addGuildXp(
                uuidAddOperationId,
                playerId,
                "Renamed Again",
                -50,
                "integration-test",
                uuidAddResponses::add
        );
        api.addGuildXp(
                uuidAddOperationId,
                playerId,
                "Ignored Replay Name",
                -50,
                "retry-source",
                uuidAddResponses::add
        );
        api.addGuildXp(
                uuidAddOperationId,
                playerId,
                "Changed Intent Name",
                -51,
                "changed-intent",
                uuidAddResponses::add
        );
        assertXpMutation(uuidAddResponses, 150);
        assertThat(repository.findPlayer(playerId).playerName()).isEqualTo("Renamed Again");
        assertThat(service.cachedState(player).xp()).isEqualTo(150);
        assertThat(eventCount(GuildXpChangeEvent.class)).isEqualTo(4);

        ActiveAssignment beforePlayerReset = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(30),
                NOW.plus(Duration.ofDays(1))
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(beforePlayerReset));
        UUID otherPlayerId = UUID.randomUUID();
        Player otherPlayer = player(otherPlayerId, "Alex");

        UUID playerResetOperationId = UUID.randomUUID();
        List<GuildApiResponse<GuildMemberSnapshot>> playerResetResponses = new ArrayList<>();
        api.resetGuildProgress(
                playerResetOperationId,
                player,
                "integration-test",
                playerResetResponses::add
        );
        api.resetGuildProgress(
                playerResetOperationId,
                player,
                "retry-source",
                playerResetResponses::add
        );
        api.resetGuildProgress(
                playerResetOperationId,
                otherPlayer,
                "changed-player",
                playerResetResponses::add
        );
        assertXpMutation(playerResetResponses, 0);
        assertThat(service.cachedState(player).xp()).isZero();
        assertAssignmentCacheMatchesRepository(playerId, 0);
        assertThat(eventCount(GuildXpChangeEvent.class)).isEqualTo(5);

        repository.setProgress(playerId, 225, 2, NOW.minusSeconds(10));
        ActiveAssignment beforeUuidReset = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(5),
                NOW.plus(Duration.ofDays(1))
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(beforeUuidReset));

        UUID uuidResetOperationId = UUID.randomUUID();
        List<GuildApiResponse<GuildMemberSnapshot>> uuidResetResponses = new ArrayList<>();
        api.resetGuildProgress(
                uuidResetOperationId,
                playerId,
                "Sam From UUID",
                "integration-test",
                uuidResetResponses::add
        );
        api.resetGuildProgress(
                uuidResetOperationId,
                playerId,
                "Ignored Replay Name",
                "retry-source",
                uuidResetResponses::add
        );
        api.resetGuildProgress(
                uuidResetOperationId,
                otherPlayerId,
                "Alex",
                "changed-player",
                uuidResetResponses::add
        );
        assertXpMutation(uuidResetResponses, 0);
        assertThat(repository.findPlayer(playerId).playerName()).isEqualTo("Sam From UUID");
        assertThat(service.cachedState(player).xp()).isZero();
        assertAssignmentCacheMatchesRepository(playerId, 0);
        assertThat(eventCount(GuildXpChangeEvent.class)).isEqualTo(6);
    }

    private void assertXpMutation(
            List<GuildApiResponse<GuildMemberSnapshot>> responses,
            int expectedXp
    ) {
        assertThat(responses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed", "operation_id_conflict");
        assertThat(responses.get(0).value()).isEqualTo(responses.get(1).value());
        assertThat(responses.get(0).value().guildXp()).isEqualTo(expectedXp);
        assertThat(responses.get(2).success()).isFalse();
    }

    @Test
    void everyPublicStockMutationHandlesMaterialAndPotionReplayAtMostOnce() {
        GuildPotionStockKey healing = new GuildPotionStockKey(
                Material.POTION, PotionType.HEALING);

        UUID addOperationId = UUID.randomUUID();
        List<GuildApiResponse<GuildShopStockSnapshot>> addResponses = new ArrayList<>();
        api.addGuildShopStock(
                addOperationId,
                "miner",
                Map.of(Material.STONE, 10),
                Map.of(healing, 4),
                "integration-test",
                addResponses::add
        );
        api.addGuildShopStock(
                addOperationId,
                "miner",
                Map.of(Material.STONE, 10),
                Map.of(healing, 4),
                "retry-source",
                addResponses::add
        );
        api.addGuildShopStock(
                addOperationId,
                "miner",
                Map.of(Material.STONE, 11),
                Map.of(healing, 4),
                "changed-intent",
                addResponses::add
        );
        assertThat(addResponses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed", "operation_id_conflict");
        assertStock("miner", Material.STONE, 10, healing, 4);

        UUID removeOperationId = UUID.randomUUID();
        List<GuildApiResponse<GuildShopStockSnapshot>> removeResponses = new ArrayList<>();
        api.removeGuildShopStock(
                removeOperationId,
                "miner",
                Map.of(Material.STONE, 3),
                Map.of(healing, 1),
                "integration-test",
                removeResponses::add
        );
        api.removeGuildShopStock(
                removeOperationId,
                "miner",
                Map.of(Material.STONE, 3),
                Map.of(healing, 1),
                "retry-source",
                removeResponses::add
        );
        assertThat(removeResponses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed");
        assertStock("miner", Material.STONE, 7, healing, 3);

        UUID setOperationId = UUID.randomUUID();
        List<GuildApiResponse<GuildShopStockSnapshot>> setResponses = new ArrayList<>();
        api.setGuildShopStock(
                setOperationId,
                "miner",
                Map.of(Material.STONE, 2),
                Map.of(healing, 2),
                "integration-test",
                setResponses::add
        );
        api.setGuildShopStock(
                setOperationId,
                "miner",
                Map.of(Material.STONE, 2),
                Map.of(healing, 2),
                "retry-source",
                setResponses::add
        );
        assertThat(setResponses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed");
        assertStock("miner", Material.STONE, 2, healing, 2);

        UUID clearGuildOperationId = UUID.randomUUID();
        List<GuildApiResponse<GuildShopStockSnapshot>> clearGuildResponses =
                new ArrayList<>();
        api.clearGuildShopStock(
                clearGuildOperationId,
                "miner",
                "integration-test",
                clearGuildResponses::add
        );
        api.clearGuildShopStock(
                clearGuildOperationId,
                "miner",
                "retry-source",
                clearGuildResponses::add
        );
        assertThat(clearGuildResponses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed");
        assertThat(repository.guildStock("miner")).isEmpty();
        assertThat(repository.guildPotionStock("miner")).isEmpty();

        UUID builderAddOperationId = UUID.randomUUID();
        List<GuildApiResponse<GuildShopStockSnapshot>> builderAddResponses =
                new ArrayList<>();
        api.addGuildShopStock(
                builderAddOperationId,
                "builder",
                Map.of(Material.COBBLESTONE, 5),
                Map.of(healing, 1),
                "integration-test",
                builderAddResponses::add
        );
        assertThat(builderAddResponses).extracting(response -> response.result().code())
                .containsExactly("ok");

        UUID clearAllOperationId = UUID.randomUUID();
        List<GuildApiResponse<GuildApiResult>> clearAllResponses = new ArrayList<>();
        api.clearAllGuildShopStock(
                clearAllOperationId,
                "integration-test",
                clearAllResponses::add
        );
        api.clearAllGuildShopStock(
                clearAllOperationId,
                "retry-source",
                clearAllResponses::add
        );
        assertThat(clearAllResponses).extracting(response -> response.result().code())
                .containsExactly("ok", "replayed");
        assertThat(repository.guildStock("builder")).isEmpty();
        assertThat(repository.guildPotionStock("builder")).isEmpty();

        assertThat(eventCount(GuildShopStockChangeEvent.class)).isEqualTo(6);
        assertThat(eventCount(GuildShopStockChangedEvent.class)).isEqualTo(6);
    }

    @Test
    void aClaimedKitIsSettledInTheSameSessionAndHoldsBackNoMembershipChange() {
        useLivePlayerService();
        UUID playerId = UUID.randomUUID();
        LivePlayerHarness livePlayer = livePlayer(playerId, "Sam");
        member(playerId, livePlayer);
        UUID operationId = UUID.randomUUID();
        List<GuildApiResponse<GuildApiResult>> responses = new ArrayList<>();

        api.claimKit(operationId, livePlayer.player(), "starter", "settle-test", responses::add);

        assertSettledInSession(playerId, operationId, responses);
    }

    @Test
    void anActivatedBoostIsSettledInTheSameSessionAndHoldsBackNoMembershipChange() {
        useLivePlayerService();
        UUID playerId = UUID.randomUUID();
        LivePlayerHarness livePlayer = livePlayer(playerId, "Sam");
        member(playerId, livePlayer);
        UUID operationId = UUID.randomUUID();
        List<GuildApiResponse<GuildApiResult>> responses = new ArrayList<>();

        api.activateBoost(operationId, livePlayer.player(), "haste", "settle-test", responses::add);

        assertSettledInSession(playerId, operationId, responses);
    }

    @Test
    void aBenefitWhosePlayerDataSaveFailedIsNeitherCommittedNorSettledInSession() {
        useLivePlayerService();
        UUID playerId = UUID.randomUUID();
        LivePlayerHarness livePlayer = livePlayer(playerId, "Sam");
        member(playerId, livePlayer);
        livePlayer.failSaves();
        UUID operationId = UUID.randomUUID();

        api.claimKit(operationId, livePlayer.player(), "starter", "settle-test", ignored -> {
        });

        AtomicBenefitReceipt receipt = repository.atomicBenefitReceipt(operationId);
        assertThat(receipt.state()).as("left for the next login's recovery")
                .isNotIn(AtomicBenefitReceipt.State.COMMITTED, AtomicBenefitReceipt.State.SETTLED);
        assertThat(receipt.playerDataAmbiguous()).isTrue();
        assertThat(AtomicBenefitRecoveryPolicy.decide(
                AtomicBenefitRecoveryPolicy.Context.FRESH_JOIN, receipt.playerSequence(), receipt))
                .isEqualTo(AtomicBenefitRecoveryPolicy.Action.QUARANTINE);
    }

    @Test
    void aCrashBetweenCommitAndTheInSessionSettleIsSettledOnceAtTheNextLogin() {
        useLivePlayerService();
        UUID playerId = UUID.randomUUID();
        LivePlayerHarness livePlayer = livePlayer(playerId, "Sam");
        member(playerId, livePlayer);
        UUID operationId = UUID.randomUUID();
        api.claimKit(operationId, livePlayer.player(), "starter", "settle-test", ignored -> {
        });
        AtomicBenefitReceipt settled = repository.atomicBenefitReceipt(operationId);

        // Had the server stopped before the in-session settle, the receipt would be committed
        // with its watermark saved: the next login settles it once and applies nothing again.
        AtomicBenefitReceipt committedBeforeCrash = new AtomicBenefitReceipt(
                settled.operationId(), settled.playerSequence(), settled.kind(), AtomicBenefitReceipt.State.COMMITTED,
                settled.playerId(), settled.guildId(), settled.subject(), settled.variant(),
                settled.requestFingerprint(), settled.payload(), settled.requiredLevel(), settled.kitCooldownSeconds(),
                settled.boostDate(), settled.boostMaxUses(), settled.shopQuantity(), settled.shopPrice(),
                settled.shopCurrency(), settled.resultCount(), false, settled.preparedAt(), settled.applyingAt(),
                settled.appliedAt(), settled.committedAt(), null, null, null);
        assertThat(AtomicBenefitRecoveryPolicy.decide(
                AtomicBenefitRecoveryPolicy.Context.FRESH_JOIN, settled.playerSequence(), committedBeforeCrash))
                .isEqualTo(AtomicBenefitRecoveryPolicy.Action.SETTLE_LOAD);
    }

    private void assertSettledInSession(
            UUID playerId,
            UUID operationId,
            List<GuildApiResponse<GuildApiResult>> responses
    ) {
        assertThat(responses).singleElement().extracting(response -> response.result().code()).isEqualTo("ok");
        AtomicBenefitReceipt settled = repository.atomicBenefitReceipt(operationId);
        assertThat(settled.state()).as("settled in this session").isEqualTo(AtomicBenefitReceipt.State.SETTLED);

        // Settling again changes nothing, and a settled receipt is only loaded at the next login.
        AtomicBenefitReceipt again = repository.settleAtomicBenefitReceipt(operationId, NOW.plusSeconds(60));
        assertThat(again.state()).isEqualTo(AtomicBenefitReceipt.State.SETTLED);
        assertThat(again.settledAt()).isEqualTo(settled.settledAt());
        assertThat(AtomicBenefitRecoveryPolicy.decide(
                AtomicBenefitRecoveryPolicy.Context.FRESH_JOIN, 0L, again))
                .isEqualTo(AtomicBenefitRecoveryPolicy.Action.LOAD);

        assertThat(leave(playerId).committed()).as("a membership change right after").isTrue();
    }

    private void member(UUID playerId, LivePlayerHarness livePlayer) {
        onlinePlayers.put(playerId, livePlayer.player());
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        repository.setProgress(playerId, 0, 1, NOW.minusSeconds(60));
        cache(repository.findPlayer(playerId));
    }

    private ai.epic.guilds.storage.MembershipMutationResult leave(UUID playerId) {
        return repository.mutateMembership(ai.epic.guilds.storage.MembershipMutation.leave(
                UUID.randomUUID(), playerId, "Sam", "miner", NOW.plusSeconds(5)));
    }

    private int eventCount(Class<? extends Event> type) {
        AtomicInteger count = eventCounts.get(type);
        return count == null ? 0 : count.get();
    }

    private void assertStock(
            String guildId,
            Material material,
            int materialAmount,
            GuildPotionStockKey potion,
            int potionAmount
    ) {
        assertThat(repository.guildStock(guildId))
                .containsExactly(Map.entry(material, materialAmount));
        assertThat(repository.guildPotionStock(guildId)).singleElement().satisfies(entry -> {
            assertThat(entry.material()).isEqualTo(potion.material());
            assertThat(entry.potionType()).isEqualTo(potion.potionType());
            assertThat(entry.amount()).isEqualTo(potionAmount);
        });
    }

    @SuppressWarnings("unchecked")
    private void assertAssignmentCacheMatchesRepository(UUID playerId, int expectedSize) {
        try {
            List<ActiveAssignment> stored = repository.assignments(playerId);
            Object cachedValue = mapField("assignmentCache").get(playerId);
            assertThat(stored).hasSize(expectedSize);
            assertThat(cachedValue).isInstanceOf(List.class);
            assertThat((List<ActiveAssignment>) cachedValue).containsExactlyElementsOf(stored);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError("could not inspect the authoritative Assignment cache", ex);
        }
    }

    private void cache(PlayerGuildState state) {
        cache(state, List.of());
    }

    @SuppressWarnings("unchecked")
    private void cache(PlayerGuildState state, List<ActiveAssignment> assignments) {
        try {
            mapField("stateCache").put(state.playerUuid(), state);
            mapField("assignmentCache").put(state.playerUuid(), List.copyOf(assignments));
            mapField("kitCooldownCache").put(state.playerUuid(), new HashMap<>());
            mapField("assignmentStreakCache").put(
                    state.playerUuid(),
                    AssignmentStreak.empty(state.playerUuid(), state.guildId(), NOW)
            );
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError("could not seed the authoritative service cache", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, Object> mapField(String name) throws ReflectiveOperationException {
        Field field = GuildService.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<UUID, Object>) field.get(service);
    }

    private static synchronized void installRegistryAccess() throws Exception {
        if (registryAccessInstalled) {
            return;
        }
        RegistryAccess access = new TestRegistryAccess();

        Class<?> holder = Class.forName("io.papermc.paper.registry.RegistryAccessHolder");
        Field instance = holder.getDeclaredField("INSTANCE");
        Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Unsafe unsafe = (Unsafe) unsafeField.get(null);
        unsafe.putObjectVolatile(
                unsafe.staticFieldBase(instance),
                unsafe.staticFieldOffset(instance),
                Optional.of(access)
        );
        registryAccessInstalled = true;
    }

    private static NamespacedKey registryKey(Object value) {
        if (value instanceof NamespacedKey key) {
            return key;
        }
        return value == null ? null : NamespacedKey.fromString(value.toString());
    }

    private void installBukkitServer() throws Exception {
        BukkitTask task = (BukkitTask) Proxy.newProxyInstance(
                BukkitTask.class.getClassLoader(),
                new Class<?>[] {BukkitTask.class},
                (proxy, method, arguments) -> defaultValue(method.getReturnType())
        );
        BukkitScheduler scheduler = (BukkitScheduler) Proxy.newProxyInstance(
                BukkitScheduler.class.getClassLoader(),
                new Class<?>[] {BukkitScheduler.class},
                (proxy, method, arguments) -> {
                    if (method.getName().startsWith("runTask") && arguments != null) {
                        for (Object argument : arguments) {
                            if (argument instanceof Runnable runnable) {
                                runnable.run();
                                return task;
                            }
                        }
                    }
                    return defaultValue(method.getReturnType());
                }
        );
        PluginManager pluginManager = (PluginManager) Proxy.newProxyInstance(
                PluginManager.class.getClassLoader(),
                new Class<?>[] {PluginManager.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("callEvent")) {
                        Event event = (Event) arguments[0];
                        eventCounts.computeIfAbsent(
                                event.getClass(), ignored -> new AtomicInteger()).incrementAndGet();
                        return null;
                    }
                    return defaultValue(method.getReturnType());
                }
        );
        server = (Server) Proxy.newProxyInstance(
                Server.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "isPrimaryThread" -> true;
                    case "getScheduler" -> scheduler;
                    case "getPluginManager" -> pluginManager;
                    case "getPlayer" -> arguments != null
                            && arguments.length == 1
                            && arguments[0] instanceof UUID playerId
                            ? onlinePlayers.get(playerId)
                            : null;
                    case "getOnlinePlayers" -> List.copyOf(onlinePlayers.values());
                    case "getLogger" -> TEST_LOGGER;
                    case "getName" -> "TestServer";
                    case "getVersion", "getBukkitVersion", "getMinecraftVersion" -> "test";
                    default -> defaultValue(method.getReturnType());
                }
        );
        bukkitServerField = Bukkit.class.getDeclaredField("server");
        bukkitServerField.setAccessible(true);
        previousBukkitServer = bukkitServerField.get(null);
        bukkitServerField.set(null, server);
    }

    private JavaPlugin testPlugin() throws Exception {
        Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        Unsafe unsafe = (Unsafe) field.get(null);
        TestPlugin result = (TestPlugin) unsafe.allocateInstance(TestPlugin.class);
        setJavaPluginField(result, "server", server);
        setJavaPluginField(result, "isEnabled", true);
        setJavaPluginField(result, "logger", TEST_LOGGER);
        PluginMeta metadata = (PluginMeta) Proxy.newProxyInstance(
                PluginMeta.class.getClassLoader(),
                new Class<?>[] {PluginMeta.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getName" -> "EpicAI-Guilds";
                    case "namespace" -> "epicai-guilds";
                    case "getVersion" -> "test";
                    default -> defaultValue(method.getReturnType());
                }
        );
        setJavaPluginField(result, "pluginMeta", metadata);
        return result;
    }

    private void setJavaPluginField(JavaPlugin target, String name, Object value)
            throws ReflectiveOperationException {
        Field field = JavaPlugin.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private Player player(UUID playerId, String playerName) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "getName" -> playerName;
                    case "isConnected", "isOnline" -> false;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "Player[" + playerName + "]";
                    default -> defaultValue(method.getReturnType());
                }
        );
    }

    private void useLivePlayerService() {
        service = new GuildService(
                plugin,
                repository,
                null,
                new MessageService(),
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
        service.setCatalog(catalog());
        service.setEconomy(ai.epic.guilds.economy.TestEconomy.seedEconomy());
        api = new BukkitEpicAiGuildsApi(plugin, service, null);
    }

    private LivePlayerHarness livePlayer(UUID playerId, String playerName) {
        return new LivePlayerHarness(playerId, playerName);
    }

    private TaskDefinition blockTask() {
        return new TaskDefinition(
                "stone",
                TaskType.BREAK_BLOCK,
                "Break stone",
                1,
                3,
                20,
                Set.of(Material.STONE),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of()
        );
    }

    private GuildCatalog catalog() {
        GuildDefinition miner = new GuildDefinition(
                "miner",
                "Mining",
                "Miner",
                Material.DIAMOND_PICKAXE,
                Map.of(1, 0, 2, 100, 3, 500),
                List.of(),
                List.of(blockTask()),
                List.of(),
                Map.of("starter", new KitDefinition(
                        "starter",
                        "Starter",
                        1,
                        Duration.ofHours(1),
                        List.of()
                )),
                java.util.Set.of(Material.BEEF),
                java.util.Set.of(),
                List.of(new BuffDefinition(
                        1,
                        BuffType.POTION,
                        "haste",
                        0,
                        0D,
                        Duration.ofMinutes(1),
                        2
                )),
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
        GuildDefinition builder = new GuildDefinition(
                "builder",
                "Building",
                "Builder",
                Material.BRICKS,
                Map.of(1, 0, 2, 100, 3, 500),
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
                Map.of("miner", miner, "builder", builder),
                1,
                Duration.ofHours(24),
                4.5,
                Duration.ofSeconds(30),
                false,
                false,
                Duration.ofSeconds(5),
                List.of(2),
                5,
                0.5,
                Material.DIAMOND
        );
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0F;
        }
        if (type == double.class) {
            return 0D;
        }
        return null;
    }

    private static ItemStack[] copyContents(ItemStack[] source) {
        ItemStack[] copy = new ItemStack[source.length];
        for (int index = 0; index < source.length; index++) {
            copy[index] = source[index] == null ? null : source[index].clone();
        }
        return copy;
    }

    private static final class TestRegistryAccess implements RegistryAccess {
        private final Map<NamespacedKey, PotionEffectType> effects =
                new ConcurrentHashMap<>();
        private final Map<NamespacedKey, Sound> sounds = new ConcurrentHashMap<>();
        private Registry<?> effectRegistry;
        private Registry<?> soundRegistry;
        private Registry<?> emptyRegistry;

        @Override
        public <T extends Keyed> Registry<T> getRegistry(Class<T> type) {
            if (type == PotionEffectType.class) {
                return effectRegistry();
            }
            if (type == Sound.class) {
                return soundRegistry();
            }
            return emptyRegistry();
        }

        @Override
        public <T extends Keyed> Registry<T> getRegistry(RegistryKey<T> key) {
            if (key.equals(RegistryKey.MOB_EFFECT)) {
                return effectRegistry();
            }
            if (key.equals(RegistryKey.SOUND_EVENT)) {
                return soundRegistry();
            }
            return emptyRegistry();
        }

        @SuppressWarnings("unchecked")
        private synchronized <T extends Keyed> Registry<T> effectRegistry() {
            if (effectRegistry == null) {
                effectRegistry = registry(
                        effects,
                        this::effect,
                        "AtomicIntegrationPotionRegistry"
                );
            }
            return (Registry<T>) effectRegistry;
        }

        private PotionEffectType effect(NamespacedKey key) {
            PotionEffectType existing = effects.get(key);
            if (existing != null) {
                return existing;
            }
            PotionEffectType created = new TestPotionEffectType(key);
            PotionEffectType raced = effects.putIfAbsent(key, created);
            return raced == null ? created : raced;
        }

        @SuppressWarnings("unchecked")
        private synchronized <T extends Keyed> Registry<T> soundRegistry() {
            if (soundRegistry == null) {
                soundRegistry = registry(
                        sounds,
                        key -> sounds.computeIfAbsent(key, TestRegistryAccess::sound),
                        "AtomicIntegrationSoundRegistry"
                );
            }
            return (Registry<T>) soundRegistry;
        }

        @SuppressWarnings("unchecked")
        private synchronized <T extends Keyed> Registry<T> emptyRegistry() {
            if (emptyRegistry == null) {
                emptyRegistry = registry(
                        Map.of(),
                        ignored -> null,
                        "AtomicIntegrationEmptyRegistry"
                );
            }
            return (Registry<T>) emptyRegistry;
        }

        private Registry<?> registry(
                Map<NamespacedKey, ? extends Keyed> values,
                Function<NamespacedKey, ? extends Keyed> resolver,
                String name
        ) {
            return (Registry<?>) Proxy.newProxyInstance(
                    Registry.class.getClassLoader(),
                    new Class<?>[] {Registry.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "get", "getOrThrow", "match" -> resolver.apply(registryKey(
                                arguments == null ? null : arguments[0]));
                        case "getKey" -> ((Keyed) arguments[0]).getKey();
                        case "iterator" -> values.values().iterator();
                        case "stream" -> values.values().stream();
                        case "keyStream" -> values.keySet().stream();
                        case "size" -> values.size();
                        case "hasTag" -> false;
                        case "getTags" -> List.of();
                        case "equals" -> proxy == arguments[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> name;
                        default -> defaultValue(method.getReturnType());
                    }
            );
        }

        private static Sound sound(NamespacedKey key) {
            return (Sound) Proxy.newProxyInstance(
                    Sound.class.getClassLoader(),
                    new Class<?>[] {Sound.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "getKey", "key" -> key;
                        case "name" -> key.getKey().toUpperCase(java.util.Locale.ROOT);
                        case "ordinal" -> 0;
                        case "compareTo" -> proxy == arguments[0] ? 0 : -1;
                        case "equals" -> proxy == arguments[0];
                        case "hashCode" -> key.hashCode();
                        case "toString" -> key.asString();
                        default -> defaultValue(method.getReturnType());
                    }
            );
        }
    }

    private static final class TestPotionEffectType extends PotionEffectType {
        private final NamespacedKey key;

        private TestPotionEffectType(NamespacedKey key) {
            this.key = key;
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }

        @Override
        public PotionEffect createEffect(int duration, int amplifier) {
            return new PotionEffect(this, duration, amplifier);
        }

        @Override
        public boolean isInstant() {
            return false;
        }

        @Override
        public PotionEffectTypeCategory getCategory() {
            return PotionEffectTypeCategory.BENEFICIAL;
        }

        @Override
        public Color getColor() {
            return Color.fromRGB(217, 192, 67);
        }

        @Override
        public double getDurationModifier() {
            return 1D;
        }

        @Override
        public int getId() {
            return 0;
        }

        @Override
        public String getName() {
            return key.getKey().toUpperCase(java.util.Locale.ROOT);
        }

        @Override
        public String getTranslationKey() {
            return "effect." + key.getNamespace() + "." + key.getKey();
        }

        @Override
        public String translationKey() {
            return getTranslationKey();
        }

        @Override
        public Map<Attribute, AttributeModifier> getEffectAttributes() {
            return Map.of();
        }

        @Override
        public double getAttributeModifierAmount(Attribute attribute, int effectAmplifier) {
            return 0D;
        }

        @Override
        public Category getEffectCategory() {
            return Category.BENEFICIAL;
        }
    }

    private final class LivePlayerHarness {
        private final AtomicInteger inventoryWrites = new AtomicInteger();
        private final AtomicInteger effectWrites = new AtomicInteger();
        private final AtomicInteger saveCalls = new AtomicInteger();
        private final Map<NamespacedKey, Object> persistentValues = new ConcurrentHashMap<>();
        private final Map<PotionEffectType, PotionEffect> effects = new ConcurrentHashMap<>();
        private volatile boolean failSaves;
        private ItemStack[] contents = new ItemStack[36];
        private final Player player;

        private LivePlayerHarness(UUID playerId, String playerName) {
            PersistentDataContainer persistentData = (PersistentDataContainer) Proxy.newProxyInstance(
                    PersistentDataContainer.class.getClassLoader(),
                    new Class<?>[] {PersistentDataContainer.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "set" -> {
                            persistentValues.put((NamespacedKey) arguments[0], arguments[2]);
                            yield null;
                        }
                        case "has" -> persistentValues.containsKey((NamespacedKey) arguments[0]);
                        case "get" -> persistentValues.get((NamespacedKey) arguments[0]);
                        case "getOrDefault" -> persistentValues.getOrDefault(
                                (NamespacedKey) arguments[0], arguments[2]);
                        case "remove" -> {
                            persistentValues.remove((NamespacedKey) arguments[0]);
                            yield null;
                        }
                        case "getKeys" -> Set.copyOf(persistentValues.keySet());
                        case "isEmpty" -> persistentValues.isEmpty();
                        case "equals" -> proxy == arguments[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> "AtomicIntegrationPersistentData";
                        default -> defaultValue(method.getReturnType());
                    }
            );
            PlayerInventory inventory = (PlayerInventory) Proxy.newProxyInstance(
                    PlayerInventory.class.getClassLoader(),
                    new Class<?>[] {PlayerInventory.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "getStorageContents" -> copyContents(contents);
                        case "setStorageContents" -> {
                            inventoryWrites.incrementAndGet();
                            contents = copyContents((ItemStack[]) arguments[0]);
                            yield null;
                        }
                        case "equals" -> proxy == arguments[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> "AtomicIntegrationInventory";
                        default -> defaultValue(method.getReturnType());
                    }
            );
            World world = (World) Proxy.newProxyInstance(
                    World.class.getClassLoader(),
                    new Class<?>[] {World.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "getName" -> "world";
                        case "spawnParticle" -> null;
                        case "equals" -> proxy == arguments[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> "AtomicIntegrationWorld";
                        default -> defaultValue(method.getReturnType());
                    }
            );
            player = (Player) Proxy.newProxyInstance(
                    Player.class.getClassLoader(),
                    new Class<?>[] {Player.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "getUniqueId" -> playerId;
                        case "getName" -> playerName;
                        case "getInventory" -> inventory;
                        case "getPersistentDataContainer" -> persistentData;
                        case "getPotionEffect" -> effects.get((PotionEffectType) arguments[0]);
                        case "addPotionEffect" -> {
                            PotionEffect effect = (PotionEffect) arguments[0];
                            effectWrites.incrementAndGet();
                            effects.put(effect.getType(), effect);
                            yield true;
                        }
                        case "saveData" -> {
                            saveCalls.incrementAndGet();
                            if (failSaves) {
                                throw new IllegalStateException("player data could not be saved");
                            }
                            yield null;
                        }
                        case "isConnected", "isOnline" -> true;
                        case "getWorld" -> world;
                        case "getLocation" -> new Location(world, 0D, 64D, 0D);
                        case "playSound", "sendMessage", "closeInventory" -> null;
                        case "equals" -> proxy == arguments[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> "AtomicIntegrationPlayer[" + playerName + "]";
                        default -> defaultValue(method.getReturnType());
                    }
            );
        }

        private Player player() {
            return player;
        }

        private int inventoryWrites() {
            return inventoryWrites.get();
        }

        private int effectWrites() {
            return effectWrites.get();
        }

        private int saveCalls() {
            return saveCalls.get();
        }

        private void failSaves() {
            failSaves = true;
        }

        private void give(ItemStack stack) {
            for (int slot = 0; slot < contents.length; slot++) {
                if (contents[slot] == null) {
                    contents[slot] = stack.clone();
                    return;
                }
            }
            throw new IllegalStateException("inventory full");
        }

        private int amount(Material material) {
            int total = 0;
            for (ItemStack item : contents) {
                if (item != null && item.getType() == material) {
                    total += item.getAmount();
                }
            }
            return total;
        }
    }

    private static final class TestPlugin extends JavaPlugin {
        private TestPlugin() {
            throw new UnsupportedOperationException("allocated without constructor");
        }

        @Override
        public Logger getLogger() {
            return TEST_LOGGER;
        }
    }
}
