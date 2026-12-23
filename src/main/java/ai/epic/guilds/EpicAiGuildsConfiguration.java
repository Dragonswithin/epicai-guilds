package ai.epic.guilds;

import ai.epic.core.api.economy.EconomySnapshot;
import ai.epic.guilds.config.ConfigLoadException;
import ai.epic.guilds.config.GuildConfigLoader;
import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.config.PreparedReload;
import ai.epic.guilds.config.SettingsFiles;
import ai.epic.guilds.config.VersionedConfigUpdater;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.economy.GuildEconomy;
import ai.epic.guilds.tools.ToolAccess;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * The plugin's configuration files for {@link EpicAiGuildsLifecycle}. At startup it installs or
 * upgrades the versioned {@code config.yml} and {@code messages.yml} (a newer bundled version
 * replaces the server's file and keeps a {@code .bak}).
 *
 * <p>A start ({@link #load}) and a reload ({@link #prepareReload}) then read both files and check
 * them in the same way, the messages through {@link MessageService} and the guilds against
 * EpicAI-Core's economy through {@link GuildConfigLoader}, before anything takes effect. A file that
 * is refused therefore changes nothing.
 *
 * <p>It also reads what the AI tools may do, and installs bundled Guild Works schematics. Server
 * thread; it reads and writes only the plugin's data folder.
 */
public final class EpicAiGuildsConfiguration {
    private final Path dataFolder;
    private final Function<String, InputStream> bundled;
    private final Logger logger;
    private final GuildConfigLoader configLoader = new GuildConfigLoader();
    private final VersionedConfigUpdater configUpdater;
    private final MessageService messages = new MessageService();
    private SettingsFiles loaded;

    /** Both files, valid, and the guilds that follow from them and from EpicAI-Core's economy. */
    private record Checked(SettingsFiles files, GuildCatalog catalog) {
    }

    /**
     * Knows where the files are and reads nothing yet.
     *
     * @param dataFolder the plugin's data folder
     * @param bundled opens a file of the plugin's jar, or returns null when there is none
     * @param logger the plugin's logger
     * @param clock names the backup of a file that is replaced
     */
    public EpicAiGuildsConfiguration(Path dataFolder, Function<String, InputStream> bundled, Logger logger, Clock clock) {
        this.dataFolder = dataFolder.toAbsolutePath().normalize();
        this.bundled = bundled;
        this.logger = logger;
        this.configUpdater = new VersionedConfigUpdater(clock);
    }

    /** The messages that the plugin sends. They are there once the files are loaded. */
    public MessageService messages() {
        return messages;
    }

    /** Installs or upgrades both files. Only a server start does this. */
    public void initialize() throws ConfigLoadException {
        updateVersionedConfig("config.yml", "config-version");
        updateVersionedConfig("messages.yml", "messages-version");
    }

    /**
     * Reads both files, and runs with them from here on.
     *
     * @param economy Guilds' reader of Core's economy, whose present values the guilds are made with
     * @return the guilds, which the caller passes on
     * @throws ConfigLoadException when a file is invalid or Core gives no economy snapshot
     */
    public GuildCatalog load(GuildEconomy economy) {
        Checked checked = read(economy);
        use(checked);
        return checked.catalog();
    }

    /**
     * Reads and checks both files as {@link #load} does, and changes nothing until the reload is made.
     *
     * @param economy Guilds' reader of Core's economy, whose present values the guilds are made with
     * @param passOn gets the guilds when the reload is made
     * @throws ConfigLoadException when a file is invalid or Core gives no economy snapshot
     */
    public PreparedReload prepareReload(GuildEconomy economy, Consumer<GuildCatalog> passOn) {
        Checked checked = read(economy);
        return new PreparedReload(loaded.changesTo(checked.files()), () -> {
            use(checked);
            passOn.accept(checked.catalog());
        });
    }

    private Checked read(GuildEconomy economy) {
        SettingsFiles files = SettingsFiles.read(dataFolder);
        new MessageService().load(files.messages());
        EconomySnapshot snapshot = economy.snapshot().orElseThrow(() -> new ConfigLoadException(
                "EpicAI-Core's economy gave no snapshot; guild goods cannot be valued"));
        return new Checked(files, configLoader.load(files.config(), snapshot));
    }

    private void use(Checked checked) {
        messages.load(checked.files().messages());
        loaded = checked.files();
    }

    /** The files that the plugin runs with. */
    public SettingsFiles loaded() {
        return loaded;
    }

    /**
     * What {@code ai-tools.access} lets an AI assistant do. The lifecycle asks once, when the server
     * starts, so a reload does not change it.
     */
    public ToolAccess aiToolsAccess() {
        return ToolAccess.of(loaded.config().get("ai-tools.access"), logger);
    }

    public void installBundledSchematics(GuildCatalog catalog) {
        if (!EpicAiGuildsFeatures.GUILD_WORKS_ENABLED) {
            return;
        }
        int installed = 0;
        for (var guild : catalog.allGuilds()) {
            for (var work : guild.works()) {
                installed += installBundledSchematic(work.schematicPath());
            }
        }
        if (installed > 0) {
            logger.info("Installed " + installed + " bundled Guild Works schematic(s).");
        }
    }

    private int installBundledSchematic(String schematicPath) {
        Path relativePath;
        try {
            relativePath = Path.of(schematicPath);
        } catch (InvalidPathException ex) {
            throw new ConfigLoadException("Invalid Guild Works schematic path " + schematicPath, ex);
        }
        if (relativePath.isAbsolute()) {
            return 0;
        }

        Path target = dataFolder.resolve(relativePath).normalize();
        if (!target.startsWith(dataFolder)) {
            throw new ConfigLoadException("Guild Works schematic path leaves the plugin data folder: " + schematicPath);
        }
        if (Files.isRegularFile(target)) {
            return 0;
        }

        try (InputStream resource = bundled.apply(schematicPath)) {
            if (resource == null) {
                logger.warning("Missing bundled Guild Works schematic resource: " + schematicPath);
                return 0;
            }
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.copy(resource, target);
            return 1;
        } catch (IOException ex) {
            throw new ConfigLoadException("Could not install bundled Guild Works schematic "
                    + schematicPath + ": " + ex.getMessage(), ex);
        }
    }

    private void updateVersionedConfig(String resourcePath, String versionKey) {
        try (InputStream resource = bundled.apply(resourcePath)) {
            VersionedConfigUpdater.UpdateResult result = configUpdater.update(
                    dataFolder.resolve(resourcePath).toFile(),
                    resourcePath,
                    resource,
                    versionKey
            );
            if (result.created()) {
                logger.info("Created " + resourcePath + " version " + result.bundledVersion() + ".");
            } else if (result.changed()) {
                logger.info("Updated " + resourcePath + " from version "
                        + result.previousVersion() + " to " + result.bundledVersion()
                        + ". Backup: " + result.backupFile().getName());
            }
        } catch (java.io.IOException ex) {
            throw new ConfigLoadException("Could not update " + resourcePath + ": " + ex.getMessage(), ex);
        }
    }
}
