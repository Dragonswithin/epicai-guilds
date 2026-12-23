package ai.epic.guilds;

import ai.epic.core.api.EpicAiCoreApi;
import ai.epic.guilds.config.ConfigLoadException;
import ai.epic.guilds.config.PreparedReload;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.economy.GuildEconomy;
import ai.epic.guilds.api.EpicAiGuildsApi;
import ai.epic.guilds.service.GuildMapMarkerService;
import ai.epic.guilds.service.GuildsCoreContract;
import ai.epic.guilds.service.WorldResetReconciler;
import ai.epic.guilds.service.MainThreadHandoff;
import ai.epic.guilds.storage.AsyncGuildRepository;
import ai.epic.guilds.storage.GuildRepository;
import ai.epic.guilds.storage.StorageException;
import ai.epic.guilds.tools.GuildToolLanes;
import ai.epic.guilds.tools.GuildToolSources;
import ai.epic.guilds.tools.GuildTools;
import java.time.Clock;
import java.time.Duration;
import org.bukkit.Bukkit;

/**
 * Enable, disable and reload sequence of the plugin, owned by {@link EpicAiGuildsPlugin}. Enable
 * first checks EpicAI-Core against {@link GuildsCoreContract} (a failure disables the plugin before
 * any file or database is touched) and takes its {@link GuildEconomy} from Core, then installs or
 * upgrades the settings files, opens {@code guilds.db}, renames legacy guild ids, clears what was
 * bound to a world Core reports replaced ({@link WorldResetReconciler}), builds
 * {@link EpicAiGuildsServiceBundle}, loads the configuration, installs the optional map, schematic
 * and DiscordSRV chat integrations, registers the API, commands and listeners,
 * schedules the leader restore, and opens the AI tools ({@link EpicAiGuildsTools}) last, when
 * everything they read is there. Disable closes the AI tools first, so that no call waits for the
 * server thread meanwhile, unregisters Discord chat and the API, lets in-flight
 * work finish through {@link MainThreadHandoff} while storage is open and players are online,
 * stops the runtime, closes storage and only then ends the
 * handoff, so a late completion is run or sent down its failure path. {@link MainThreadHandoff}
 * states the one exception, a plain completion arriving off the server thread after that.
 *
 * <p>A reload is prepared first ({@link #prepareReload}) and changes nothing until it is made, so
 * settings files that {@link EpicAiGuildsConfiguration} refuses leave the plugin as it was.
 */
public final class EpicAiGuildsLifecycle {
    private static final Duration SHUTDOWN_DRAIN_TIMEOUT = Duration.ofSeconds(10);

    private final EpicAiGuildsPlugin plugin;
    private final EpicAiGuildsConfiguration configuration;
    private final Clock clock = Clock.systemUTC();
    private final GuildRepository repository = new GuildRepository();
    private final MainThreadHandoff mainThread;
    private AsyncGuildRepository asyncRepository;
    private EpicAiGuildsServiceBundle services;
    private GuildMapMarkerService guildMapMarkerService = GuildMapMarkerService.disabled();
    private EpicAiGuildsApi apiService;
    private GuildEconomy economy;
    private final EpicAiGuildsIntegrations integrations = new EpicAiGuildsIntegrations();
    private Runnable unregisterDiscordChat = () -> { };
    private Runnable closeTools = () -> { };

    public EpicAiGuildsLifecycle(EpicAiGuildsPlugin plugin) {
        this.plugin = plugin;
        this.mainThread = MainThreadHandoff.forPlugin(plugin);
        this.configuration = new EpicAiGuildsConfiguration(
                plugin.getDataFolder().toPath(), plugin::getResource, plugin.getLogger(), clock);
    }

    public void enable() throws ConfigLoadException, StorageException {
        EpicAiCoreApi core = GuildsCoreContract.require(plugin.getServer());
        economy = new GuildEconomy(core.economy(), GuildsCoreContract.PLUGIN_KEY, plugin.getLogger());
        configuration.initialize();
        repository.open(plugin.getDataFolder());
        asyncRepository = new AsyncGuildRepository(repository);
        repository.renameGuildId("fisher", "angler");
        repository.renameGuildId("lumberjack", "forester");
        WorldResetReconciler.reconcile(core.worlds(), repository, plugin.getLogger(), clock.instant());

        services = EpicAiGuildsServiceBundle.create(
                plugin, repository, asyncRepository, mainThread, configuration.messages(), clock);
        services.guildService().setEconomy(economy);

        useCatalog(configuration.load(economy));
        installGuildMapMarkerService();
        installGuildWorkSchematicService();
        apiService = EpicAiGuildsRegistrar.registerApi(plugin, services.guildService(), services.leaderService());
        EpicAiGuildsRegistrar.registerCommands(plugin, services.guildCommand(), services.adminCommand());
        EpicAiGuildsRegistrar.registerListeners(plugin, services.guildService(), services.leaderService(), services.buffService(),
                services.itemRekeyer());
        unregisterDiscordChat = integrations.configureDiscordChat(plugin, services.guildService());
        services.startRuntime();
        services.restoreLeadersLater();
        closeTools = openTools();
        plugin.getLogger().info("EpicAI Guilds enabled.");
    }

    private Runnable openTools() {
        GuildToolLanes lanes = new GuildToolLanes(
                task -> plugin.getServer().getScheduler().runTask(plugin, task), asyncRepository);
        return EpicAiGuildsTools.open(
                plugin.getDataFolder().toPath(),
                configuration.aiToolsAccess(),
                () -> GuildTools.catalog(new GuildToolSources(
                        plugin.getPluginMeta().getVersion(),
                        services.guildService(),
                        services.leaderService(),
                        plugin.getServer(),
                        () -> GuildsCoreContract.find(plugin.getServer()),
                        integrations::states,
                        configuration::loaded,
                        this::prepareReload,
                        lanes,
                        clock,
                        plugin.getLogger())),
                lanes.changes(),
                plugin.getLogger());
    }

    public void disable() {
        closeTools.run();
        closeTools = () -> { };
        unregisterDiscordChat.run();
        unregisterDiscordChat = () -> { };
        if (apiService != null) {
            Bukkit.getServicesManager().unregister(EpicAiGuildsApi.class, apiService);
            apiService = null;
        }
        drainInFlightWork();
        if (services != null) {
            services.stopRuntime();
        }
        if (guildMapMarkerService != null) {
            guildMapMarkerService.close();
        }
        if (asyncRepository != null) {
            asyncRepository.close();
        }
        mainThread.close();
        repository.close();
    }

    private void drainInFlightWork() {
        if (asyncRepository == null) {
            return;
        }
        MainThreadHandoff.DrainResult drained = mainThread.drain(asyncRepository::barrier, SHUTDOWN_DRAIN_TIMEOUT);
        if (!drained.quiet()) {
            plugin.getLogger().severe("EpicAI Guilds storage did not go quiet during shutdown; " + drained.remaining()
                    + " pending action(s) take their failure path and any receipts wait for fresh-join recovery.");
        }
    }

    /** Loads the settings files again and applies them. */
    public void reloadState() {
        prepareReload().make().run();
    }

    /**
     * Reads and checks the settings files as a reload does, and changes nothing yet.
     *
     * @throws ConfigLoadException when the reload is refused, naming the file or setting
     */
    PreparedReload prepareReload() {
        return configuration.prepareReload(economy, catalog -> {
            useCatalog(catalog);
            installGuildWorkSchematicService();
            installGuildMapMarkerService();
            services.restartScoreboards();
            services.leaderService().restoreLeaders();
            services.warmOnlinePlayers();
        });
    }

    private void useCatalog(GuildCatalog catalog) {
        configuration.installBundledSchematics(catalog);
        services.configureFromCatalog(catalog);
    }

    private void installGuildMapMarkerService() {
        if (guildMapMarkerService != null) {
            guildMapMarkerService.close();
        }
        guildMapMarkerService = integrations.configureMapMarkers(plugin, services.leaderService(), mainThread);
    }

    private void installGuildWorkSchematicService() {
        services.guildService().setGuildWorkSchematicService(integrations.configureWorkSchematic(plugin));
    }

}
