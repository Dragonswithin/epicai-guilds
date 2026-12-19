package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.EpicAiGuildsServiceBundle;
import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.JoinRequirement;
import ai.epic.guilds.domain.MannequinDefinition;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import ai.epic.guilds.storage.AsyncGuildRepository;
import ai.epic.guilds.storage.AssignmentTurnInReceipt;
import ai.epic.guilds.storage.AtomicBenefitReceipt;
import ai.epic.guilds.storage.GuildRepository;
import ai.epic.guilds.storage.MembershipMutation;
import ai.epic.guilds.storage.PaidMembershipReceipt;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import sun.misc.Unsafe;

/**
 * Covers restart and fresh-join recovery of atomic receipts in {@code GuildService}: reopened
 * prepared and committed receipts, and paid-membership and Assignment inventory failures that roll
 * back exactly or stay quarantined.
 */
@ResourceLock("bukkit-server-singleton")
class GuildServiceRestartHydrationIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-07-14T19:00:00Z");
    private static final Logger TEST_LOGGER = Logger.getLogger(
            GuildServiceRestartHydrationIntegrationTest.class.getName());

    static {
        TEST_LOGGER.setUseParentHandlers(false);
    }

    @TempDir
    File tempDir;

    private final Map<UUID, Player> onlinePlayers = new ConcurrentHashMap<>();
    private final Map<NamespacedKey, Object> playerData = new ConcurrentHashMap<>();
    private GuildRepository repository;
    private AsyncGuildRepository asyncRepository;
    private GuildService service;
    private Field bukkitServerField;
    private Object previousBukkitServer;
    private Server server;

    @BeforeEach
    void setUp() throws Exception {
        installBukkitServer();
        repository = new GuildRepository();
        repository.open(tempDir);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (asyncRepository != null) {
            asyncRepository.close();
        }
        if (repository != null) {
            repository.close();
        }
        if (bukkitServerField != null) {
            bukkitServerField.set(null, previousBukkitServer);
        }
    }

    @Test
    void startupWarmCancelsReopenedPreparedReceiptBeforePublishingPlayerState()
            throws Exception {
        UUID playerId = member();
        UUID operationId = UUID.randomUUID();
        repository.prepareKitClaimReceipt(
                operationId,
                playerId,
                "miner",
                "starter",
                1,
                3_600L,
                new byte[] {1, 2, 3},
                NOW
        );
        reopenRepository();
        Player player = player(playerId, "Sam");
        onlinePlayers.put(playerId, player);
        EpicAiGuildsServiceBundle bundle = runtimeBundle();

        bundle.warmOnlinePlayers();

        await(() -> repository.atomicBenefitReceipt(operationId).state()
                == AtomicBenefitReceipt.State.CANCELLED
                && service.cachedState(player) != null);
        assertThat(service.cachedState(player).guildId()).isEqualTo("miner");
        assertThat(repository.activeAtomicBenefitReceipt(playerId)).isNull();
    }

    @Test
    void freshJoinSettlesReopenedCommittedReceiptOnlyAfterPersistedMarkerProof()
            throws Exception {
        UUID playerId = member();
        UUID operationId = UUID.randomUUID();
        repository.prepareKitClaimReceipt(
                operationId,
                playerId,
                "miner",
                "starter",
                1,
                3_600L,
                new byte[] {4, 5, 6},
                NOW
        );
        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        repository.markAtomicBenefitReceiptApplied(operationId, NOW.plusSeconds(2));
        AtomicBenefitReceipt committed = repository.commitAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(3)).receipt();
        reopenRepository();
        Player player = player(playerId, "Sam");
        onlinePlayers.put(playerId, player);
        EpicAiGuildsServiceBundle bundle = runtimeBundle();
        playerData.put(
                new NamespacedKey("epicai-guilds", "atomic_benefit_sequence"),
                committed.playerSequence()
        );

        bundle.warmOnlinePlayers();

        await(() -> service.cachedState(player) != null);
        assertThat(repository.atomicBenefitReceipt(operationId).state())
                .isEqualTo(AtomicBenefitReceipt.State.COMMITTED);

        service.warmPlayerAfterJoin(player);

        await(
                () -> repository.atomicBenefitReceipt(operationId).state()
                        == AtomicBenefitReceipt.State.SETTLED
                        && service.cachedState(player) != null,
                () -> "receipt=" + repository.atomicBenefitReceipt(operationId)
                        + ", cache=" + service.cachedState(player)
                        + ", internals=" + recoveryInternals(playerId)
        );
        assertThat(service.cachedState(player).guildId()).isEqualTo("miner");
        assertThat(repository.unsettledAtomicBenefitReceipts(playerId)).isEmpty();
    }

    @Test
    void paidMembershipInventoryFailureRollsBackMarkerAndCancelsReceipt()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        ItemStack[] original = {new AtomicPlannerTestStack(Material.DIAMOND, 3), null};
        FailingInventory inventory = new FailingInventory(original, 1);
        Player player = player(playerId, "Sam", inventory.proxy());
        onlinePlayers.put(playerId, player);
        runtimeService();
        InventoryPaymentPlanner.PaymentPlan payment = paidPlan(original);
        PaidMembershipReceipt receipt = applyingPaidMembershipReceipt(playerId, payment);
        beginMembershipMutation(playerId);

        invokePaidMembershipInventory(player, payment, receipt);

        await(() -> repository.paidMembershipReceipt(receipt.operationId()).state()
                == PaidMembershipReceipt.State.CANCELLED);
        assertThat(inventory.snapshot()).containsExactly(original);
        assertThat(inventory.writeCount()).isEqualTo(2);
        assertThat(playerData).doesNotContainKey(
                new NamespacedKey("epicai-guilds", "paid_membership_operation"));
        assertThat(repository.findPlayer(playerId)).isNull();
        assertThat(quarantined("paidMembershipQuarantined", playerId)).isFalse();
        assertThat(membershipMutationGate().isActive(playerId)).isFalse();
    }

    @Test
    void paidMembershipUnprovableRollbackKeepsApplyingReceiptQuarantined()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        ItemStack[] original = {new AtomicPlannerTestStack(Material.DIAMOND, 3), null};
        FailingInventory inventory = new FailingInventory(original, Integer.MAX_VALUE);
        Player player = player(playerId, "Sam", inventory.proxy());
        onlinePlayers.put(playerId, player);
        runtimeService();
        InventoryPaymentPlanner.PaymentPlan payment = paidPlan(original);
        PaidMembershipReceipt receipt = applyingPaidMembershipReceipt(playerId, payment);
        beginMembershipMutation(playerId);

        invokePaidMembershipInventory(player, payment, receipt);

        assertThat(repository.paidMembershipReceipt(receipt.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.APPLYING);
        assertThat(inventory.writeCount()).isEqualTo(2);
        assertThat(playerData.get(new NamespacedKey(
                "epicai-guilds", "paid_membership_operation")))
                .isEqualTo("quarantined:" + receipt.operationId());
        assertThat(repository.findPlayer(playerId)).isNull();
        assertThat(quarantined("paidMembershipQuarantined", playerId)).isTrue();
        assertThat(membershipMutationGate().isActive(playerId)).isFalse();
    }

    @Test
    void assignmentInventoryFailureRollsBackMarkerAndCancelsReceipt()
            throws Exception {
        UUID playerId = member();
        UUID priorOperationId = UUID.randomUUID();
        ItemStack[] original = {new AtomicPlannerTestStack(Material.STONE, 3), null};
        FailingInventory inventory = new FailingInventory(original, 1);
        Player player = player(playerId, "Sam", inventory.proxy());
        onlinePlayers.put(playerId, player);
        playerData.put(
                new NamespacedKey("epicai-guilds", "assignment_turnin_operations"),
                AssignmentTurnInMarkerJournal.encode(List.of(priorOperationId))
        );
        runtimeService();
        AssignmentTurnInPreparation preparation = assignmentPreparation(playerId, original);
        AssignmentTurnInReceipt receipt = applyingAssignmentReceipt(preparation);
        beginAssignmentMutation(playerId);

        invokeAssignmentInventory(player, preparation, receipt);

        await(() -> repository.assignmentTurnInReceipt(receipt.operationId()).state()
                == AssignmentTurnInReceipt.State.CANCELLED);
        assertThat(inventory.snapshot()).containsExactly(original);
        assertThat(inventory.writeCount()).isEqualTo(2);
        assertThat(playerData.get(new NamespacedKey(
                "epicai-guilds", "assignment_turnin_operations")))
                .isEqualTo(AssignmentTurnInMarkerJournal.encode(List.of(priorOperationId)));
        assertThat(repository.assignments(playerId).getFirst().progress()).isZero();
        assertThat(quarantined("assignmentTurnInQuarantined", playerId)).isFalse();
        assertAssignmentMutationReleased(playerId);
    }

    @Test
    void assignmentUnprovableRollbackKeepsApplyingReceiptQuarantined()
            throws Exception {
        UUID playerId = member();
        ItemStack[] original = {new AtomicPlannerTestStack(Material.STONE, 3), null};
        FailingInventory inventory = new FailingInventory(original, Integer.MAX_VALUE);
        Player player = player(playerId, "Sam", inventory.proxy());
        onlinePlayers.put(playerId, player);
        runtimeService();
        AssignmentTurnInPreparation preparation = assignmentPreparation(playerId, original);
        AssignmentTurnInReceipt receipt = applyingAssignmentReceipt(preparation);
        beginAssignmentMutation(playerId);

        invokeAssignmentInventory(player, preparation, receipt);

        assertThat(repository.assignmentTurnInReceipt(receipt.operationId()).state())
                .isEqualTo(AssignmentTurnInReceipt.State.APPLYING);
        assertThat(inventory.writeCount()).isEqualTo(2);
        assertThat(playerData.get(new NamespacedKey(
                "epicai-guilds", "assignment_turnin_operations")))
                .isEqualTo("quarantined:" + receipt.operationId());
        assertThat(repository.assignments(playerId).getFirst().progress()).isZero();
        assertThat(quarantined("assignmentTurnInQuarantined", playerId)).isTrue();
        assertAssignmentMutationReleased(playerId);
    }

    @Test
    void recoveredPaidMembershipFailureAbortsBoundaryAfterExactRollback()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        ItemStack[] original = {new AtomicPlannerTestStack(Material.DIAMOND, 3), null};
        FailingInventory inventory = new FailingInventory(original, 1);
        Player player = player(playerId, "Sam", inventory.proxy());
        onlinePlayers.put(playerId, player);
        runtimeService();
        InventoryPaymentPlanner.PaymentPlan payment = paidPlan(original);
        PaidMembershipReceipt receipt = debitedPaidMembershipReceipt(playerId, payment);
        AtomicInteger continuations = new AtomicInteger();

        invokeRecoveredPaidMembershipInventory(player, receipt, continuations::incrementAndGet);

        assertThat(repository.paidMembershipReceipt(receipt.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.DEBITED);
        assertThat(inventory.snapshot()).containsExactly(original);
        assertThat(inventory.writeCount()).isEqualTo(2);
        assertThat(playerData).doesNotContainKey(
                new NamespacedKey("epicai-guilds", "paid_membership_operation"));
        assertThat(repository.findPlayer(playerId)).isNull();
        assertThat(repository.guildStock("miner")).isEmpty();
        assertThat(quarantined("paidMembershipQuarantined", playerId)).isTrue();
        assertThat(continuations).hasValue(0);
    }

    @Test
    void recoveredPaidMembershipUnprovableRollbackStaysRecoveringQuarantined()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        ItemStack[] original = {new AtomicPlannerTestStack(Material.DIAMOND, 3), null};
        FailingInventory inventory = new FailingInventory(original, Integer.MAX_VALUE);
        Player player = player(playerId, "Sam", inventory.proxy());
        onlinePlayers.put(playerId, player);
        runtimeService();
        InventoryPaymentPlanner.PaymentPlan payment = paidPlan(original);
        PaidMembershipReceipt receipt = debitedPaidMembershipReceipt(playerId, payment);
        AtomicInteger continuations = new AtomicInteger();

        invokeRecoveredPaidMembershipInventory(player, receipt, continuations::incrementAndGet);

        assertThat(repository.paidMembershipReceipt(receipt.operationId()).state())
                .isEqualTo(PaidMembershipReceipt.State.RECOVERING);
        assertThat(inventory.writeCount()).isEqualTo(2);
        assertThat(playerData.get(new NamespacedKey(
                "epicai-guilds", "paid_membership_operation")))
                .isEqualTo("quarantined:" + receipt.operationId());
        assertThat(repository.findPlayer(playerId)).isNull();
        assertThat(repository.guildStock("miner")).isEmpty();
        assertThat(quarantined("paidMembershipQuarantined", playerId)).isTrue();
        assertThat(continuations).hasValue(0);
    }

    @Test
    void recoveredAssignmentFailureAbortsBoundaryAndRestoresPriorMarkerJournal()
            throws Exception {
        UUID playerId = member();
        UUID priorOperationId = UUID.randomUUID();
        ItemStack[] original = {new AtomicPlannerTestStack(Material.STONE, 3), null};
        FailingInventory inventory = new FailingInventory(original, 1);
        Player player = player(playerId, "Sam", inventory.proxy());
        onlinePlayers.put(playerId, player);
        playerData.put(
                new NamespacedKey("epicai-guilds", "assignment_turnin_operations"),
                AssignmentTurnInMarkerJournal.encode(List.of(priorOperationId))
        );
        runtimeService();
        AssignmentTurnInPreparation preparation = assignmentPreparation(playerId, original);
        AssignmentTurnInReceipt receipt = debitedAssignmentReceipt(preparation);
        AtomicInteger continuations = new AtomicInteger();

        invokeRecoveredAssignmentInventory(player, receipt, continuations::incrementAndGet);

        assertThat(repository.assignmentTurnInReceipt(receipt.operationId()).state())
                .isEqualTo(AssignmentTurnInReceipt.State.DEBITED);
        assertThat(inventory.snapshot()).containsExactly(original);
        assertThat(inventory.writeCount()).isEqualTo(2);
        assertThat(playerData.get(new NamespacedKey(
                "epicai-guilds", "assignment_turnin_operations")))
                .isEqualTo(AssignmentTurnInMarkerJournal.encode(List.of(priorOperationId)));
        assertThat(repository.assignments(playerId).getFirst().progress()).isZero();
        assertThat(repository.guildStock("miner")).isEmpty();
        assertThat(quarantined("assignmentTurnInQuarantined", playerId)).isTrue();
        assertThat(continuations).hasValue(0);
    }

    @Test
    void recoveredAssignmentUnprovableRollbackStaysRecoveringQuarantined()
            throws Exception {
        UUID playerId = member();
        ItemStack[] original = {new AtomicPlannerTestStack(Material.STONE, 3), null};
        FailingInventory inventory = new FailingInventory(original, Integer.MAX_VALUE);
        Player player = player(playerId, "Sam", inventory.proxy());
        onlinePlayers.put(playerId, player);
        runtimeService();
        AssignmentTurnInPreparation preparation = assignmentPreparation(playerId, original);
        AssignmentTurnInReceipt receipt = debitedAssignmentReceipt(preparation);
        AtomicInteger continuations = new AtomicInteger();

        invokeRecoveredAssignmentInventory(player, receipt, continuations::incrementAndGet);

        assertThat(repository.assignmentTurnInReceipt(receipt.operationId()).state())
                .isEqualTo(AssignmentTurnInReceipt.State.RECOVERING);
        assertThat(inventory.writeCount()).isEqualTo(2);
        assertThat(playerData.get(new NamespacedKey(
                "epicai-guilds", "assignment_turnin_operations")))
                .isEqualTo("quarantined:" + receipt.operationId());
        assertThat(repository.assignments(playerId).getFirst().progress()).isZero();
        assertThat(repository.guildStock("miner")).isEmpty();
        assertThat(quarantined("assignmentTurnInQuarantined", playerId)).isTrue();
        assertThat(continuations).hasValue(0);
    }

    private EpicAiGuildsServiceBundle runtimeBundle() throws Exception {
        runtimeService(true);
        Constructor<EpicAiGuildsServiceBundle> constructor =
                EpicAiGuildsServiceBundle.class.getDeclaredConstructor(
                        ai.epic.guilds.EpicAiGuildsPlugin.class,
                        GuildService.class,
                        LeaderService.class,
                        BuffService.class,
                        ai.epic.guilds.command.AdminCommand.class,
                        ai.epic.guilds.command.GuildCommand.class,
                        LegacyItemMarkerRekeyer.class
                );
        constructor.setAccessible(true);
        return constructor.newInstance(null, service, null, null, null, null, null);
    }

    private GuildService runtimeService() throws Exception {
        return runtimeService(false);
    }

    private GuildService runtimeService(boolean asynchronous) throws Exception {
        JavaPlugin plugin = testPlugin();
        asyncRepository = asynchronous ? new AsyncGuildRepository(repository) : null;
        service = new GuildService(
                plugin,
                repository,
                asyncRepository,
                new MessageService(),
                Clock.fixed(NOW.plusSeconds(30), ZoneOffset.UTC)
        );
        service.setCatalog(catalog());
        service.setEconomy(ai.epic.guilds.economy.TestEconomy.seedEconomy());
        return service;
    }

    private InventoryPaymentPlanner.PaymentPlan paidPlan(ItemStack[] original) {
        return InventoryPaymentPlanner.plan(
                original,
                List.of(new JoinRequirement(
                        "diamonds",
                        Set.of(Material.DIAMOND),
                        2
                ))
        ).orElseThrow();
    }

    private PaidMembershipReceipt applyingPaidMembershipReceipt(
            UUID playerId,
            InventoryPaymentPlanner.PaymentPlan payment
    ) {
        UUID operationId = UUID.randomUUID();
        MembershipMutation mutation = MembershipMutation.join(
                operationId,
                playerId,
                "Sam",
                "miner",
                payment.removedItems(),
                List.of(),
                NOW,
                NOW.plusSeconds(600),
                NOW
        );
        repository.preparePaidMembershipReceipt(mutation, payment.removedItems(), NOW);
        return repository.markPaidMembershipReceiptApplying(
                operationId, NOW.plusSeconds(1));
    }

    private PaidMembershipReceipt debitedPaidMembershipReceipt(
            UUID playerId,
            InventoryPaymentPlanner.PaymentPlan payment
    ) {
        PaidMembershipReceipt applying = applyingPaidMembershipReceipt(playerId, payment);
        return repository.markPaidMembershipReceiptDebited(
                applying.operationId(), NOW.plusSeconds(2));
    }

    private AssignmentTurnInPreparation assignmentPreparation(
            UUID playerId,
            ItemStack[] original
    ) {
        TaskDefinition deliveryTask = new TaskDefinition(
                "stone-delivery",
                TaskType.DELIVER_ITEM,
                "Deliver stone",
                1,
                5,
                25,
                Set.of(Material.STONE),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of()
        );
        ActiveAssignment assignment = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(deliveryTask),
                NOW.minusSeconds(30),
                NOW.plusSeconds(600)
        ).getFirst();
        AssignmentDeliveryPlanner.DeliveryPlan delivery = AssignmentDeliveryPlanner.plan(
                original,
                List.of(assignment),
                NOW,
                ignored -> null
        );
        GuildCatalog activeCatalog = catalog();
        GuildDefinition guild = activeCatalog.guild("miner").orElseThrow();
        AssignmentStreak streak = repository.assignmentStreak(playerId, "miner", NOW);
        return AssignmentTurnInPreparation.prepare(
                UUID.randomUUID(),
                repository.findPlayer(playerId),
                guild,
                activeCatalog,
                List.of(assignment),
                streak,
                delivery,
                delivery.debit(),
                NOW,
                LocalDate.of(2026, 7, 14)
        );
    }

    private AssignmentTurnInReceipt applyingAssignmentReceipt(
            AssignmentTurnInPreparation preparation
    ) {
        repository.prepareAssignmentTurnInReceipt(preparation.mutation(), NOW);
        return repository.markAssignmentTurnInReceiptApplying(
                preparation.mutation().operationId(), NOW.plusSeconds(1));
    }

    private AssignmentTurnInReceipt debitedAssignmentReceipt(
            AssignmentTurnInPreparation preparation
    ) {
        AssignmentTurnInReceipt applying = applyingAssignmentReceipt(preparation);
        return repository.markAssignmentTurnInReceiptDebited(
                applying.operationId(), NOW.plusSeconds(2));
    }

    private void invokePaidMembershipInventory(
            Player player,
            InventoryPaymentPlanner.PaymentPlan payment,
            PaidMembershipReceipt receipt
    ) throws Exception {
        Method method = GuildService.class.getDeclaredMethod(
                "applyPaidMembershipInventory",
                Player.class,
                GuildDefinition.class,
                MembershipMutation.Action.class,
                InventoryPaymentPlanner.PaymentPlan.class,
                PaidMembershipReceipt.class
        );
        method.setAccessible(true);
        method.invoke(
                service,
                player,
                catalog().guild("miner").orElseThrow(),
                MembershipMutation.Action.JOIN,
                payment,
                receipt
        );
    }

    private void invokeAssignmentInventory(
            Player player,
            AssignmentTurnInPreparation preparation,
            AssignmentTurnInReceipt receipt
    ) throws Exception {
        Method method = GuildService.class.getDeclaredMethod(
                "applyAssignmentTurnInInventory",
                Player.class,
                GuildDefinition.class,
                AssignmentTurnInPreparation.class,
                AssignmentTurnInReceipt.class
        );
        method.setAccessible(true);
        method.invoke(
                service,
                player,
                catalog().guild("miner").orElseThrow(),
                preparation,
                receipt
        );
    }

    private void invokeRecoveredPaidMembershipInventory(
            Player player,
            PaidMembershipReceipt receipt,
            Runnable continuation
    ) throws Exception {
        Method method = GuildService.class.getDeclaredMethod(
                "reapplyRecoveredPaidMembershipDebit",
                Player.class,
                PaidMembershipReceipt.class,
                UUID.class,
                Runnable.class
        );
        method.setAccessible(true);
        method.invoke(service, player, receipt, UUID.randomUUID(), continuation);
    }

    private void invokeRecoveredAssignmentInventory(
            Player player,
            AssignmentTurnInReceipt receipt,
            Runnable continuation
    ) throws Exception {
        Method method = GuildService.class.getDeclaredMethod(
                "reapplyRecoveredAssignmentTurnInDebit",
                Player.class,
                AssignmentTurnInReceipt.class,
                UUID.class,
                Runnable.class
        );
        method.setAccessible(true);
        method.invoke(service, player, receipt, UUID.randomUUID(), continuation);
    }

    @SuppressWarnings("unchecked")
    private boolean quarantined(String fieldName, UUID playerId) throws Exception {
        Field field = GuildService.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        return ((Set<UUID>) field.get(service)).contains(playerId);
    }

    private void beginMembershipMutation(UUID playerId) throws Exception {
        assertThat(membershipMutationGate().tryBegin(playerId)).isTrue();
    }

    private void beginAssignmentMutation(UUID playerId) throws Exception {
        beginMembershipMutation(playerId);
        assignmentProgressBuffer().begin(playerId);
    }

    private void assertAssignmentMutationReleased(UUID playerId) throws Exception {
        assertThat(membershipMutationGate().isActive(playerId)).isFalse();
        assertThat(assignmentProgressBuffer().bufferIfActive(
                playerId,
                new AssignmentProgressBuffer.Progress(
                        TaskType.BREAK_BLOCK,
                        Material.STONE,
                        null,
                        null,
                        Set.of(),
                        null,
                        1
                )
        )).isFalse();
    }

    private PlayerMutationGate membershipMutationGate() throws Exception {
        Field field = GuildService.class.getDeclaredField("membershipMutationGate");
        field.setAccessible(true);
        return (PlayerMutationGate) field.get(service);
    }

    private AssignmentProgressBuffer assignmentProgressBuffer() throws Exception {
        Field field = GuildService.class.getDeclaredField("assignmentProgressBuffer");
        field.setAccessible(true);
        return (AssignmentProgressBuffer) field.get(service);
    }

    private UUID member() {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(60));
        return playerId;
    }

    private void reopenRepository() {
        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);
    }

    private void await(BooleanSupplier condition) throws Exception {
        await(condition, () -> "condition remained false");
    }

    private void await(BooleanSupplier condition, Supplier<String> diagnostic) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10L);
        }
        assertThat(condition.getAsBoolean())
                .as("recovery completed before timeout: %s", diagnostic.get())
                .isTrue();
    }

    private Player player(UUID playerId, String playerName) {
        return player(playerId, playerName, null);
    }

    private Player player(
            UUID playerId,
            String playerName,
            PlayerInventory inventory
    ) {
        PersistentDataContainer persistentData = persistentData();
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "getName" -> playerName;
                    case "getInventory" -> inventory;
                    case "getPersistentDataContainer" -> persistentData;
                    case "isConnected" -> true;
                    case "isOnline" -> false;
                    case "playerListName" -> null;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "RestartPlayer[" + playerName + "]";
                    default -> defaultValue(method.getReturnType());
                }
        );
    }

    private PersistentDataContainer persistentData() {
        return (PersistentDataContainer) Proxy.newProxyInstance(
                PersistentDataContainer.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "set" -> {
                        playerData.put((NamespacedKey) arguments[0], arguments[2]);
                        yield null;
                    }
                    case "has" -> playerData.containsKey((NamespacedKey) arguments[0]);
                    case "get" -> playerData.get((NamespacedKey) arguments[0]);
                    case "getOrDefault" -> playerData.getOrDefault(
                            (NamespacedKey) arguments[0], arguments[2]);
                    case "remove" -> {
                        playerData.remove((NamespacedKey) arguments[0]);
                        yield null;
                    }
                    case "getKeys" -> Set.copyOf(playerData.keySet());
                    case "isEmpty" -> playerData.isEmpty();
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "PersistentPlayerData";
                    default -> defaultValue(method.getReturnType());
                }
        );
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
                    case "getPlayer" -> arguments != null
                            && arguments.length == 1
                            && arguments[0] instanceof UUID playerId
                            ? onlinePlayers.get(playerId)
                            : null;
                    case "getOnlinePlayers" -> List.copyOf(onlinePlayers.values());
                    case "getLogger" -> TEST_LOGGER;
                    case "getName" -> "RestartTestServer";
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
        TestPlugin plugin = (TestPlugin) unsafe.allocateInstance(TestPlugin.class);
        setJavaPluginField(plugin, "server", server);
        setJavaPluginField(plugin, "isEnabled", true);
        setJavaPluginField(plugin, "logger", TEST_LOGGER);
        PluginMeta metadata = (PluginMeta) Proxy.newProxyInstance(
                PluginMeta.class.getClassLoader(),
                new Class<?>[] {PluginMeta.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getName" -> testPluginName();
                    case "namespace" -> "epicai-guilds";
                    case "getVersion" -> "test";
                    default -> defaultValue(method.getReturnType());
                }
        );
        setJavaPluginField(plugin, "pluginMeta", metadata);
        return plugin;
    }

    private void setJavaPluginField(JavaPlugin plugin, String name, Object value)
            throws ReflectiveOperationException {
        Field field = JavaPlugin.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(plugin, value);
    }

    @SuppressWarnings("unchecked")
    private String recoveryInternals(UUID playerId) {
        try {
            Field hydrationField = GuildService.class.getDeclaredField("hydrationGate");
            hydrationField.setAccessible(true);
            PlayerHydrationGate hydration = (PlayerHydrationGate) hydrationField.get(service);
            Field membershipField = GuildService.class.getDeclaredField("membershipMutationGate");
            membershipField.setAccessible(true);
            PlayerMutationGate membership = (PlayerMutationGate) membershipField.get(service);
            Field quarantineField = GuildService.class.getDeclaredField("atomicBenefitQuarantined");
            quarantineField.setAccessible(true);
            Set<UUID> quarantined = (Set<UUID>) quarantineField.get(service);
            return "hydrating=" + hydration.isActive(playerId)
                    + ", membership=" + membership.isActive(playerId)
                    + ", quarantined=" + quarantined.contains(playerId);
        } catch (ReflectiveOperationException ex) {
            return "diagnostic-failed=" + ex;
        }
    }

    private String testPluginName() {
        return "EpicAI-Guilds";
    }

    private GuildCatalog catalog() {
        GuildDefinition miner = new GuildDefinition(
                "miner",
                "Mining",
                "Miner",
                Material.DIAMOND_PICKAXE,
                Map.of(1, 0, 2, 100),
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
                Map.of("miner", miner),
                1,
                Duration.ofHours(24),
                4.5,
                Duration.ofSeconds(30),
                false,
                true,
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

    private static ItemStack[] copyContents(ItemStack[] contents) {
        ItemStack[] copy = new ItemStack[contents.length];
        for (int index = 0; index < contents.length; index++) {
            copy[index] = contents[index] == null ? null : contents[index].clone();
        }
        return copy;
    }

    private static final class FailingInventory {
        private final AtomicInteger failuresRemaining;
        private final AtomicInteger writes = new AtomicInteger();
        private ItemStack[] contents;

        private FailingInventory(ItemStack[] contents, int failures) {
            this.contents = copyContents(contents);
            this.failuresRemaining = new AtomicInteger(failures);
        }

        private PlayerInventory proxy() {
            return (PlayerInventory) Proxy.newProxyInstance(
                    PlayerInventory.class.getClassLoader(),
                    new Class<?>[] {PlayerInventory.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "getStorageContents" -> snapshot();
                        case "setStorageContents" -> {
                            writes.incrementAndGet();
                            contents = copyContents((ItemStack[]) arguments[0]);
                            if (failuresRemaining.getAndUpdate(value ->
                                    value == Integer.MAX_VALUE ? value : Math.max(0, value - 1)) > 0) {
                                throw new IllegalStateException("injected inventory publication failure");
                            }
                            yield null;
                        }
                        case "equals" -> proxy == arguments[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> "FailingInventory";
                        default -> defaultValue(method.getReturnType());
                    }
            );
        }

        private ItemStack[] snapshot() {
            return copyContents(contents);
        }

        private int writeCount() {
            return writes.get();
        }
    }

    private static final class TestPlugin extends JavaPlugin {
        private TestPlugin() {
            throw new UnsupportedOperationException("allocated without constructor");
        }
    }
}
