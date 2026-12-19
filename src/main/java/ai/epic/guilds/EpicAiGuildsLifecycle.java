package ai.epic.guilds;

import ai.epic.core.api.EpicAiCoreApi;
import ai.epic.guilds.config.ConfigLoadException;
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
import java.time.Clock;
import java.time.Duration;
import org.bukkit.Bukkit;

/**
 * Enable, disable and reload sequence of the plugin, owned by {@link EpicAiGuildsPlugin}. Enable
 * first checks EpicAI-Core against {@link GuildsCoreContract} (a failure disables the plugin before
 * any file or database is touched) and takes its {@link GuildEconomy} from Core, then loads
 * configuration, opens {@code guilds.db}, renames legacy guild ids, clears what was bound to a
 * world Core reports replaced ({@link WorldResetReconciler}), builds
 * {@link EpicAiGuildsServiceBundle}, loads the catalog, installs the optional map, schematic
 * and DiscordSRV chat integrations, registers the API, commands and listeners,
 * and schedules the leader restore. Disable unregisters Discord chat and the API, lets in-flight
 * work finish through {@link MainThreadHandoff} while storage is open and players are online,
 * stops the runtime, closes storage and only then ends the
 * handoff, so a late completion is run or sent down its failure path. {@link MainThreadHandoff}
 * states the one exception, a plain completion arriving off the server thread after that.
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
    private Runnable unregisterDiscordChat = () -> { };

    public EpicAiGuildsLifecycle(EpicAiGuildsPlugin plugin) {
        this.plugin = plugin;
        this.mainThread = MainThreadHandoff.forPlugin(plugin);
        this.configuration = new EpicAiGuildsConfiguration(plugin, clock);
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

        loadCatalog();
        installGuildMapMarkerService();
        installGuildWorkSchematicService();
        apiService = EpicAiGuildsRegistrar.registerApi(plugin, services.guildService(), services.leaderService());
        EpicAiGuildsRegistrar.registerCommands(plugin, services.guildCommand(), services.adminCommand());
        EpicAiGuildsRegistrar.registerListeners(plugin, services.guildService(), services.leaderService(), services.buffService(),
                services.itemRekeyer());
        unregisterDiscordChat = EpicAiGuildsIntegrations.configureDiscordChat(plugin, services.guildService());
        services.startRuntime();
        services.restoreLeadersLater();
        plugin.getLogger().info("EpicAI Guilds enabled.");
    }

    public void disable() {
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

    public void reloadState() {
        configuration.reload();
        loadCatalog();
        installGuildWorkSchematicService();
        installGuildMapMarkerService();
        services.restartScoreboards();
        services.leaderService().restoreLeaders();
        services.warmOnlinePlayers();
    }

    public void loadCatalog() {
        GuildCatalog catalog = configuration.loadCatalog(economy);
        configuration.installBundledSchematics(catalog);
        services.configureFromCatalog(catalog);
    }

    private void installGuildMapMarkerService() {
        if (guildMapMarkerService != null) {
            guildMapMarkerService.close();
        }
        guildMapMarkerService = EpicAiGuildsIntegrations.configureMapMarkers(plugin, services.leaderService(), mainThread);
    }

    private void installGuildWorkSchematicService() {
        services.guildService().setGuildWorkSchematicService(EpicAiGuildsIntegrations.configureWorkSchematic(plugin));
    }

}
