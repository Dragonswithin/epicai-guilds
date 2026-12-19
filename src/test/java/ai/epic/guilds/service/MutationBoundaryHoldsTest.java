package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.spi.MutationBoundary;
import ai.epic.guilds.spi.MutationBoundaryHold;
import ai.epic.guilds.storage.AtomicBenefitReceipt;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import sun.misc.Unsafe;

/** Proves the shipped seam: nothing registered runs on, and only a provider's true suspends. */
@ResourceLock("bukkit-server-singleton")
class MutationBoundaryHoldsTest {
    private static final UUID PLAYER = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID OPERATION = UUID.fromString("20000000-0000-0000-0000-000000000002");

    private final AtomicReference<MutationBoundaryHold> provider = new AtomicReference<>();
    private final List<LogRecord> records = new ArrayList<>();
    private final Logger logger = Logger.getAnonymousLogger();
    private JavaPlugin plugin;
    private Field bukkitServerField;
    private Object previousBukkitServer;

    @BeforeEach
    void setUp() throws Exception {
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        plugin = testPlugin();
        ServicesManager services = (ServicesManager) Proxy.newProxyInstance(
                ServicesManager.class.getClassLoader(),
                new Class<?>[] {ServicesManager.class},
                (proxy, method, arguments) -> provider.get() == null
                        ? null
                        : new RegisteredServiceProvider<>(
                                MutationBoundaryHold.class,
                                provider.get(),
                                ServicePriority.Normal,
                                plugin
                        )
        );
        Server server = (Server) Proxy.newProxyInstance(
                Server.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (proxy, method, arguments) -> method.getName().equals("getServicesManager")
                        ? services
                        : null
        );
        bukkitServerField = Bukkit.class.getDeclaredField("server");
        bukkitServerField.setAccessible(true);
        previousBukkitServer = bukkitServerField.get(null);
        bukkitServerField.set(null, server);
    }

    @AfterEach
    void tearDown() throws Exception {
        bukkitServerField.set(null, previousBukkitServer);
    }

    @Test
    void noProviderRunsTheMutationOnSilently() {
        assertThat(held(null)).isFalse();
        assertThat(records).isEmpty();
    }

    @Test
    void providerThatDeclinesRunsTheMutationOnSilently() {
        provider.set((boundary, player, operation, kind) -> false);

        assertThat(held(null)).isFalse();
        assertThat(records).isEmpty();
    }

    @Test
    void providerThatHoldsReceivesTheExactBoundaryAndIsLogged() {
        List<String> seen = new ArrayList<>();
        provider.set((boundary, player, operation, kind) -> {
            seen.add(boundary + "/" + player + "/" + operation + "/" + kind);
            return true;
        });

        assertThat(held(AtomicBenefitReceipt.Kind.BOOST_USE)).isTrue();
        assertThat(seen).containsExactly(
                "ATOMIC_BENEFIT_APPLIED/" + PLAYER + "/" + OPERATION + "/BOOST_USE");
        assertThat(records).singleElement().satisfies(record -> assertThat(record.getMessage())
                .contains("ATOMIC_BENEFIT_APPLIED", "TestPlugin", OPERATION.toString(), "BOOST_USE"));
    }

    @Test
    void throwingProviderCannotChangeTheMutation() {
        provider.set((boundary, player, operation, kind) -> {
            throw new IllegalStateException("broken provider");
        });

        assertThat(held(null)).isFalse();
        assertThat(records).singleElement().satisfies(record -> assertThat(record.getMessage())
                .contains("continuing normally"));
    }

    @Test
    void aMissingPluginOrPlayerNeverAsksTheProvider() {
        provider.set((boundary, player, operation, kind) -> true);

        assertThat(MutationBoundaryHolds.held(
                null, MutationBoundary.PAID_MEMBERSHIP_PREPARED, player(), OPERATION, null)).isFalse();
        assertThat(MutationBoundaryHolds.held(
                plugin, MutationBoundary.PAID_MEMBERSHIP_PREPARED, null, OPERATION, null)).isFalse();
    }

    private boolean held(AtomicBenefitReceipt.Kind kind) {
        return MutationBoundaryHolds.held(
                plugin, MutationBoundary.ATOMIC_BENEFIT_APPLIED, player(), OPERATION, kind);
    }

    private Player player() {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, arguments) -> method.getName().equals("getUniqueId") ? PLAYER : null
        );
    }

    private JavaPlugin testPlugin() throws Exception {
        Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Unsafe unsafe = (Unsafe) unsafeField.get(null);
        TestPlugin result = (TestPlugin) unsafe.allocateInstance(TestPlugin.class);
        Field loggerField = JavaPlugin.class.getDeclaredField("logger");
        loggerField.setAccessible(true);
        loggerField.set(result, logger);
        Field meta = JavaPlugin.class.getDeclaredField("pluginMeta");
        meta.setAccessible(true);
        meta.set(result, new PluginDescriptionFile("TestPlugin", "1", "test.Main"));
        return result;
    }

    private static final class TestPlugin extends JavaPlugin {
    }
}
