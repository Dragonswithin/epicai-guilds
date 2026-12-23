package ai.epic.guilds;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.economy.TestEconomy;
import ai.epic.guilds.tools.ToolAccess;
import ai.epic.guilds.tools.ToolCatalog;
import ai.epic.guilds.tools.ToolSocket;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * Covers what surrounds the AI tools in the plugin: opening and closing them
 * ({@link EpicAiGuildsTools}), what {@code config.yml} lets them do
 * ({@link EpicAiGuildsConfiguration}), and the integration states that they report
 * ({@link EpicAiGuildsIntegrations}). {@code GuildToolsTest}, {@code GuildToolChangesTest} and
 * {@code MemberToolChangesTest} cover the operations.
 */
class EpicAiGuildsToolsTest {
    @TempDir
    Path folder;

    private final RecordedLog log = new RecordedLog();
    private Runnable close = () -> { };

    @AfterEach
    void stop() {
        close.run();
    }

    @Test
    void servesTheCatalogUntilItIsClosed() throws Exception {
        open(ToolAccess.READ);

        assertThat(ask("{\"op\":\"describe\"}")).contains("\"plugin\":\"EpicAI-Guilds\"", "\"access\":\"read\"", "\"name\":\"ping\"");
        assertThat(ask("{\"op\":\"call\",\"operation\":\"ping\"}")).contains("\"answer\":\"here\"");
        assertThat(ask("{\"op\":\"call\",\"operation\":\"push\"}")).contains("\"code\":\"forbidden\"");

        close.run();
        assertThat(folder).isEmptyDirectory();
        close.run();
        assertThat(log.messages(Level.INFO)).containsExactly("AI tools are listening on ai-tools.sock with read access.");
    }

    @Test
    void offersChangesOnlyWithFullAccess() throws Exception {
        open(ToolAccess.FULL);

        assertThat(ask("{\"op\":\"describe\"}")).contains("\"access\":\"full\"", "\"name\":\"push\"");
        assertThat(ask("{\"op\":\"call\",\"operation\":\"push\"}")).contains("\"effect\":\"It is pushed\"");
        assertThat(log.messages(Level.INFO)).containsExactly("AI tools are listening on ai-tools.sock with full access.");
    }

    @Test
    void opensNothingWhenItIsSwitchedOff() {
        close = EpicAiGuildsTools.open(folder, ToolAccess.OFF, () -> {
            throw new AssertionError("the catalog is not needed");
        }, Runnable::run, log.logger());

        assertThat(folder).isEmptyDirectory();
        assertThat(log.messages(Level.INFO)).containsExactly("AI tools are off (ai-tools.access in config.yml).");
    }

    @Test
    void runsOnWithAWarningWhenTheSocketCannotBeOpened() throws Exception {
        Path inTheWay = Files.writeString(folder.resolve(ToolSocket.FILE_NAME), "somebody's notes");

        open(ToolAccess.FULL);
        close.run();

        assertThat(inTheWay).hasContent("somebody's notes");
        assertThat(log.entries()).singleElement().satisfies(entry -> {
            assertThat(entry.getLevel()).isEqualTo(Level.WARNING);
            assertThat(entry.getThrown()).hasMessageContaining("is not a socket");
        });
    }

    @Test
    void theToolsAreOffUntilTheServersOwnerAllowsThem() throws Exception {
        assertThat(access("")).as("a freshly installed config.yml").isEqualTo(ToolAccess.OFF);
        assertThat(access("access: \"off\"")).isEqualTo(ToolAccess.OFF);
        assertThat(access("access: off")).as("YAML reads it as false").isEqualTo(ToolAccess.OFF);
        assertThat(access("other: read")).as("no word at all").isEqualTo(ToolAccess.OFF);
        assertThat(access("access: read")).isEqualTo(ToolAccess.READ);
        assertThat(access("access: full")).isEqualTo(ToolAccess.FULL);
        assertThat(log.messages(Level.WARNING)).isEmpty();

        assertThat(access("access: everything please")).isEqualTo(ToolAccess.OFF);
        assertThat(access("access: true")).isEqualTo(ToolAccess.OFF);
        assertThat(log.messages(Level.WARNING)).hasSize(2)
                .allMatch(warning -> warning.startsWith("ai-tools.access must be off, read or full."));
    }

    @Test
    void theShippedConfigurationExplainsTheAccessAndHasItOff() {
        YamlConfiguration shipped = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));

        assertThat(shipped.getConfigurationSection("ai-tools").getValues(true)).isEqualTo(Map.of("access", "off"));
        assertThat(String.join(" ", shipped.getComments("ai-tools").stream().filter(line -> line != null).toList()))
                .contains("(README, \"Connect an assistant\")", "ai-tools.sock", "Read when the server starts", "off   nothing",
                        "(default)", "read  look", "full  also change it");
    }

    @Test
    @ResourceLock("bukkit-server-singleton")
    void integrationsSayWhatBecameOfThem() throws Exception {
        EpicAiGuildsIntegrations integrations = new EpicAiGuildsIntegrations();
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        Object previous = field.get(null);
        try {
            field.set(null, serverWith(Map.of()));
            integrations.configureDiscordChat(null, null).run();
            integrations.configureWorkSchematic(null);
            assertThat(integrations.states()).containsExactly(
                    Map.entry("DiscordSRV", "not installed"),
                    Map.entry("WorldEdit", "not used while Guild Works are disabled in this version"));

            field.set(null, serverWith(Map.of("DiscordSRV", stub(Plugin.class, Map.of()))));
            integrations.configureDiscordChat(null, null).run();
            assertThat(integrations.states()).containsEntry("DiscordSRV", "installed, but not enabled when Guilds started");
        } finally {
            field.set(null, previous);
        }
    }

    private void open(ToolAccess access) {
        ToolCatalog catalog = ToolCatalog.of("EpicAI-Guilds", "test", "A test")
                .read("ping", "Ping", "Says that it is here", ToolCatalog.Lane.SERVER, List.of(), input -> Map.of("answer", "here"))
                .change("push", "Push", "Pushes it", List.of(), input -> new ToolCatalog.Change(
                        "It is pushed", Map.of("pushed", false), "Pull it", () -> Map.of("pushed", true)))
                .build();
        close = EpicAiGuildsTools.open(folder, access, () -> catalog, Runnable::run, log.logger());
    }

    /** What the plugin allows with this under {@code ai-tools} in an installed config.yml; empty leaves the file as it is. */
    private ToolAccess access(String setting) throws Exception {
        EpicAiGuildsConfiguration configuration = new EpicAiGuildsConfiguration(
                folder, name -> getClass().getResourceAsStream("/" + name), log.logger(), Clock.systemUTC());
        configuration.initialize();
        Path file = folder.resolve("config.yml");
        String installed = Files.readString(file);
        if (!setting.isEmpty()) {
            Files.writeString(file, installed.replaceFirst("\n  access: \"off\"\n", "\n  " + setting + "\n"));
        }
        configuration.load(TestEconomy.seedEconomy());
        Files.writeString(file, installed);
        return configuration.aiToolsAccess();
    }

    private String ask(String request) throws Exception {
        try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            channel.connect(UnixDomainSocketAddress.of(folder.resolve(ToolSocket.FILE_NAME)));
            channel.write(ByteBuffer.wrap((request + "\n").getBytes(StandardCharsets.UTF_8)));
            return new String(Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** A server on which these plugins are installed and none is enabled. */
    private static Server serverWith(Map<String, Plugin> installed) {
        PluginManager plugins = (PluginManager) Proxy.newProxyInstance(PluginManager.class.getClassLoader(),
                new Class<?>[] {PluginManager.class}, (self, method, arguments) -> switch (method.getName()) {
                    case "getPlugin" -> installed.get(arguments[0]);
                    case "isPluginEnabled" -> false;
                    default -> throw new AssertionError(method.getName());
                });
        return stub(Server.class, Map.of("getPluginManager", plugins));
    }

    private static <T> T stub(Class<T> type, Map<String, Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (self, method, arguments) -> answers.get(method.getName())));
    }
}
