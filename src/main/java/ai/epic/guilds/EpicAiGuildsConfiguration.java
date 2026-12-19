package ai.epic.guilds;

import ai.epic.core.api.economy.EconomySnapshot;
import ai.epic.guilds.config.ConfigLoadException;
import ai.epic.guilds.config.GuildConfigLoader;
import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.config.VersionedConfigUpdater;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.economy.GuildEconomy;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Clock;

/**
 * The plugin's configuration files for {@link EpicAiGuildsLifecycle}: it installs or upgrades the
 * versioned {@code config.yml} and {@code messages.yml} (a newer bundled version replaces the
 * server's file and keeps a {@code .bak}), loads messages, loads the guild catalog against
 * EpicAI-Core's economy through {@link GuildConfigLoader}, and installs bundled Guild Works
 * schematics. Server thread; it reads and writes only the plugin's data folder.
 */
public final class EpicAiGuildsConfiguration {
    private final EpicAiGuildsPlugin plugin;
    private final Clock clock;
    private final GuildConfigLoader configLoader = new GuildConfigLoader();
    private final VersionedConfigUpdater configUpdater;
    private final MessageService messages = new MessageService();

    public EpicAiGuildsConfiguration(EpicAiGuildsPlugin plugin, Clock clock) {
        this.plugin = plugin;
        this.clock = clock;
        this.configUpdater = new VersionedConfigUpdater(clock);
    }

    public MessageService messages() {
        return messages;
    }

    public void initialize() throws ConfigLoadException {
        updateVersionedConfig("config.yml", "config-version");
        updateVersionedConfig("messages.yml", "messages-version");
        plugin.reloadConfig();
        messages.load(new File(plugin.getDataFolder(), "messages.yml"));
    }

    public void reload() {
        plugin.reloadConfig();
        messages.load(new File(plugin.getDataFolder(), "messages.yml"));
    }

    /**
     * Loads the guild catalog against EpicAI-Core's economy as it stands now.
     *
     * @param economy Guilds' reader of Core's economy
     * @return the catalog
     * @throws ConfigLoadException when the configuration is invalid or Core gives no economy snapshot
     */
    public GuildCatalog loadCatalog(GuildEconomy economy) {
        EconomySnapshot snapshot = economy.snapshot().orElseThrow(() -> new ConfigLoadException(
                "EpicAI-Core's economy gave no snapshot; guild goods cannot be valued"));
        return configLoader.load(plugin.getConfig(), snapshot);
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
            plugin.getLogger().info("Installed " + installed + " bundled Guild Works schematic(s).");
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

        Path dataFolder = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        Path target = dataFolder.resolve(relativePath).normalize();
        if (!target.startsWith(dataFolder)) {
            throw new ConfigLoadException("Guild Works schematic path leaves the plugin data folder: " + schematicPath);
        }
        if (Files.isRegularFile(target)) {
            return 0;
        }

        try (InputStream resource = plugin.getResource(schematicPath)) {
            if (resource == null) {
                plugin.getLogger().warning("Missing bundled Guild Works schematic resource: " + schematicPath);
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
        try (InputStream resource = plugin.getResource(resourcePath)) {
            VersionedConfigUpdater.UpdateResult result = configUpdater.update(
                    new File(plugin.getDataFolder(), resourcePath),
                    resourcePath,
                    resource,
                    versionKey
            );
            if (result.created()) {
                plugin.getLogger().info("Created " + resourcePath + " version " + result.bundledVersion() + ".");
            } else if (result.changed()) {
                plugin.getLogger().info("Updated " + resourcePath + " from version "
                        + result.previousVersion() + " to " + result.bundledVersion()
                        + ". Backup: " + result.backupFile().getName());
            }
        } catch (java.io.IOException ex) {
            throw new ConfigLoadException("Could not update " + resourcePath + ": " + ex.getMessage(), ex);
        }
    }
}
