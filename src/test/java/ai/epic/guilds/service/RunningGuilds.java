package ai.epic.guilds.service;

import ai.epic.guilds.EpicAiGuildsPlugin;
import ai.epic.guilds.RecordedLog;
import ai.epic.guilds.api.EpicAiGuildsApi;
import ai.epic.guilds.command.AdminCommand;
import ai.epic.guilds.config.GuildConfigLoader;
import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.config.SettingsFiles;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.domain.Leveling;
import ai.epic.guilds.economy.TestEconomy;
import ai.epic.guilds.storage.AsyncGuildRepository;
import ai.epic.guilds.storage.GuildRepository;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import sun.misc.Unsafe;

/**
 * Guilds as it runs, without a server: a real {@link GuildService} and {@link LeaderService} with
 * the shipped {@code config.yml} over a real {@code guilds.db}, the storage thread, and a server
 * thread of its own, behind just enough of Bukkit for players to join, act and leave in one world.
 * The leaders' bodies are those of a {@link FakeLeaderRuntimePlatform}.
 *
 * <p>Bukkit names players, their places and their marks on the server thread only. A lookup from any
 * other thread fails and is kept in {@link #trespasses}, so a test sees a race that a real server
 * would only sometimes show. What players are told, which menu they have open, which events are called
 * and what the plugin logs is recorded, and the clock stands still until a test moves it. Players
 * have only what {@link #carry} gave them.
 *
 * <p>It installs itself as {@code Bukkit.getServer()}: hold the {@code bukkit-server-singleton}
 * resource lock. {@link #close} restores the previous server and closes the database.
 */
public final class RunningGuilds implements AutoCloseable {
    /** Where the clock stands at first. */
    public static final Instant START = Instant.parse("2026-07-14T19:00:00Z");

    private final RecordedLog log = new RecordedLog();
    private final OpenedMenus menus = new OpenedMenus();
    private final Map<UUID, Player> connected = new ConcurrentHashMap<>();
    private final Set<UUID> operators = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Map<NamespacedKey, Object>> marks = new ConcurrentHashMap<>();
    private final Map<UUID, ItemStack[]> carried = new ConcurrentHashMap<>();
    private final Map<UUID, List<String>> told = new ConcurrentHashMap<>();
    private final Map<UUID, Location> places = new ConcurrentHashMap<>();
    private final List<Event> events = new CopyOnWriteArrayList<>();
    private final List<String> trespasses = new CopyOnWriteArrayList<>();
    private final World world = world();
    private final Path database;
    private final GuildRepository repository = new GuildRepository();
    private final AsyncGuildRepository storage;
    private final MessageService messages = new MessageService();
    private final GuildService guilds;
    private final FakeLeaderRuntimePlatform core = new FakeLeaderRuntimePlatform();
    private final LeaderService leaders;
    private final Server server = server();
    private final EpicAiGuildsPlugin plugin;
    private final Field bukkitServer;
    private final Object previousServer;
    private volatile Thread serverThread;
    private final ExecutorService serverTurns = Executors.newSingleThreadExecutor(work -> {
        serverThread = new Thread(work, "Server thread");
        serverThread.setDaemon(true);
        return serverThread;
    });
    private volatile Instant now = START;
    private volatile boolean disabled;

    private RunningGuilds(File folder) throws Exception {
        database = folder.toPath().resolve("guilds.db");
        bukkitServer = Bukkit.class.getDeclaredField("server");
        bukkitServer.setAccessible(true);
        previousServer = bukkitServer.get(null);
        bukkitServer.set(null, server);
        plugin = plugin(folder);
        repository.open(folder);
        storage = new AsyncGuildRepository(repository);
        messages.load(SettingsFiles.read(Path.of("src/main/resources")).messages());
        MainThreadHandoff mainThread = MainThreadHandoff.forPlugin(plugin);
        guilds = new GuildService(plugin, repository, storage, mainThread, messages, clock());
        guilds.setEconomy(TestEconomy.seedEconomy());
        leaders = new LeaderService(plugin,
                LeaderServiceContext.create(plugin, repository, storage, mainThread, clock(), core));
        GuildCatalog shipped = shippedCatalog();
        onServer(() -> {
            guilds.setCatalog(shipped);
            leaders.setCatalog(shipped);
            return null;
        });
    }

    /** Starts Guilds with an empty database in this folder. */
    public static RunningGuilds open(File folder) throws Exception {
        return new RunningGuilds(folder);
    }

    /** The guilds of the shipped configuration, valued by Core's seed economy. */
    public static GuildCatalog shippedCatalog() {
        return new GuildConfigLoader().load(
                YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());
    }

    public GuildService guilds() {
        return guilds;
    }

    public LeaderService leaders() {
        return leaders;
    }

    /** The public API of this service, as another plugin gets it. */
    public EpicAiGuildsApi api() {
        return new BukkitEpicAiGuildsApi(plugin, guilds, leaders);
    }

    /**
     * The command {@code /epicaiguilds} with these services. Its reload finds a plugin that has not started: that is
     * logged as a warning, and nothing is loaded.
     */
    public AdminCommand adminCommand() {
        AdminCommand command = new AdminCommand(plugin, leaders, guilds,
                new HelGuildsImportService(plugin, repository, storage, MainThreadHandoff.forPlugin(plugin), clock(),
                        new LegacyItemMarkerRekeyer(log.logger()), () -> { }),
                messages);
        command.setCatalog(guilds.catalog());
        return command;
    }

    /** Loads the configuration again with these guilds, as after an edit of {@code config.yml}. */
    public void loadGuilds(Map<String, GuildDefinition> edited) throws Exception {
        onServer(() -> {
            GuildCatalog loaded = guilds.catalog();
            guilds.setCatalog(new GuildCatalog(edited, loaded.assignmentCount(), loaded.assignmentDuration(),
                    loaded.leaderInteractDistance(), loaded.buffRefresh(), loaded.taskScoreboardEnabled(),
                    loaded.taskScoreboardDefaultEnabled(), loaded.taskScoreboardRefresh(),
                    loaded.assignmentCompletionBonusXp(), loaded.assignmentStreakMaxDays(),
                    loaded.assignmentStreakBonusPercentPerDay(), loaded.shopCurrency()));
            return null;
        });
    }

    /** As {@link #loadGuilds}, without the Assignments of one guild that are open at this Guild Level. */
    public void removeAssignmentsOpenAt(String guildId, int level) throws Exception {
        Map<String, GuildDefinition> edited = new LinkedHashMap<>(guilds.catalog().guilds());
        edited.computeIfPresent(guildId, (id, guild) -> new GuildDefinition(id, guild.name(), guild.memberTitle(),
                guild.displayMaterial(), guild.levelThresholds(), guild.joinRequirements(),
                guild.tasks().stream().filter(task -> !task.openAt(level)).toList(), guild.works(), guild.kits(),
                guild.shopTrades(), guild.potionTrades(), guild.buffs(), guild.leader()));
        loadGuilds(edited);
    }

    /**
     * Another service for the same leaders, whose storage has always answered before the server thread
     * goes on, as a fast disk can.
     */
    public LeaderService leadersWithInstantStorage() throws Exception {
        return onServer(() -> {
            LeaderService instant = new LeaderService(plugin, LeaderServiceContext.create(
                    plugin, repository, null, MainThreadHandoff.forPlugin(plugin), clock(), core));
            instant.setCatalog(guilds.catalog());
            instant.restoreLeaders();
            return instant;
        });
    }

    /** As {@link #leadersWithInstantStorage}, for what concerns no player: this service has nobody's data loaded. */
    public GuildService guildsWithInstantStorage() throws Exception {
        return onServer(() -> {
            GuildService instant = new GuildService(
                    plugin, repository, null, MainThreadHandoff.forPlugin(plugin), messages, clock());
            instant.setCatalog(guilds.catalog());
            return instant;
        });
    }

    public MessageService messages() {
        return messages;
    }

    public GuildRepository repository() {
        return repository;
    }

    public AsyncGuildRepository storage() {
        return storage;
    }

    public Server bukkit() {
        return server;
    }

    /** Keeps the storage thread busy until the latch is released, for five seconds at most. */
    public CountDownLatch holdStorage() {
        CountDownLatch release = new CountDownLatch(1);
        storage.run(repository -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        return release;
    }

    /** Runs a task as the plugin's scheduler does: on the server thread, and not at all once disabled. */
    public Executor scheduler() {
        return task -> server.getScheduler().runTask(plugin, task);
    }

    public Clock clock() {
        return new Clock() {
            @Override
            public Instant instant() {
                return now;
            }

            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                throw new UnsupportedOperationException();
            }
        };
    }

    public Instant now() {
        return now;
    }

    public void setNow(Instant instant) {
        now = instant;
    }

    /** Runs something on the server thread and hands back its result or its own exception. */
    public <T> T onServer(Callable<T> work) throws Exception {
        try {
            return serverTurns.submit(work).get(10, TimeUnit.SECONDS);
        } catch (ExecutionException broken) {
            if (broken.getCause() instanceof Exception failure) {
                throw failure;
            }
            throw broken;
        }
    }

    /** Stores a member who is not connected. */
    public UUID member(String name, String guildId, int xp) {
        UUID uuid = UUID.randomUUID();
        repository.joinGuild(uuid, name, guildId, START.minusSeconds(86_400));
        int level = Leveling.levelForXp(shippedCatalog().guild(guildId).orElseThrow().levelThresholds(), xp);
        repository.setProgress(uuid, xp, level, START.minusSeconds(3_600));
        return uuid;
    }

    /** Stores a leader as an earlier run left it, and restores it. EpicAI-Core then says this about its body. */
    public LeaderRecord leader(String guildId, LeaderStanding.Presence presence) throws Exception {
        long id = repository.insertLeader(guildId, world.getName(), world.getKey().asString(), 10.4, 64, -20.2, 90, 5,
                START.minus(Duration.ofDays(1)));
        core.presences.put(id, presence);
        restoreLeaders();
        return leaders.roster().leader(id).orElseThrow();
    }

    /** Restores the leaders, as after a server start, and waits until that is done. */
    public void restoreLeaders() throws Exception {
        CompletableFuture<Object> restored = new CompletableFuture<>();
        onServer(() -> {
            leaders.restoreLeaders(restored::complete);
            return null;
        });
        restored.get(5, TimeUnit.SECONDS);
        storage.barrier().get(5, TimeUnit.SECONDS);
    }

    /** From here on EpicAI-Core refuses to create a leader's body, for this reason. */
    public void refuseLeaderBodies(String why) {
        core.ensureResult = LeaderRuntimePlatform.Registration.fail("refused_by_test", why);
    }

    /** From here on EpicAI-Core refuses to remove this leader's body, for this reason. */
    public void refuseToRemove(LeaderRecord leader, String why) {
        core.refusedRemovals.put(leader.id(), LeaderRuntimePlatform.Operation.fail("refused_by_test", why));
    }

    /** From here on EpicAI-Core refuses to remove any leader's body. */
    void refuseAllRemovals() {
        core.removeResult = LeaderRuntimePlatform.Operation.fail("refused_by_test", "Core keeps every body");
    }

    /** How often EpicAI-Core was asked to create, change or remove a leader's body. */
    public int leaderBodyRequests() {
        return core.ensureCalls + core.updateCalls + core.removeCalls;
    }

    /** Connects a player without telling Guilds, as before the join event. */
    public Player connect(UUID uuid, String name) {
        Player player = player(uuid, name);
        connected.put(uuid, player);
        return player;
    }

    /** Makes a player an operator, who may use the administrative command. */
    public void op(UUID uuid) {
        operators.add(uuid);
    }

    /** Lets a player join, and waits until Guilds has loaded the player's data or paused it. */
    public Player join(UUID uuid, String name) throws Exception {
        Player player = connect(uuid, name);
        onServer(() -> {
            guilds.warmPlayerAfterJoin(player);
            return null;
        });
        await(() -> standing(uuid).loaded() || standing(uuid).pausedRecovery() != null);
        return player;
    }

    /** Puts a connected player somewhere in the world. */
    public void stand(Player player, double x, double y, double z, float yaw, float pitch) {
        places.put(player.getUniqueId(), new Location(world, x, y, z, yaw, pitch));
    }

    /** Leaves a player with exactly these stacks. */
    public void carry(Player player, ItemStack... stacks) {
        carried.put(player.getUniqueId(), Arrays.copyOf(stacks, 36));
    }

    /** The connected player with this UUID, or null. */
    public Player bukkitPlayer(UUID uuid) {
        return connected.get(uuid);
    }

    /** Lets a connected player leave. */
    public void leave(Player player) throws Exception {
        onServer(() -> {
            connected.remove(player.getUniqueId());
            menus.close(player.getUniqueId());
            guilds.forgetPlayer(player);
            return null;
        });
    }

    public PlayerStanding standing(UUID uuid) throws Exception {
        return onServer(() -> guilds.standing(uuid));
    }

    /** Everything Guilds has told this player, as plain text. */
    public List<String> told(UUID uuid) {
        return List.copyOf(told.getOrDefault(uuid, List.of()));
    }

    /** The menu that this player has open: the lines below each item, by the item's name. Empty without one. */
    public Map<String, List<String>> menu(UUID uuid) {
        return menus.text(uuid);
    }

    /** What the plugin has logged. */
    public RecordedLog log() {
        return log;
    }

    /** Every event that Guilds has called. */
    public List<Event> events() {
        return List.copyOf(events);
    }

    /** Puts a mark on a player, as a guild action leaves one until its receipt is settled. */
    public void mark(UUID uuid, String key, Object value) {
        marks(uuid).put(new NamespacedKey("epicai-guilds", key), value);
    }

    public Map<NamespacedKey, Object> marks(UUID uuid) {
        return marks.computeIfAbsent(uuid, ignored -> new ConcurrentHashMap<>());
    }

    /** Lookups that somebody made off the server thread. */
    public List<String> trespasses() {
        return List.copyOf(trespasses);
    }

    /** From here on the scheduler refuses tasks, as for a disabled plugin. */
    public void disable() {
        disabled = true;
    }

    /** Every row of every table, to compare the database before and after something. */
    public Map<String, List<String>> tables() throws SQLException {
        Map<String, List<String>> tables = new TreeMap<>();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             Statement statement = connection.createStatement()) {
            List<String> names = new ArrayList<>();
            try (ResultSet found = statement.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table'")) {
                while (found.next()) {
                    names.add(found.getString(1));
                }
            }
            for (String name : names) {
                List<String> rows = new ArrayList<>();
                try (ResultSet row = statement.executeQuery("SELECT * FROM \"" + name + "\"")) {
                    while (row.next()) {
                        StringBuilder text = new StringBuilder();
                        for (int column = 1; column <= row.getMetaData().getColumnCount(); column++) {
                            text.append(row.getString(column)).append('|');
                        }
                        rows.add(text.toString());
                    }
                }
                tables.put(name, rows);
            }
        }
        return tables;
    }

    /** Waits until something is so, checking off the server thread. */
    public void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.call()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Nothing changed within five seconds");
            }
            Thread.sleep(5L);
        }
    }

    @Override
    public void close() throws Exception {
        storage.close();
        serverTurns.shutdownNow();
        repository.close();
        bukkitServer.set(null, previousServer);
    }

    private void onServerThreadOnly(String lookup) {
        if (Thread.currentThread() != serverThread) {
            trespasses.add(lookup + " on " + Thread.currentThread().getName());
            throw new IllegalStateException(lookup + " off the server thread");
        }
    }

    private static World world() {
        UUID uuid = UUID.randomUUID();
        return proxy(World.class, "World", (method, arguments) -> switch (method.getName()) {
            case "getName" -> "world";
            case "getUID" -> uuid;
            case "getKey", "key" -> NamespacedKey.minecraft("overworld");
            default -> null;
        });
    }

    private Server server() {
        PluginManager plugins = proxy(PluginManager.class, "PluginManager", (method, arguments) ->
                method.getName().equals("callEvent") ? events.add((Event) arguments[0]) : null);
        BukkitTask task = proxy(BukkitTask.class, "Task", (method, arguments) -> null);
        BukkitScheduler scheduler = proxy(BukkitScheduler.class, "Scheduler", (method, arguments) -> {
            if (!method.getName().equals("runTask") && !method.getName().equals("runTaskLater")) {
                return null;
            }
            if (disabled) {
                throw new IllegalPluginAccessException("Plugin attempted to register task while disabled");
            }
            serverTurns.execute((Runnable) arguments[1]);
            return task;
        });
        return proxy(Server.class, "Server", (method, arguments) -> switch (method.getName()) {
            case "isPrimaryThread" -> Thread.currentThread() == serverThread;
            case "getScheduler" -> scheduler;
            case "getPluginManager" -> plugins;
            case "getWorld" -> world.getName().equals(arguments[0]) ? world : null;
            case "getLogger" -> log.logger();
            case "createInventory" -> menus.create((InventoryHolder) arguments[0], (Integer) arguments[1]);
            case "getName", "getVersion", "getBukkitVersion", "getMinecraftVersion" -> "test";
            case "getOnlinePlayers" -> {
                onServerThreadOnly("getOnlinePlayers");
                yield List.copyOf(connected.values());
            }
            case "getPlayer" -> {
                onServerThreadOnly("getPlayer");
                yield arguments[0] instanceof UUID uuid ? connected.get(uuid) : null;
            }
            case "getPlayerExact" -> {
                onServerThreadOnly("getPlayerExact");
                yield connected.values().stream()
                        .filter(player -> player.getName().equalsIgnoreCase((String) arguments[0]))
                        .findFirst().orElse(null);
            }
            case "getOfflinePlayer", "getOfflinePlayerIfCached", "createProfile" ->
                    throw new AssertionError(method.getName() + " can ask Mojang");
            default -> null;
        });
    }

    private Player player(UUID uuid, String name) {
        PersistentDataContainer data = proxy(PersistentDataContainer.class, "Marks", (method, arguments) -> {
            onServerThreadOnly("marks of " + name);
            Map<NamespacedKey, Object> held = marks(uuid);
            return switch (method.getName()) {
                case "has" -> held.containsKey((NamespacedKey) arguments[0]);
                case "get" -> held.get((NamespacedKey) arguments[0]);
                case "getOrDefault" -> held.getOrDefault((NamespacedKey) arguments[0], arguments[2]);
                case "set" -> held.put((NamespacedKey) arguments[0], arguments[2]);
                case "remove" -> held.remove((NamespacedKey) arguments[0]);
                case "getKeys" -> Set.copyOf(held.keySet());
                case "isEmpty" -> held.isEmpty();
                default -> null;
            };
        });
        PlayerInventory inventory = proxy(PlayerInventory.class, "Inventory of " + name, (method, arguments) -> {
            onServerThreadOnly("inventory of " + name);
            return switch (method.getName()) {
                case "getStorageContents" -> carried.getOrDefault(uuid, new ItemStack[36]).clone();
                case "setStorageContents" -> carried.put(uuid, ((ItemStack[]) arguments[0]).clone());
                default -> null;
            };
        });
        return proxy(Player.class, "Player[" + name + "]", (method, arguments) -> switch (method.getName()) {
            case "getUniqueId" -> uuid;
            case "getName" -> name;
            case "isConnected", "isOnline" -> connected.containsKey(uuid);
            case "isOp" -> operators.contains(uuid);
            case "getPersistentDataContainer" -> data;
            case "getInventory" -> inventory;
            case "getWorld" -> world;
            case "openInventory" -> {
                menus.open(uuid, (Inventory) arguments[0]);
                yield null;
            }
            case "closeInventory" -> {
                menus.close(uuid);
                yield null;
            }
            case "getLocation" -> {
                onServerThreadOnly("place of " + name);
                yield places.getOrDefault(uuid, new Location(world, 0.5, 64, 0.5)).clone();
            }
            case "sendMessage" -> {
                told.computeIfAbsent(uuid, ignored -> new CopyOnWriteArrayList<>()).add(plain(arguments[0]));
                yield null;
            }
            default -> null;
        });
    }

    private static String plain(Object message) {
        return message instanceof ComponentLike text
                ? PlainTextComponentSerializer.plainText().serialize(text.asComponent())
                : String.valueOf(message);
    }

    /** The plugin's own main class, neither loaded nor started by a server. */
    private EpicAiGuildsPlugin plugin(File folder) throws ReflectiveOperationException {
        Field unsafe = Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        EpicAiGuildsPlugin allocated =
                (EpicAiGuildsPlugin) ((Unsafe) unsafe.get(null)).allocateInstance(EpicAiGuildsPlugin.class);
        PluginMeta meta = proxy(PluginMeta.class, "PluginMeta", (method, arguments) -> switch (method.getName()) {
            case "getName" -> "EpicAI-Guilds";
            case "namespace" -> "epicai-guilds";
            case "getVersion" -> "test";
            default -> null;
        });
        Map<String, Object> fields = Map.of("server", server, "isEnabled", true, "logger", log.logger(), "pluginMeta", meta,
                "dataFolder", folder);
        for (Map.Entry<String, Object> entry : fields.entrySet()) {
            Field field = JavaPlugin.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(allocated, entry.getValue());
        }
        return allocated;
    }

    @FunctionalInterface
    interface Answer {
        Object to(Method method, Object[] arguments);
    }

    /** An object of a Bukkit type that answers what it is given and nothing, zero or false for the rest. */
    static <T> T proxy(Class<T> type, String name, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (self, method, arguments) -> {
            switch (method.getName()) {
                case "equals" -> {
                    return self == arguments[0];
                }
                case "hashCode" -> {
                    return System.identityHashCode(self);
                }
                case "toString" -> {
                    return name;
                }
                default -> {
                    Object given = answer.to(method, arguments);
                    Class<?> expected = method.getReturnType();
                    if (expected == void.class) {
                        return null;
                    }
                    return given == null && expected.isPrimitive() ? zero(expected) : given;
                }
            }
        }));
    }

    private static Object zero(Class<?> primitive) {
        return primitive == boolean.class ? (Object) false
                : primitive == long.class ? (Object) 0L
                : primitive == double.class ? (Object) 0D
                : primitive == float.class ? (Object) 0F
                : (Object) 0;
    }
}
