package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import ai.epic.guilds.spi.MutationBoundary;
import ai.epic.guilds.storage.GuildRepository;
import ai.epic.guilds.storage.KitPackageUnpackReceipt;
import ai.epic.guilds.storage.KitPackageUnpackReceiptPrepareResult;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Logger;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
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
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionEffectTypeCategory;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import sun.misc.Unsafe;

@ResourceLock("bukkit-server-singleton")
@ResourceLock("kit-package-paper-codec")
class GuildServiceKitPackageUnpackIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-07-15T12:00:00Z");
    private static final Logger LOGGER = Logger.getLogger(
            GuildServiceKitPackageUnpackIntegrationTest.class.getName());
    private static final NamespacedKey PACKAGE_MARKER =
            new NamespacedKey("epicai-guilds", "kit_package_unpack_journal");

    static {
        LOGGER.setUseParentHandlers(false);
    }

    @TempDir
    Path tempDir;

    private final OneShotMutationBoundaryHold hold = new OneShotMutationBoundaryHold();
    private final Map<UUID, Player> onlinePlayers = new ConcurrentHashMap<>();
    private GuildRepository repository;
    private GuildService service;
    private JavaPlugin plugin;
    private Server server;
    private Field bukkitServerField;
    private Object previousBukkitServer;
    private Unsafe unsafe;
    private Field paperCodecField;
    private Object paperCodecBase;
    private long paperCodecOffset;
    private Object originalPaperCodec;

    @BeforeEach
    void setUp() throws Exception {
        installRegistryAccess();
        installTestCodec();
        installBukkitServer();
        repository = new GuildRepository();
        repository.open(tempDir.toFile());
        plugin = testPlugin();
        service = new GuildService(
                plugin,
                repository,
                null,
                new MessageService(),
                Clock.fixed(NOW.plusSeconds(30), ZoneOffset.UTC)
        );
    }

    @AfterEach
    void tearDown() throws Exception {
        if (repository != null) {
            repository.close();
        }
        if (bukkitServerField != null) {
            bukkitServerField.set(null, previousBukkitServer);
        }
        if (paperCodecField != null) {
            unsafe.putObjectVolatile(
                    paperCodecBase, paperCodecOffset, originalPaperCodec);
        }
    }

    @Test
    void normalAppliedOpenRetainsExactMarkerAndReceiptButReleasesSharedGate()
            throws Exception {
        PlayerHarness player = player(originalInventory());
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        beginAtomicGate(player.player());

        invokeHandlePrepared(player.player(), flow);

        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.APPLIED);
        assertThat(player.inventory().snapshot()).containsExactly(plannedInventory());
        assertThat(player.inventory().writes()).isEqualTo(1);
        assertThat(player.saveCalls()).isEqualTo(1);
        assertExactMarker(player.pdc(), flow.operationId());
        assertThat(mutationGate().isActive(player.id())).isFalse();
        assertThat(assignmentProgressBuffer().bufferIfActive(
                player.id(), sampleProgress())).isFalse();
        assertThat(provisionalOperations()).containsEntry(
                player.id(), flow.operationId());

        invokeUnpack(player.player(), 0, originalInventory()[0]);

        assertThat(repository.activeKitPackageUnpackReceipt(player.id()).operationId())
                .isEqualTo(flow.operationId());
        assertThat(player.inventory().snapshot()).containsExactly(plannedInventory());
        assertThat(player.inventory().writes()).isEqualTo(1);
        assertThat(isQuarantined(player.id())).isFalse();
    }

    @Test
    void bufferedAndSubsequentAssignmentProgressCommitWhileAppliedPackageAwaitsJoin()
            throws Exception {
        PlayerHarness player = player(originalInventory());
        repository.joinGuild(player.id(), "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment assignment = repository.replaceAssignments(
                player.id(),
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        cache(repository.findPlayer(player.id()), List.of(assignment));
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        beginAtomicGate(player.player());

        service.recordProgress(
                player.player(), TaskType.BREAK_BLOCK, Material.STONE, null, 1);
        assertThat(assignmentProgressBuffer().hasPending(player.id())).isTrue();

        invokeHandlePrepared(player.player(), flow);

        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.APPLIED);
        assertThat(repository.assignments(player.id()).getFirst().progress()).isEqualTo(1);
        assertThat(cachedAssignments(player.id()).getFirst().progress()).isEqualTo(1);
        assertThat(assignmentProgressBuffer().hasPending(player.id())).isFalse();
        assertThat(provisionalOperations()).containsEntry(player.id(), flow.operationId());
        assertThat(isQuarantined(player.id())).isFalse();
        assertThat(hydrationGate().isActive(player.id())).isFalse();

        service.recordProgress(
                player.player(), TaskType.BREAK_BLOCK, Material.STONE, null, 1);

        assertThat(repository.assignments(player.id()).getFirst().progress()).isEqualTo(2);
        assertThat(cachedAssignments(player.id()).getFirst().progress()).isEqualTo(2);
        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.APPLIED);
        assertThat(provisionalOperations()).containsEntry(player.id(), flow.operationId());
        assertThat(isQuarantined(player.id())).isFalse();
        assertThat(hydrationGate().isActive(player.id())).isFalse();
    }

    @Test
    void provisionalPackageFailsOtherMutationsFastWithoutHydrationOrCacheInvalidation()
            throws Exception {
        PlayerHarness player = player(originalInventory());
        repository.joinGuild(player.id(), "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment assignment = repository.replaceAssignments(
                player.id(),
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        PlayerGuildState state = repository.findPlayer(player.id());
        cache(state, List.of(assignment));
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        repository.markKitPackageUnpackReceiptApplied(
                flow.operationId(), NOW.plusSeconds(1));
        provisionalOperations().put(player.id(), flow.operationId());
        player.pdc().put(
                PACKAGE_MARKER,
                PersistentDataType.BYTE_ARRAY,
                KitPackageUnpackJournal.encodeMarker(flow.operationId())
        );
        List<GuildService.TrustedResult<PlayerGuildState>> xpResults = new ArrayList<>();
        List<GuildService.TrustedResult<List<ActiveAssignment>>> assignmentResults =
                new ArrayList<>();
        List<GuildService.TrustedResult<PlayerGuildState>> leaveResults = new ArrayList<>();

        service.trustedSetGuildXp(
                player.id(), "Sam", 999, false, xpResults::add);
        service.trustedClearAssignments(player.id(), assignmentResults::add);
        service.trustedLeaveGuild(player.player(), leaveResults::add);
        service.leaveGuild(player.player());

        assertReconnectRequired(xpResults);
        assertReconnectRequired(assignmentResults);
        assertReconnectRequired(leaveResults);
        assertThat(repository.findPlayer(player.id())).isEqualTo(state);
        assertThat(repository.assignments(player.id())).containsExactly(assignment);
        assertThat(mapField("stateCache")).containsEntry(player.id(), state);
        assertThat(cachedAssignments(player.id())).containsExactly(assignment);
        assertThat(mutationGate().isActive(player.id())).isFalse();
        assertThat(hydrationGate().isActive(player.id())).isFalse();
        assertThat(isQuarantined(player.id())).isFalse();
        assertThat(provisionalOperations()).containsEntry(player.id(), flow.operationId());
    }

    @Test
    void hydrationReservationRejectsPackageOpenBeforeAnyReceiptOrInventoryWrite()
            throws Exception {
        PlayerHarness player = player(originalInventory());
        UUID hydrationToken = hydrationGate().tryBegin(player.id(), false);
        assertThat(hydrationToken).isNotNull();

        invokeUnpack(player.player(), 0, originalInventory()[0]);

        assertThat(repository.activeKitPackageUnpackReceipt(player.id())).isNull();
        assertThat(player.inventory().writes()).isZero();
        assertThat(player.pdc().has(PACKAGE_MARKER)).isFalse();
        assertThat(mutationGate().isActive(player.id())).isFalse();
        assertThat(hydrationGate().owns(player.id(), hydrationToken)).isTrue();
        assertThat(isQuarantined(player.id())).isFalse();
    }

    @Test
    void playerDataSaveFailureQuarantinesAppliedReceiptWithoutReapplyingInventory()
            throws Exception {
        PlayerHarness player = player(originalInventory());
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        beginAtomicGate(player.player());
        player.failSave().set(true);

        invokeHandlePrepared(player.player(), flow);

        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.APPLIED);
        assertThat(player.inventory().snapshot()).containsExactly(plannedInventory());
        assertThat(player.inventory().writes()).isEqualTo(1);
        assertThat(player.saveCalls()).isEqualTo(1);
        assertExactMarker(player.pdc(), flow.operationId());
        assertThat(provisionalOperations()).doesNotContainKey(player.id());
        assertThat(isQuarantined(player.id())).isTrue();
        assertThat(mutationGate().isActive(player.id())).isFalse();
    }

    @Test
    void lostAppliedAcknowledgementReconcilesWithoutASecondInventoryWrite()
            throws Exception {
        PlayerHarness player = player(originalInventory());
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        beginAtomicGate(player.player());
        setPersistentKitPackageFault("AFTER_APPLIED_COMMIT");

        invokeHandlePrepared(player.player(), flow);

        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.APPLIED);
        assertThat(player.inventory().snapshot()).containsExactly(plannedInventory());
        assertThat(player.inventory().writes()).isEqualTo(1);
        assertThat(player.saveCalls()).isEqualTo(1);
        assertExactMarker(player.pdc(), flow.operationId());
        assertThat(provisionalOperations()).containsEntry(player.id(), flow.operationId());
        assertThat(isQuarantined(player.id())).isFalse();
        assertThat(mutationGate().isActive(player.id())).isFalse();
    }

    @Test
    void lostProgressAcknowledgementDuringAppliedPackageWaitsForFreshJoinWithoutQuarantine()
            throws Exception {
        PlayerHarness player = player(originalInventory());
        repository.joinGuild(player.id(), "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment assignment = repository.replaceAssignments(
                player.id(),
                "miner",
                List.of(blockTask()),
                NOW.minusSeconds(60),
                NOW.plusSeconds(3_600)
        ).getFirst();
        cache(repository.findPlayer(player.id()), List.of(assignment));
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        beginAtomicGate(player.player());
        invokeHandlePrepared(player.player(), flow);
        setPersistentTrustedMutationFault("ASSIGNMENT_PROGRESS_AFTER_COMMIT");

        service.recordProgress(
                player.player(), TaskType.BREAK_BLOCK, Material.STONE, null, 1);

        assertThat(repository.assignments(player.id()).getFirst().progress()).isEqualTo(1);
        assertThat(mapField("pendingAssignmentProgressRecoveries"))
                .containsKey(player.id());
        assertThat(mapField("stateCache")).doesNotContainKey(player.id());
        assertThat(mapField("assignmentCache")).doesNotContainKey(player.id());
        assertThat(hydrationGate().isActive(player.id())).isFalse();
        assertThat(isQuarantined(player.id())).isFalse();
        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.APPLIED);
        assertThat(provisionalOperations()).containsEntry(player.id(), flow.operationId());
        assertThat(mutationGate().isActive(player.id())).isFalse();
    }

    @Test
    void failedInventoryWriteAndFailedExactRestoreQuarantinePreparedReceipt()
            throws Exception {
        ItemStack[] thirdStatePlan = new ItemStack[] {
                stack(Material.DIAMOND, 3),
                stack(Material.GOLD_INGOT, 2),
                null
        };
        PlayerHarness player = player(originalInventory());
        player.inventory().queue(WriteBehavior.PARTIAL, WriteBehavior.IGNORE);
        PreparedFlow flow = prepared(player, originalInventory(), thirdStatePlan);
        beginAtomicGate(player.player());

        invokeHandlePrepared(player.player(), flow);

        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.PREPARED);
        assertThat(player.inventory().snapshot())
                .containsExactly(originalInventory()[0], thirdStatePlan[1], null);
        assertThat(player.inventory().writes()).isEqualTo(2);
        assertExactMarker(player.pdc(), flow.operationId());
        assertThat(provisionalOperations()).doesNotContainKey(player.id());
        assertThat(isQuarantined(player.id())).isTrue();
        assertThat(mutationGate().isActive(player.id())).isFalse();
    }

    @Test
    void freshJoinPreparedWithoutMarkerAndOriginalInventoryCancels()
            throws Exception {
        PlayerHarness player = player(originalInventory());
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        AtomicInteger ready = recoverFreshJoin(player);

        assertThat(ready).hasValue(1);
        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.CANCELLED);
        assertThat(player.inventory().snapshot()).containsExactly(originalInventory());
        assertThat(player.inventory().writes()).isZero();
        assertThat(player.pdc().has(PACKAGE_MARKER)).isFalse();
        assertThat(provisionalOperations()).doesNotContainKey(player.id());
        assertThat(isQuarantined(player.id())).isFalse();
    }

    @ParameterizedTest
    @EnumSource(
            value = KitPackageUnpackReceipt.State.class,
            names = {"PREPARED", "APPLIED"}
    )
    void freshJoinMatchingMarkerSettlesAndClears(
            KitPackageUnpackReceipt.State startingState
    ) throws Exception {
        PlayerHarness player = player(plannedInventory());
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        if (startingState == KitPackageUnpackReceipt.State.APPLIED) {
            repository.markKitPackageUnpackReceiptApplied(flow.operationId(), NOW.plusSeconds(1));
        }
        player.pdc().put(
                PACKAGE_MARKER,
                PersistentDataType.BYTE_ARRAY,
                KitPackageUnpackJournal.encodeMarker(flow.operationId())
        );

        AtomicInteger ready = recoverFreshJoin(player);

        assertThat(ready).hasValue(1);
        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.SETTLED);
        assertThat(player.inventory().snapshot()).containsExactly(plannedInventory());
        assertThat(player.pdc().has(PACKAGE_MARKER)).isFalse();
        assertThat(player.saveCalls()).isEqualTo(1);
        assertThat(provisionalOperations()).doesNotContainKey(player.id());
        assertThat(isQuarantined(player.id())).isFalse();
    }

    @Test
    void freshJoinAppliedWithoutMarkerReappliesPlannedInventoryAndRetainsReceipt()
            throws Exception {
        PlayerHarness player = player(originalInventory());
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        repository.markKitPackageUnpackReceiptApplied(flow.operationId(), NOW.plusSeconds(1));

        AtomicInteger ready = recoverFreshJoin(player);

        assertThat(ready).hasValue(1);
        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.APPLIED);
        assertThat(player.inventory().snapshot()).containsExactly(plannedInventory());
        assertThat(player.inventory().writes()).isEqualTo(1);
        assertThat(player.saveCalls()).isEqualTo(1);
        assertExactMarker(player.pdc(), flow.operationId());
        assertThat(provisionalOperations()).containsEntry(
                player.id(), flow.operationId());
        assertThat(isQuarantined(player.id())).isFalse();
    }

    @ParameterizedTest
    @EnumSource(
            value = KitPackageUnpackReceipt.State.class,
            names = {"PREPARED", "APPLIED"}
    )
    void freshJoinPlannedWithoutMarkerRemarksAndRetains(
            KitPackageUnpackReceipt.State startingState
    ) throws Exception {
        PlayerHarness player = player(plannedInventory());
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        if (startingState == KitPackageUnpackReceipt.State.APPLIED) {
            repository.markKitPackageUnpackReceiptApplied(flow.operationId(), NOW.plusSeconds(1));
        }

        AtomicInteger ready = recoverFreshJoin(player);

        assertThat(ready).hasValue(1);
        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.APPLIED);
        assertThat(player.inventory().snapshot()).containsExactly(plannedInventory());
        assertThat(player.inventory().writes()).isZero();
        assertThat(player.saveCalls()).isEqualTo(1);
        assertExactMarker(player.pdc(), flow.operationId());
        assertThat(provisionalOperations()).containsEntry(
                player.id(), flow.operationId());
        assertThat(isQuarantined(player.id())).isFalse();
    }

    @ParameterizedTest
    @EnumSource(RecoveryConflict.class)
    void freshJoinThirdStateMalformedOrMismatchedEvidenceQuarantines(
            RecoveryConflict conflict
    ) throws Exception {
        ItemStack[] live = conflict == RecoveryConflict.THIRD_INVENTORY
                ? otherInventory()
                : plannedInventory();
        PlayerHarness player = player(live);
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        repository.markKitPackageUnpackReceiptApplied(flow.operationId(), NOW.plusSeconds(1));
        switch (conflict) {
            case THIRD_INVENTORY -> {
                // The absent marker plus neither exact snapshot is ambiguous.
            }
            case MALFORMED_MARKER -> player.pdc().put(
                    PACKAGE_MARKER,
                    PersistentDataType.BYTE_ARRAY,
                    new byte[] {1, 2, 3}
            );
            case MISMATCHED_MARKER -> player.pdc().put(
                    PACKAGE_MARKER,
                    PersistentDataType.BYTE_ARRAY,
                    KitPackageUnpackJournal.encodeMarker(UUID.randomUUID())
            );
        }

        AtomicInteger ready = recoverFreshJoin(player);

        assertThat(ready).hasValue(0);
        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.APPLIED);
        assertThat(isQuarantined(player.id())).isTrue();
        assertThat(mutationGate().isActive(player.id())).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = WriteBehavior.class, names = {"IGNORE", "PARTIAL"})
    void silentOrPartialInventoryWriteIsVerifiedAndExactlyRestored(
            WriteBehavior behavior
    ) throws Exception {
        PlayerHarness player = player(originalInventory());
        player.inventory().queue(behavior, WriteBehavior.EXACT);
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        beginAtomicGate(player.player());

        invokeHandlePrepared(player.player(), flow);

        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.CANCELLED);
        assertThat(player.inventory().snapshot()).containsExactly(originalInventory());
        assertThat(player.inventory().writes()).isEqualTo(2);
        assertThat(player.pdc().has(PACKAGE_MARKER)).isFalse();
        assertThat(provisionalOperations()).doesNotContainKey(player.id());
        assertThat(isQuarantined(player.id())).isFalse();
        assertThat(mutationGate().isActive(player.id())).isFalse();
    }

    @Test
    void disconnectBeforePreparedApplicationCancelsAndReleasesGate()
            throws Exception {
        PlayerHarness player = player(originalInventory());
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        beginAtomicGate(player.player());
        player.connected().set(false);
        onlinePlayers.remove(player.id());

        invokeHandlePrepared(player.player(), flow);

        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.CANCELLED);
        assertThat(player.inventory().snapshot()).containsExactly(originalInventory());
        assertThat(player.inventory().writes()).isZero();
        assertThat(mutationGate().isActive(player.id())).isFalse();
    }

    @Test
    void replacementSessionBeforePlayerDataSaveQuarantinesAppliedReceipt()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        PlayerHarness stale = player(playerId, plannedInventory());
        PreparedFlow flow = prepared(stale, originalInventory(), plannedInventory());
        KitPackageUnpackReceipt applied = repository.markKitPackageUnpackReceiptApplied(
                flow.operationId(), NOW.plusSeconds(1));
        stale.pdc().put(
                PACKAGE_MARKER,
                PersistentDataType.BYTE_ARRAY,
                KitPackageUnpackJournal.encodeMarker(flow.operationId())
        );
        beginAtomicGate(stale.player());
        PlayerHarness replacement = player(playerId, plannedInventory());
        onlinePlayers.put(playerId, replacement.player());

        invokeFinishApplied(stale.player(), applied);

        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.APPLIED);
        assertThat(stale.saveCalls()).isZero();
        assertExactMarker(stale.pdc(), flow.operationId());
        assertThat(replacement.pdc().has(PACKAGE_MARKER)).isFalse();
        assertThat(isQuarantined(playerId)).isTrue();
        assertThat(provisionalOperations()).doesNotContainKey(playerId);
        assertThat(mutationGate().isActive(playerId)).isFalse();
    }

    @Test
    void packageQuarantineRejectsPlayerDataAndAnotherOpenAttempt()
            throws Exception {
        PlayerHarness player = player(originalInventory());
        quarantined().add(player.id());
        AtomicInteger actions = new AtomicInteger();
        List<GuildService.TrustedResult<Void>> failures = new ArrayList<>();

        invokeWithPlayerData(
                player.player(), ignored -> actions.incrementAndGet(), failures::add);
        invokeUnpack(player.player(), 0, originalInventory()[0]);

        assertThat(actions).hasValue(0);
        assertThat(failures).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("recovery_required");
        });
        assertThat(repository.activeKitPackageUnpackReceipt(player.id())).isNull();
        assertThat(player.inventory().writes()).isZero();
        assertThat(mutationGate().isActive(player.id())).isFalse();
    }

    @ParameterizedTest
    @EnumSource(PublicationBlock.class)
    void quarantineOrProvisionalAppliedReceiptBlocksTrustedXpAndAssignmentSet(
            PublicationBlock block
    ) throws Exception {
        PlayerHarness player = player(originalInventory());
        repository.joinGuild(player.id(), "Sam", "miner", NOW.minusSeconds(60));
        PlayerGuildState storedBefore = repository.findPlayer(player.id());
        List<ActiveAssignment> assignmentsBefore = repository.assignments(player.id());
        Map<UUID, Object> stateCache = mapField("stateCache");
        Map<UUID, Object> assignmentCache = mapField("assignmentCache");
        stateCache.put(player.id(), storedBefore);
        assignmentCache.put(player.id(), assignmentsBefore);
        if (block == PublicationBlock.QUARANTINED) {
            quarantined().add(player.id());
        } else {
            PreparedFlow flow = prepared(
                    player, originalInventory(), plannedInventory());
            repository.markKitPackageUnpackReceiptApplied(
                    flow.operationId(), NOW.plusSeconds(1));
            provisionalOperations().put(player.id(), flow.operationId());
        }
        List<GuildService.TrustedResult<PlayerGuildState>> xpResults =
                new ArrayList<>();
        List<GuildService.TrustedResult<List<ActiveAssignment>>> assignmentResults =
                new ArrayList<>();

        service.trustedSetGuildXp(
                player.id(), "Sam", 999, false, xpResults::add);
        service.trustedClearAssignments(player.id(), assignmentResults::add);

        if (block == PublicationBlock.PROVISIONAL_APPLIED) {
            assertReconnectRequired(xpResults);
            assertReconnectRequired(assignmentResults);
        } else {
            assertRecoveryRequired(xpResults);
            assertRecoveryRequired(assignmentResults);
        }
        assertThat(repository.findPlayer(player.id())).isEqualTo(storedBefore);
        assertThat(repository.assignments(player.id()))
                .containsExactlyElementsOf(assignmentsBefore);
        assertThat(stateCache).containsEntry(player.id(), storedBefore);
        assertThat(assignmentCache).containsEntry(player.id(), assignmentsBefore);
        assertThat(mutationGate().isActive(player.id())).isFalse();
    }

    @Test
    void preparedBoundaryHoldIsSpentAndKeepsReceiptAndGatePrepared()
            throws Exception {
        PlayerHarness player = player(originalInventory());
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        beginAtomicGate(player.player());
        hold.arm(MutationBoundary.KIT_PACKAGE_UNPACK_PREPARED, player.id(), null);

        invokeHandlePrepared(player.player(), flow);

        assertThat(hold.armed()).isFalse();
        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.PREPARED);
        assertThat(player.inventory().snapshot()).containsExactly(originalInventory());
        assertThat(player.inventory().writes()).isZero();
        assertThat(player.saveCalls()).isZero();
        assertThat(player.pdc().has(PACKAGE_MARKER)).isFalse();
        assertThat(provisionalOperations()).doesNotContainKey(player.id());
        assertThat(mutationGate().isActive(player.id())).isTrue();
    }

    @Test
    void appliedBoundaryHoldIsSpentAndKeepsReceiptMarkerAndGateApplied()
            throws Exception {
        PlayerHarness player = player(originalInventory());
        PreparedFlow flow = prepared(player, originalInventory(), plannedInventory());
        beginAtomicGate(player.player());
        hold.arm(MutationBoundary.KIT_PACKAGE_UNPACK_APPLIED, player.id(), null);

        invokeHandlePrepared(player.player(), flow);

        assertThat(hold.armed()).isFalse();
        assertThat(repository.kitPackageUnpackReceipt(flow.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.APPLIED);
        assertThat(player.inventory().snapshot()).containsExactly(plannedInventory());
        assertThat(player.inventory().writes()).isEqualTo(1);
        assertThat(player.saveCalls()).isEqualTo(1);
        assertExactMarker(player.pdc(), flow.operationId());
        assertThat(provisionalOperations()).containsEntry(
                player.id(), flow.operationId());
        assertThat(mutationGate().isActive(player.id())).isTrue();
    }

    private PreparedFlow prepared(
            PlayerHarness player,
            ItemStack[] original,
            ItemStack[] planned
    ) {
        UUID operationId = UUID.randomUUID();
        byte[] originalSnapshot = KitPackageUnpackJournal.encodeSnapshot(original);
        byte[] plannedSnapshot = KitPackageUnpackJournal.encodeSnapshot(planned);
        KitPackageUnpackReceiptPrepareResult result =
                repository.prepareKitPackageUnpackReceipt(
                        operationId,
                        player.id(),
                        originalSnapshot,
                        plannedSnapshot,
                        NOW
                );
        assertThat(result.outcome())
                .isEqualTo(KitPackageUnpackReceiptPrepareResult.Outcome.PREPARED);
        return new PreparedFlow(
                operationId,
                copyContents(original),
                copyContents(planned),
                result
        );
    }

    private AtomicInteger recoverFreshJoin(PlayerHarness player) throws Exception {
        PlayerHydrationGate hydration = hydrationGate();
        UUID token = hydration.tryBegin(player.id(), true);
        assertThat(token).isNotNull();
        AtomicInteger ready = new AtomicInteger();
        Method method = GuildService.class.getDeclaredMethod(
                "recoverKitPackageUnpackBeforeHydration",
                Player.class,
                PaidMembershipRecoveryPolicy.Context.class,
                UUID.class,
                Runnable.class
        );
        method.setAccessible(true);
        method.invoke(
                service,
                player.player(),
                PaidMembershipRecoveryPolicy.Context.FRESH_JOIN,
                token,
                (Runnable) ready::incrementAndGet
        );
        return ready;
    }

    private void invokeHandlePrepared(Player player, PreparedFlow flow) throws Exception {
        Method method = GuildService.class.getDeclaredMethod(
                "handleKitPackageUnpackPrepared",
                Player.class,
                ItemStack[].class,
                ItemStack[].class,
                KitPackageUnpackReceiptPrepareResult.class,
                Throwable.class
        );
        method.setAccessible(true);
        method.invoke(
                service,
                player,
                flow.original(),
                flow.planned(),
                flow.result(),
                null
        );
    }

    private void invokeFinishApplied(Player player, KitPackageUnpackReceipt receipt)
            throws Exception {
        Method method = GuildService.class.getDeclaredMethod(
                "finishAppliedKitPackageUnpack",
                Player.class,
                KitPackageUnpackReceipt.class,
                RuntimeException.class
        );
        method.setAccessible(true);
        method.invoke(service, player, receipt, null);
    }

    private void invokeWithPlayerData(
            Player player,
            Consumer<Object> action,
            Consumer<GuildService.TrustedResult<Void>> failure
    ) throws Exception {
        Method method = GuildService.class.getDeclaredMethod(
                "withPlayerData", Player.class, Consumer.class, Consumer.class);
        method.setAccessible(true);
        method.invoke(service, player, action, failure);
    }

    private void invokeUnpack(Player player, int slot, ItemStack packageSnapshot)
            throws Exception {
        Method method = GuildService.class.getDeclaredMethod(
                "unpackKitPackage", Player.class, int.class, ItemStack.class);
        method.setAccessible(true);
        method.invoke(service, player, slot, packageSnapshot);
    }

    private void beginAtomicGate(Player player) throws Exception {
        Method method = GuildService.class.getDeclaredMethod(
                "beginAtomicBenefitGate", Player.class);
        method.setAccessible(true);
        assertThat((boolean) method.invoke(service, player)).isTrue();
    }

    private void setPersistentKitPackageFault(String checkpointName) throws Exception {
        Class<?> injectorType = Class.forName(
                "ai.epic.guilds.storage.GuildRepository$KitPackageUnpackReceiptFaultInjector");
        Object injector = Proxy.newProxyInstance(
                injectorType.getClassLoader(),
                new Class<?>[] {injectorType},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("inject")
                            && arguments[0].toString().equals(checkpointName)) {
                        throw new java.sql.SQLException(
                                "injected persistent Kit-package acknowledgement loss");
                    }
                    return null;
                }
        );
        Method setter = GuildRepository.class.getDeclaredMethod(
                "setKitPackageUnpackReceiptFaultInjector", injectorType);
        setter.setAccessible(true);
        setter.invoke(repository, injector);
    }

    private void setPersistentTrustedMutationFault(String checkpointName) throws Exception {
        Class<?> injectorType = Class.forName(
                "ai.epic.guilds.storage.GuildRepository$TrustedMutationFaultInjector");
        Object injector = Proxy.newProxyInstance(
                injectorType.getClassLoader(),
                new Class<?>[] {injectorType},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("inject")
                            && arguments[0].toString().equals(checkpointName)) {
                        throw new java.sql.SQLException(
                                "injected persistent Assignment-progress acknowledgement loss");
                    }
                    return null;
                }
        );
        Method setter = GuildRepository.class.getDeclaredMethod(
                "setTrustedMutationFaultInjector", injectorType);
        setter.setAccessible(true);
        setter.invoke(repository, injector);
    }

    private void assertExactMarker(PdcHarness pdc, UUID operationId) {
        byte[] marker = pdc.bytes(PACKAGE_MARKER);
        assertThat(marker).hasSize(Integer.BYTES + Long.BYTES + Long.BYTES);
        assertThat(KitPackageUnpackJournal.decodeMarker(marker)).isEqualTo(operationId);
    }

    private PlayerMutationGate mutationGate() throws Exception {
        Field field = GuildService.class.getDeclaredField("membershipMutationGate");
        field.setAccessible(true);
        return (PlayerMutationGate) field.get(service);
    }

    private AssignmentProgressBuffer assignmentProgressBuffer() throws Exception {
        Field field = GuildService.class.getDeclaredField("assignmentProgressBuffer");
        field.setAccessible(true);
        return (AssignmentProgressBuffer) field.get(service);
    }

    private PlayerHydrationGate hydrationGate() throws Exception {
        Field field = GuildService.class.getDeclaredField("hydrationGate");
        field.setAccessible(true);
        return (PlayerHydrationGate) field.get(service);
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, UUID> provisionalOperations() throws Exception {
        Field field = GuildService.class.getDeclaredField(
                "provisionalKitPackageUnpackOperations");
        field.setAccessible(true);
        return (Map<UUID, UUID>) field.get(service);
    }

    @SuppressWarnings("unchecked")
    private Set<UUID> quarantined() throws Exception {
        Field field = GuildService.class.getDeclaredField(
                "kitPackageUnpackQuarantined");
        field.setAccessible(true);
        return (Set<UUID>) field.get(service);
    }

    private boolean isQuarantined(UUID playerId) throws Exception {
        return quarantined().contains(playerId);
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, Object> mapField(String name) throws Exception {
        Field field = GuildService.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<UUID, Object>) field.get(service);
    }

    private void assertRecoveryRequired(
            List<? extends GuildService.TrustedResult<?>> results
    ) {
        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("recovery_required");
        });
    }

    private void assertReconnectRequired(
            List<? extends GuildService.TrustedResult<?>> results
    ) {
        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("reconnect_required");
        });
    }

    private TaskDefinition blockTask() {
        return new TaskDefinition(
                "stone",
                TaskType.BREAK_BLOCK,
                "Break stone",
                1,
                10,
                20,
                Set.of(Material.STONE),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of()
        );
    }

    private void cache(PlayerGuildState state, List<ActiveAssignment> assignments)
            throws Exception {
        mapField("stateCache").put(state.playerUuid(), state);
        mapField("assignmentCache").put(state.playerUuid(), List.copyOf(assignments));
        mapField("kitCooldownCache").put(state.playerUuid(), Map.of());
        mapField("assignmentStreakCache").put(
                state.playerUuid(),
                AssignmentStreak.empty(state.playerUuid(), state.guildId(), NOW)
        );
    }

    @SuppressWarnings("unchecked")
    private List<ActiveAssignment> cachedAssignments(UUID playerId) throws Exception {
        return (List<ActiveAssignment>) mapField("assignmentCache").get(playerId);
    }

    private AssignmentProgressBuffer.Progress sampleProgress() {
        return new AssignmentProgressBuffer.Progress(
                ai.epic.guilds.domain.TaskType.BREAK_BLOCK,
                Material.STONE,
                null,
                null,
                Set.of(),
                null,
                1
        );
    }

    private PlayerHarness player(ItemStack[] contents) {
        return player(UUID.randomUUID(), contents);
    }

    private PlayerHarness player(UUID playerId, ItemStack[] contents) {
        InventoryHarness inventory = new InventoryHarness(contents);
        PdcHarness pdc = new PdcHarness();
        AtomicBoolean connected = new AtomicBoolean(true);
        AtomicBoolean failSave = new AtomicBoolean();
        AtomicInteger saveCalls = new AtomicInteger();
        World world = (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, arguments) -> defaultValue(method.getReturnType())
        );
        Player proxy = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (candidate, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "getName" -> "Sam";
                    case "getInventory" -> inventory.proxy();
                    case "getPersistentDataContainer" -> pdc.proxy();
                    case "isConnected", "isOnline" -> connected.get();
                    case "saveData" -> {
                        saveCalls.incrementAndGet();
                        if (failSave.get()) {
                            throw new IllegalStateException("injected player-data save failure");
                        }
                        yield null;
                    }
                    case "getWorld" -> world;
                    case "getLocation" -> new Location(world, 0D, 64D, 0D);
                    case "getItemOnCursor" -> null;
                    case "equals" -> candidate == arguments[0];
                    case "hashCode" -> System.identityHashCode(candidate);
                    case "toString" -> "KitPackagePlayer[" + playerId + "]";
                    default -> defaultValue(method.getReturnType());
                }
        );
        PlayerHarness harness = new PlayerHarness(
                playerId, proxy, inventory, pdc, connected, failSave, saveCalls);
        onlinePlayers.put(playerId, proxy);
        return harness;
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
        server = (Server) Proxy.newProxyInstance(
                Server.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "isPrimaryThread" -> true;
                    case "getScheduler" -> scheduler;
                    case "getServicesManager" -> hold.servicesManager(() -> plugin);
                    case "getPlayer" -> arguments != null
                            && arguments.length == 1
                            && arguments[0] instanceof UUID playerId
                            ? onlinePlayers.get(playerId)
                            : null;
                    case "getOnlinePlayers" -> List.copyOf(onlinePlayers.values());
                    case "getLogger" -> LOGGER;
                    case "getName" -> "KitPackageTestServer";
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
        TestPlugin result = (TestPlugin) unsafe.allocateInstance(TestPlugin.class);
        setJavaPluginField(result, "server", server);
        setJavaPluginField(result, "isEnabled", true);
        setJavaPluginField(result, "logger", LOGGER);
        setJavaPluginField(result, "dataFolder", tempDir.toFile());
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
            throws Exception {
        Field field = JavaPlugin.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private void installTestCodec() throws Exception {
        Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        unsafe = (Unsafe) unsafeField.get(null);
        Class.forName(
                KitPackageUnpackJournal.class.getName(),
                true,
                KitPackageUnpackJournal.class.getClassLoader()
        );
        paperCodecField = KitPackageUnpackJournal.class.getDeclaredField("PAPER_CODEC");
        paperCodecField.setAccessible(true);
        paperCodecBase = unsafe.staticFieldBase(paperCodecField);
        paperCodecOffset = unsafe.staticFieldOffset(paperCodecField);
        originalPaperCodec = unsafe.getObjectVolatile(paperCodecBase, paperCodecOffset);
        unsafe.putObjectVolatile(paperCodecBase, paperCodecOffset, new MemoryCodec());
    }

    private void installRegistryAccess() throws Exception {
        Class<?> holder = Class.forName(
                "io.papermc.paper.registry.RegistryAccessHolder");
        Field instance = holder.getDeclaredField("INSTANCE");
        Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Unsafe registryUnsafe = (Unsafe) unsafeField.get(null);
        registryUnsafe.putObjectVolatile(
                registryUnsafe.staticFieldBase(instance),
                registryUnsafe.staticFieldOffset(instance),
                Optional.of(new TestRegistryAccess())
        );
    }

    private static ItemStack[] originalInventory() {
        return new ItemStack[] {
                stack(Material.BUNDLE, 1),
                stack(Material.STONE, 2),
                null
        };
    }

    private static ItemStack[] plannedInventory() {
        return new ItemStack[] {
                stack(Material.DIAMOND, 3),
                stack(Material.STONE, 2),
                null
        };
    }

    private static ItemStack[] otherInventory() {
        return new ItemStack[] {
                stack(Material.GOLD_INGOT, 4),
                stack(Material.STONE, 2),
                null
        };
    }

    private static AtomicPlannerTestStack stack(Material material, int amount) {
        return new AtomicPlannerTestStack(material, amount);
    }

    private static ItemStack[] copyContents(ItemStack[] contents) {
        ItemStack[] copy = new ItemStack[contents.length];
        for (int slot = 0; slot < contents.length; slot++) {
            copy[slot] = contents[slot] == null ? null : contents[slot].clone();
        }
        return copy;
    }

    private static Object copyValue(Object value) {
        return value instanceof byte[] bytes ? bytes.clone() : value;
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

    private enum RecoveryConflict {
        THIRD_INVENTORY,
        MALFORMED_MARKER,
        MISMATCHED_MARKER
    }

    private enum PublicationBlock {
        QUARANTINED,
        PROVISIONAL_APPLIED
    }

    private enum WriteBehavior {
        EXACT,
        IGNORE,
        PARTIAL
    }

    private record PreparedFlow(
            UUID operationId,
            ItemStack[] original,
            ItemStack[] planned,
            KitPackageUnpackReceiptPrepareResult result
    ) {
        @Override
        public ItemStack[] original() {
            return copyContents(original);
        }

        @Override
        public ItemStack[] planned() {
            return copyContents(planned);
        }
    }

    private record PlayerHarness(
            UUID id,
            Player player,
            InventoryHarness inventory,
            PdcHarness pdc,
            AtomicBoolean connected,
            AtomicBoolean failSave,
            AtomicInteger saveCounter
    ) {
        private int saveCalls() {
            return saveCounter.get();
        }
    }

    private static final class InventoryHarness {
        private final AtomicInteger writes = new AtomicInteger();
        private final Deque<WriteBehavior> behaviors = new ArrayDeque<>();
        private ItemStack[] contents;
        private PlayerInventory proxy;

        private InventoryHarness(ItemStack[] contents) {
            this.contents = copyContents(contents);
        }

        private void queue(WriteBehavior... values) {
            behaviors.addAll(List.of(values));
        }

        private PlayerInventory proxy() {
            if (proxy == null) {
                proxy = (PlayerInventory) Proxy.newProxyInstance(
                        PlayerInventory.class.getClassLoader(),
                        new Class<?>[] {PlayerInventory.class},
                        (candidate, method, arguments) -> switch (method.getName()) {
                            case "getStorageContents" -> snapshot();
                            case "setStorageContents" -> {
                                writes.incrementAndGet();
                                write((ItemStack[]) arguments[0]);
                                yield null;
                            }
                            case "getSize" -> contents.length;
                            case "getItem" -> item((int) arguments[0]);
                            case "setItem" -> {
                                int slot = (int) arguments[0];
                                contents[slot] = arguments[1] == null
                                        ? null
                                        : ((ItemStack) arguments[1]).clone();
                                yield null;
                            }
                            case "getHeldItemSlot" -> 0;
                            case "getItemInOffHand" -> null;
                            case "setItemInOffHand" -> null;
                            case "equals" -> candidate == arguments[0];
                            case "hashCode" -> System.identityHashCode(candidate);
                            case "toString" -> "KitPackageInventory";
                            default -> defaultValue(method.getReturnType());
                        }
                );
            }
            return proxy;
        }

        private void write(ItemStack[] requested) {
            WriteBehavior behavior = behaviors.isEmpty()
                    ? WriteBehavior.EXACT
                    : behaviors.removeFirst();
            if (behavior == WriteBehavior.IGNORE) {
                return;
            }
            ItemStack[] next = copyContents(requested);
            if (behavior == WriteBehavior.PARTIAL && next.length > 0) {
                next[0] = contents[0] == null ? null : contents[0].clone();
            }
            contents = next;
        }

        private ItemStack item(int slot) {
            ItemStack item = slot < 0 || slot >= contents.length ? null : contents[slot];
            return item == null ? null : item.clone();
        }

        private ItemStack[] snapshot() {
            return copyContents(contents);
        }

        private int writes() {
            return writes.get();
        }
    }

    private static final class PdcHarness {
        private final Map<NamespacedKey, StoredValue> values = new HashMap<>();
        private PersistentDataContainer proxy;

        private PersistentDataContainer proxy() {
            if (proxy == null) {
                proxy = (PersistentDataContainer) Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (candidate, method, arguments) -> switch (method.getName()) {
                            case "set" -> {
                                put(
                                        (NamespacedKey) arguments[0],
                                        arguments[1],
                                        arguments[2]
                                );
                                yield null;
                            }
                            case "has" -> has(arguments);
                            case "get" -> get(
                                    (NamespacedKey) arguments[0], arguments[1]);
                            case "getOrDefault" -> {
                                Object value = get(
                                        (NamespacedKey) arguments[0], arguments[1]);
                                yield value == null ? arguments[2] : value;
                            }
                            case "remove" -> {
                                values.remove((NamespacedKey) arguments[0]);
                                yield null;
                            }
                            case "getKeys" -> Set.copyOf(values.keySet());
                            case "isEmpty" -> values.isEmpty();
                            case "equals" -> candidate == arguments[0];
                            case "hashCode" -> System.identityHashCode(candidate);
                            case "toString" -> "KitPackagePdc";
                            default -> defaultValue(method.getReturnType());
                        }
                );
            }
            return proxy;
        }

        private boolean has(Object[] arguments) {
            StoredValue stored = values.get((NamespacedKey) arguments[0]);
            return stored != null
                    && (arguments.length == 1 || stored.type() == arguments[1]);
        }

        private boolean has(NamespacedKey key) {
            return values.containsKey(key);
        }

        private Object get(NamespacedKey key, Object type) {
            StoredValue stored = values.get(key);
            return stored == null || stored.type() != type
                    ? null
                    : copyValue(stored.value());
        }

        private void put(NamespacedKey key, Object type, Object value) {
            values.put(key, new StoredValue(type, copyValue(value)));
        }

        private byte[] bytes(NamespacedKey key) {
            Object value = get(key, PersistentDataType.BYTE_ARRAY);
            return value instanceof byte[] bytes ? bytes : null;
        }
    }

    private record StoredValue(Object type, Object value) {
    }

    private static final class MemoryCodec
            implements KitPackageUnpackJournal.ItemArrayCodec {
        private final AtomicInteger nextId = new AtomicInteger();
        private final Map<Integer, ItemStack[]> snapshots = new HashMap<>();

        @Override
        public byte[] encode(ItemStack[] items) {
            int id = nextId.incrementAndGet();
            snapshots.put(id, copyContents(items));
            return ByteBuffer.allocate(Integer.BYTES).putInt(id).array();
        }

        @Override
        public ItemStack[] decode(byte[] payload) {
            if (payload == null || payload.length != Integer.BYTES) {
                throw new IllegalArgumentException("invalid test inventory snapshot");
            }
            ItemStack[] snapshot = snapshots.get(ByteBuffer.wrap(payload).getInt());
            if (snapshot == null) {
                throw new IllegalArgumentException("unknown test inventory snapshot");
            }
            return copyContents(snapshot);
        }
    }

    /** Keeps Paper's server-free legacy registry constants usable in this fixture. */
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
                        "KitPackagePotionRegistry"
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
                        "KitPackageSoundRegistry"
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
                        "KitPackageEmptyRegistry"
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
                        case "get", "getOrThrow", "match" -> resolver.apply(
                                registryKey(arguments == null ? null : arguments[0]));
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

    private static NamespacedKey registryKey(Object value) {
        if (value instanceof NamespacedKey key) {
            return key;
        }
        return value == null ? null : NamespacedKey.fromString(value.toString());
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
        public double getAttributeModifierAmount(
                Attribute attribute,
                int effectAmplifier
        ) {
            return 0D;
        }

        @Override
        public Category getEffectCategory() {
            return Category.BENEFICIAL;
        }
    }

    private static final class TestPlugin extends JavaPlugin {
        private TestPlugin() {
            throw new UnsupportedOperationException("allocated without constructor");
        }
    }
}
