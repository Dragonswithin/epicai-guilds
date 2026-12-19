package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.api.GuildApiResponse;
import ai.epic.guilds.api.GuildApiResult;
import ai.epic.guilds.api.event.GuildAssignmentTurnInCommittedEvent;
import ai.epic.guilds.api.event.GuildAssignmentTurnInEvent;
import ai.epic.guilds.api.event.GuildKitClaimCommittedEvent;
import ai.epic.guilds.api.event.GuildKitClaimEvent;
import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.JoinRequirement;
import ai.epic.guilds.domain.KitDefinition;
import ai.epic.guilds.domain.MannequinDefinition;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import ai.epic.guilds.spi.MutationBoundary;
import ai.epic.guilds.storage.AssignmentTurnInReceipt;
import ai.epic.guilds.storage.AtomicBenefitReceipt;
import ai.epic.guilds.storage.GuildRepository;
import ai.epic.guilds.storage.PaidMembershipReceipt;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.PluginManager;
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
 * Covers {@code GuildService}'s live atomic flows with a scripted player: {@code MutationBoundaryHolds}
 * (a paid membership, Assignment or Kit held at its boundary is spent and suspends before its
 * publication or callback), and a paid join settled in the session that paid it once its debit was
 * saved, or left committed for the next login's recovery when that save failed.
 */
@ResourceLock("bukkit-server-singleton")
class MutationBoundaryHoldServiceFlowTest {
    private static final Instant NOW = Instant.parse("2026-07-15T08:00:00Z");
    private static final Logger LOGGER = Logger.getLogger(
            MutationBoundaryHoldServiceFlowTest.class.getName());

    static {
        LOGGER.setUseParentHandlers(false);
    }

    @TempDir
    Path tempDir;

    private final OneShotMutationBoundaryHold hold = new OneShotMutationBoundaryHold();
    private final Map<UUID, Player> onlinePlayers = new ConcurrentHashMap<>();
    private final Map<Class<?>, AtomicInteger> eventCounts = new ConcurrentHashMap<>();
    private GuildRepository repository;
    private GuildService service;
    private BukkitEpicAiGuildsApi api;
    private JavaPlugin plugin;
    private Server server;
    private Field bukkitServerField;
    private Object previousBukkitServer;

    @BeforeEach
    void setUp() throws Exception {
        installBukkitServer();
        repository = new GuildRepository();
        repository.open(tempDir.toFile());
        plugin = testPlugin();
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
    void paidMembershipDebitedHoldIsSpentAndSuspendsBeforePublication()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        LivePlayerHarness player = livePlayer(
                playerId,
                new AtomicPlannerTestStack(Material.COBBLESTONE, 2)
        );
        onlinePlayers.put(playerId, player.player());
        cache(repository.getOrCreatePlayer(playerId, "Sam", NOW), List.of());
        hold.arm(MutationBoundary.PAID_MEMBERSHIP_DEBITED, playerId, null);

        service.handleGuildMenuAction(player.player(), "miner", GuildMenuHolder.Action.APPLY);

        PaidMembershipReceipt receipt = repository.unsettledPaidMembershipReceipt(playerId);
        assertThat(hold.armed()).isFalse();
        assertThat(receipt).isNotNull();
        assertThat(receipt.state()).isEqualTo(PaidMembershipReceipt.State.DEBITED);
        assertThat(repository.findPlayer(playerId).hasGuild()).isFalse();
        assertThat(cachedState(playerId).hasGuild()).isFalse();
        assertThat(player.inventoryWrites()).isEqualTo(1);
        assertThat(player.saveCalls()).isEqualTo(1);
        assertThat(player.amount(Material.COBBLESTONE)).isZero();
        assertThat(mutationGate().isActive(playerId)).isTrue();
    }

    @Test
    void aPaidJoinWhoseDebitWasSavedIsSettledInTheSameSession() throws Exception {
        UUID playerId = UUID.randomUUID();
        LivePlayerHarness player = livePlayer(
                playerId,
                new AtomicPlannerTestStack(Material.COBBLESTONE, 2)
        );
        onlinePlayers.put(playerId, player.player());
        cache(repository.getOrCreatePlayer(playerId, "Sam", NOW), List.of());

        service.handleGuildMenuAction(player.player(), "miner", GuildMenuHolder.Action.APPLY);

        assertThat(repository.findPlayer(playerId).guildId()).isEqualTo("miner");
        assertThat(repository.unsettledPaidMembershipReceipt(playerId))
                .as("no paid receipt is left waiting for the next login")
                .isNull();
        assertThat(player.persistentKeys()).as("the paid-join marker is cleared").isEmpty();
        assertThat(player.saveCalls()).as("saved after the debit and after the marker is cleared").isEqualTo(2);
        assertThat(player.amount(Material.COBBLESTONE)).isZero();
        assertThat(mutationGate().isActive(playerId)).isFalse();
    }

    @Test
    void anInSessionSettledJoinIsNeverSettledOrDebitedTwice() throws Exception {
        UUID playerId = UUID.randomUUID();
        LivePlayerHarness player = livePlayer(
                playerId,
                new AtomicPlannerTestStack(Material.COBBLESTONE, 2)
        );
        onlinePlayers.put(playerId, player.player());
        cache(repository.getOrCreatePlayer(playerId, "Sam", NOW), List.of());

        service.handleGuildMenuAction(player.player(), "miner", GuildMenuHolder.Action.APPLY);

        UUID operationId = onlyPaidReceipt(playerId);
        PaidMembershipReceipt settled = repository.paidMembershipReceipt(operationId);
        assertThat(settled.state()).isEqualTo(PaidMembershipReceipt.State.SETTLED);
        int inventoryWrites = player.inventoryWrites();

        // A later login's recovery, or a repeated settle, finds the receipt settled: settling
        // again changes nothing, and with the marker gone the policy only loads.
        PaidMembershipReceipt again = repository.settlePaidMembershipReceipt(operationId, NOW.plusSeconds(60));
        assertThat(again.state()).isEqualTo(PaidMembershipReceipt.State.SETTLED);
        assertThat(again.settledAt()).isEqualTo(settled.settledAt());
        assertThat(PaidMembershipRecoveryPolicy.decide(
                PaidMembershipRecoveryPolicy.Context.FRESH_JOIN, false, again.state()))
                .isEqualTo(PaidMembershipRecoveryPolicy.Action.LOAD);
        assertThat(player.inventoryWrites()).isEqualTo(inventoryWrites);
        assertThat(repository.findPlayer(playerId).guildId()).isEqualTo("miner");
    }

    @Test
    void aCrashBeforeTheMarkerClearIsSavedOnlyClearsTheMarkerAtTheNextLogin() throws Exception {
        UUID playerId = UUID.randomUUID();
        LivePlayerHarness player = livePlayer(
                playerId,
                new AtomicPlannerTestStack(Material.COBBLESTONE, 2)
        );
        player.failSavesAfter(1);
        onlinePlayers.put(playerId, player.player());
        cache(repository.getOrCreatePlayer(playerId, "Sam", NOW), List.of());

        service.handleGuildMenuAction(player.player(), "miner", GuildMenuHolder.Action.APPLY);

        // The debit's save worked and the receipt was settled in SQLite; the save after the
        // marker was cleared failed, so the data on disk still holds the marker. That pair is
        // cleanup at the next login, never a second settle or a second debit.
        PaidMembershipReceipt receipt = repository.paidMembershipReceipt(onlyPaidReceipt(playerId));
        assertThat(receipt.state()).isEqualTo(PaidMembershipReceipt.State.SETTLED);
        assertThat(player.saveCalls()).isEqualTo(2);
        assertThat(PaidMembershipRecoveryPolicy.decide(
                PaidMembershipRecoveryPolicy.Context.FRESH_JOIN, true, receipt.state()))
                .isEqualTo(PaidMembershipRecoveryPolicy.Action.CLEAR_MARKER_LOAD);
    }

    @Test
    void aPaidJoinWhoseDebitSaveFailedWaitsForTheNextLogin() throws Exception {
        UUID playerId = UUID.randomUUID();
        LivePlayerHarness player = livePlayer(
                playerId,
                new AtomicPlannerTestStack(Material.COBBLESTONE, 2)
        );
        player.failSaves();
        onlinePlayers.put(playerId, player.player());
        cache(repository.getOrCreatePlayer(playerId, "Sam", NOW), List.of());

        service.handleGuildMenuAction(player.player(), "miner", GuildMenuHolder.Action.APPLY);

        assertThat(repository.findPlayer(playerId).guildId()).isEqualTo("miner");
        PaidMembershipReceipt receipt = repository.unsettledPaidMembershipReceipt(playerId);
        assertThat(receipt).isNotNull();
        assertThat(receipt.state()).isEqualTo(PaidMembershipReceipt.State.COMMITTED);
        assertThat(player.persistentKeys()).as("the marker stays for the next login's recovery").isNotEmpty();
    }

    @Test
    void assignmentDebitedHoldIsSpentAndSuspendsBeforeCommitEvent()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        LivePlayerHarness player = livePlayer(
                playerId,
                new AtomicPlannerTestStack(Material.COBBLESTONE, 2)
        );
        onlinePlayers.put(playerId, player.player());
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        ActiveAssignment assignment = repository.replaceAssignments(
                playerId,
                "miner",
                List.of(deliveryTask()),
                NOW.minusSeconds(60),
                NOW.plus(Duration.ofDays(1))
        ).getFirst();
        cache(repository.findPlayer(playerId), List.of(assignment));
        hold.arm(MutationBoundary.ASSIGNMENT_TURN_IN_DEBITED, playerId, null);

        service.turnInAssignments(player.player());

        AssignmentTurnInReceipt receipt = repository.unsettledAssignmentTurnInReceipt(playerId);
        assertThat(hold.armed()).isFalse();
        assertThat(receipt).isNotNull();
        assertThat(receipt.state()).isEqualTo(AssignmentTurnInReceipt.State.DEBITED);
        assertThat(repository.assignments(playerId)).singleElement().satisfies(stored -> {
            assertThat(stored.progress()).isZero();
            assertThat(stored.turnedIn()).isFalse();
        });
        assertThat(player.inventoryWrites()).isEqualTo(1);
        assertThat(player.saveCalls()).isEqualTo(1);
        assertThat(player.amount(Material.COBBLESTONE)).isZero();
        assertThat(eventCount(GuildAssignmentTurnInEvent.class)).isEqualTo(1);
        assertThat(eventCount(GuildAssignmentTurnInCommittedEvent.class)).isZero();
        assertThat(mutationGate().isActive(playerId)).isTrue();
    }

    @Test
    void kitAppliedHoldIsSpentAndSuspendsTrustedCallbackAndPublication()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        LivePlayerHarness player = livePlayer(playerId);
        onlinePlayers.put(playerId, player.player());
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(120));
        repository.setProgress(playerId, 0, 1, NOW.minusSeconds(60));
        cache(repository.findPlayer(playerId), List.of());
        hold.arm(MutationBoundary.ATOMIC_BENEFIT_APPLIED, playerId, "KIT_CLAIM");
        List<GuildApiResponse<GuildApiResult>> responses = new ArrayList<>();

        api.claimKit(
                operationId,
                player.player(),
                "starter",
                "acceptance-flow-test",
                responses::add
        );

        AtomicBenefitReceipt receipt = repository.atomicBenefitReceipt(operationId);
        assertThat(hold.armed()).isFalse();
        assertThat(receipt).isNotNull();
        assertThat(receipt.state()).isEqualTo(AtomicBenefitReceipt.State.APPLIED);
        assertThat(receipt.playerDataAmbiguous()).isFalse();
        assertThat(responses).as("trusted callback must remain suspended").isEmpty();
        assertThat(repository.kitCooldowns(playerId, "miner")).isEmpty();
        assertThat(player.inventoryWrites()).isEqualTo(1);
        assertThat(player.saveCalls()).isEqualTo(1);
        assertThat(eventCount(GuildKitClaimEvent.class)).isEqualTo(1);
        assertThat(eventCount(GuildKitClaimCommittedEvent.class)).isZero();
        assertThat(mutationGate().isActive(playerId)).isTrue();
    }

    private int eventCount(Class<? extends Event> type) {
        AtomicInteger count = eventCounts.get(type);
        return count == null ? 0 : count.get();
    }

    private PlayerMutationGate mutationGate() throws ReflectiveOperationException {
        Field field = GuildService.class.getDeclaredField("membershipMutationGate");
        field.setAccessible(true);
        return (PlayerMutationGate) field.get(service);
    }

    private PlayerGuildState cachedState(UUID playerId) throws ReflectiveOperationException {
        return (PlayerGuildState) mapField("stateCache").get(playerId);
    }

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
                    case "getServicesManager" -> hold.servicesManager(() -> plugin);
                    case "getPlayer" -> arguments != null
                            && arguments.length == 1
                            && arguments[0] instanceof UUID playerId
                            ? onlinePlayers.get(playerId)
                            : null;
                    case "getOnlinePlayers" -> List.copyOf(onlinePlayers.values());
                    case "getLogger" -> LOGGER;
                    case "getName" -> "MutationBoundaryHoldTestServer";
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
        Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Unsafe unsafe = (Unsafe) unsafeField.get(null);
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
            throws ReflectiveOperationException {
        Field field = JavaPlugin.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private UUID onlyPaidReceipt(UUID playerId) throws Exception {
        try (java.sql.Connection connection = java.sql.DriverManager.getConnection(
                "jdbc:sqlite:" + tempDir.resolve("guilds.db").toAbsolutePath());
                java.sql.PreparedStatement statement = connection.prepareStatement(
                        "SELECT operation_id FROM paid_membership_receipts WHERE player_uuid = ?")) {
            statement.setString(1, playerId.toString());
            try (java.sql.ResultSet rows = statement.executeQuery()) {
                assertThat(rows.next()).as("one paid receipt").isTrue();
                UUID operationId = UUID.fromString(rows.getString(1));
                assertThat(rows.next()).as("only one paid receipt").isFalse();
                return operationId;
            }
        }
    }

    private LivePlayerHarness livePlayer(UUID playerId, ItemStack... contents) {
        return new LivePlayerHarness(playerId, contents);
    }

    private TaskDefinition deliveryTask() {
        return new TaskDefinition(
                "cobblestone_delivery",
                TaskType.DELIVER_ITEM,
                "Deliver cobblestone",
                1,
                2,
                20,
                Set.of(Material.COBBLESTONE),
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
                Map.of(1, 0, 2, 100),
                List.of(new JoinRequirement(
                        "Cobblestone",
                        Set.of(Material.COBBLESTONE),
                        2
                )),
                List.of(deliveryTask()),
                List.of(),
                Map.of("starter", new KitDefinition(
                        "starter",
                        "Starter",
                        1,
                        Duration.ofHours(1),
                        List.of()
                )),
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
                false,
                Duration.ofSeconds(5),
                List.of(2),
                5,
                0.5,
                Material.DIAMOND
        );
    }

    private static ItemStack[] copyContents(ItemStack[] source) {
        ItemStack[] copy = new ItemStack[source.length];
        for (int index = 0; index < source.length; index++) {
            copy[index] = source[index] == null ? null : source[index].clone();
        }
        return copy;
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

    private final class LivePlayerHarness {
        private final AtomicInteger inventoryWrites = new AtomicInteger();
        private final AtomicInteger saveCalls = new AtomicInteger();
        private volatile int failSavesAfter = Integer.MAX_VALUE;
        private final Map<org.bukkit.NamespacedKey, Object> persistentValues =
                new ConcurrentHashMap<>();
        private ItemStack[] contents = new ItemStack[36];
        private final Player player;

        private LivePlayerHarness(UUID playerId, ItemStack... initialContents) {
            System.arraycopy(
                    copyContents(initialContents),
                    0,
                    contents,
                    0,
                    initialContents.length
            );
            PersistentDataContainer persistentData = (PersistentDataContainer) Proxy.newProxyInstance(
                    PersistentDataContainer.class.getClassLoader(),
                    new Class<?>[] {PersistentDataContainer.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "set" -> {
                            persistentValues.put(
                                    (org.bukkit.NamespacedKey) arguments[0], arguments[2]);
                            yield null;
                        }
                        case "has" -> persistentValues.containsKey(
                                (org.bukkit.NamespacedKey) arguments[0]);
                        case "get" -> persistentValues.get(
                                (org.bukkit.NamespacedKey) arguments[0]);
                        case "getOrDefault" -> persistentValues.getOrDefault(
                                (org.bukkit.NamespacedKey) arguments[0], arguments[2]);
                        case "remove" -> {
                            persistentValues.remove((org.bukkit.NamespacedKey) arguments[0]);
                            yield null;
                        }
                        case "getKeys" -> Set.copyOf(persistentValues.keySet());
                        case "isEmpty" -> persistentValues.isEmpty();
                        case "equals" -> proxy == arguments[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> "AtomicAcceptancePersistentData";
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
                        case "toString" -> "AtomicAcceptanceInventory";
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
                        case "toString" -> "AtomicAcceptanceWorld";
                        default -> defaultValue(method.getReturnType());
                    }
            );
            player = (Player) Proxy.newProxyInstance(
                    Player.class.getClassLoader(),
                    new Class<?>[] {Player.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "getUniqueId" -> playerId;
                        case "getName" -> "Sam";
                        case "getInventory" -> inventory;
                        case "getPersistentDataContainer" -> persistentData;
                        case "saveData" -> {
                            if (saveCalls.incrementAndGet() > failSavesAfter) {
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
                        case "toString" -> "AtomicAcceptancePlayer[Sam]";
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

        private int saveCalls() {
            return saveCalls.get();
        }

        private void failSaves() {
            failSavesAfter(0);
        }

        /** Every save after the first {@code saves} throws. */
        private void failSavesAfter(int saves) {
            failSavesAfter = saves;
        }

        private Set<org.bukkit.NamespacedKey> persistentKeys() {
            return Set.copyOf(persistentValues.keySet());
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
            return LOGGER;
        }
    }
}
