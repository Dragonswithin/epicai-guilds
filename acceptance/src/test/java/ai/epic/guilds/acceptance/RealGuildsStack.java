package ai.epic.guilds.acceptance;

import ai.epic.guilds.api.EpicAiGuildsApi;
import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.MannequinDefinition;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.service.BukkitEpicAiGuildsApi;
import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.storage.GuildRepository;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import sun.misc.Unsafe;

/**
 * The real trusted-API stack with no server: {@link BukkitEpicAiGuildsApi} over a real
 * {@link GuildService} and a real SQLite {@link GuildRepository}, behind just enough of a Bukkit
 * server for them to run. A test that drives a probe through this finds out what production
 * actually answers, where a fake API would only repeat what the probe already assumes.
 *
 * <p>Storage and the API complete on the calling thread here, so every run finishes inside its
 * start call. The clock is the system clock, not a fixed one, because a live commit's timestamps
 * have sub-second digits and an exact snapshot comparison depends on them surviving storage.
 *
 * <p>Installs itself as {@code Bukkit.getServer()}: hold the {@code bukkit-server-singleton}
 * resource lock, and {@link #close} restores the previous server and closes the database.
 */
final class RealGuildsStack implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(RealGuildsStack.class.getName());

    static {
        LOGGER.setUseParentHandlers(false);
    }

    private final Map<UUID, Player> online = new ConcurrentHashMap<>();
    private final Path database;
    private final GuildRepository repository = new GuildRepository();
    private final GuildService service;
    private final BukkitEpicAiGuildsApi api;
    private final Field bukkitServer;
    private final Object previousServer;
    private Consumer<Event> events = ignored -> { };

    private RealGuildsStack(File dataFolder) throws Exception {
        database = dataFolder.toPath().resolve("guilds.db");
        bukkitServer = Bukkit.class.getDeclaredField("server");
        bukkitServer.setAccessible(true);
        previousServer = bukkitServer.get(null);
        bukkitServer.set(null, server());
        repository.open(dataFolder);
        service = new GuildService(repository, new MessageService(), Clock.systemUTC());
        service.setCatalog(catalog());
        api = new BukkitEpicAiGuildsApi(plugin(), service, null);
    }

    static RealGuildsStack open(File dataFolder) throws Exception {
        return new RealGuildsStack(dataFolder);
    }

    EpicAiGuildsApi api() {
        return api;
    }

    Path database() {
        return database;
    }

    /** Receives every event the stack publishes, on the thread that published it. */
    void onEvent(Consumer<Event> listener) {
        events = listener;
    }

    List<Player> onlinePlayers() {
        return List.copyOf(online.values());
    }

    /** Brings a player online with a hydrated cache, the state a real join leaves. */
    Player join(UUID playerUuid, String name) {
        Player player = player(playerUuid, name);
        online.put(playerUuid, player);
        cache(repository.getOrCreatePlayer(playerUuid, name, Instant.now()));
        return player;
    }

    @Override
    public void close() throws Exception {
        repository.close();
        bukkitServer.set(null, previousServer);
    }

    @SuppressWarnings("unchecked")
    private void cache(PlayerGuildState state) {
        try {
            mapField("stateCache").put(state.playerUuid(), state);
            mapField("assignmentCache").put(state.playerUuid(), List.of());
            mapField("kitCooldownCache").put(state.playerUuid(), new HashMap<>());
            mapField("assignmentStreakCache").put(
                    state.playerUuid(),
                    AssignmentStreak.empty(state.playerUuid(), state.guildId(), Instant.now()));
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError("could not seed the service cache", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, Object> mapField(String name) throws ReflectiveOperationException {
        Field field = GuildService.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<UUID, Object>) field.get(service);
    }

    private Server server() {
        BukkitScheduler scheduler = proxy(BukkitScheduler.class, (method, arguments) -> {
            if (method.startsWith("runTask") && arguments != null) {
                for (Object argument : arguments) {
                    if (argument instanceof Runnable runnable) {
                        runnable.run();
                        return null;
                    }
                }
            }
            return null;
        });
        PluginManager plugins = proxy(PluginManager.class, (method, arguments) -> {
            if (method.equals("callEvent")) {
                events.accept((Event) arguments[0]);
            }
            return null;
        });
        return proxy(Server.class, (method, arguments) -> switch (method) {
            case "isPrimaryThread" -> true;
            case "getScheduler" -> scheduler;
            case "getPluginManager" -> plugins;
            case "getPlayer" -> arguments[0] instanceof UUID uuid ? online.get(uuid) : null;
            case "getOnlinePlayers" -> List.copyOf(online.values());
            case "getLogger" -> LOGGER;
            case "getName" -> "TestServer";
            case "getVersion", "getBukkitVersion", "getMinecraftVersion" -> "test";
            default -> null;
        });
    }

    private static Player player(UUID playerUuid, String name) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> playerUuid;
                    case "getName" -> name;
                    case "isConnected", "isOnline" -> true;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "Player[" + name + "]";
                    default -> defaultValue(method.getReturnType());
                });
    }

    private JavaPlugin plugin() throws ReflectiveOperationException {
        Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (JavaPlugin) ((Unsafe) field.get(null)).allocateInstance(LoggingPlugin.class);
    }

    private static GuildCatalog catalog() {
        return new GuildCatalog(
                Map.of("miner", guild("miner", "Mining", Material.DIAMOND_PICKAXE)),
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

    private static GuildDefinition guild(String id, String name, Material display) {
        return new GuildDefinition(
                id,
                name,
                name,
                display,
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
    }

    @FunctionalInterface
    private interface Answer {
        Object apply(String method, Object[] arguments);
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, Answer answer) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, arguments) -> {
            Object answered = answer.apply(method.getName(), arguments);
            return answered != null ? answered : defaultValue(method.getReturnType());
        });
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0D;
        }
        if (type == float.class) {
            return 0F;
        }
        return null;
    }

    private static final class LoggingPlugin extends JavaPlugin {
        private LoggingPlugin() {
            throw new UnsupportedOperationException("allocated without constructor");
        }

        @Override
        public Logger getLogger() {
            return LOGGER;
        }
    }
}
