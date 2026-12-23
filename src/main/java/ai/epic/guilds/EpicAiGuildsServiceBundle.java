package ai.epic.guilds;

import ai.epic.guilds.command.AdminCommand;
import ai.epic.guilds.command.GuildCommand;
import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.service.BuffService;
import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.service.HelGuildsImportService;
import ai.epic.guilds.service.LegacyItemMarkerRekeyer;
import ai.epic.guilds.service.LeaderService;
import ai.epic.guilds.service.MainThreadHandoff;
import ai.epic.guilds.storage.AsyncGuildRepository;
import ai.epic.guilds.storage.GuildRepository;
import java.time.Clock;

/**
 * Builds and holds the plugin's services and commands for one enable of
 * {@link EpicAiGuildsLifecycle}: guild and leader services, buffs, the HELGuilds import and its
 * item re-keyer (active when {@code guilds.db} records an import), and the {@code /guild} and
 * {@code /epicaiguilds} executors. It pushes a loaded catalog to each of them,
 * starts and stops their runtime tasks, and schedules the startup leader restore plus one retry.
 */
public final class EpicAiGuildsServiceBundle {
    private final EpicAiGuildsPlugin plugin;
    private final GuildService guildService;
    private final LeaderService leaderService;
    private final BuffService buffService;
    private final AdminCommand adminCommand;
    private final GuildCommand guildCommand;
    private final LegacyItemMarkerRekeyer itemRekeyer;

    private EpicAiGuildsServiceBundle(EpicAiGuildsPlugin plugin, GuildService guildService, LeaderService leaderService,
            BuffService buffService, AdminCommand adminCommand, GuildCommand guildCommand,
            LegacyItemMarkerRekeyer itemRekeyer) {
        this.plugin = plugin;
        this.guildService = guildService;
        this.leaderService = leaderService;
        this.buffService = buffService;
        this.adminCommand = adminCommand;
        this.guildCommand = guildCommand;
        this.itemRekeyer = itemRekeyer;
    }

    public static EpicAiGuildsServiceBundle create(EpicAiGuildsPlugin plugin, GuildRepository repository, AsyncGuildRepository asyncRepository,
            MainThreadHandoff mainThread, MessageService messages, Clock clock) {
        GuildService guildService = new GuildService(plugin, repository, asyncRepository, mainThread, messages, clock);
        LeaderService leaderService = new LeaderService(plugin, repository, asyncRepository, mainThread, messages, clock);
        BuffService buffService = new BuffService(plugin, guildService);
        GuildCommand guildCommand = new GuildCommand(guildService, messages);
        LegacyItemMarkerRekeyer itemRekeyer = new LegacyItemMarkerRekeyer(plugin.getLogger());
        if (repository.helGuildsImportRecorded()) {
            itemRekeyer.activate();
        }
        HelGuildsImportService importService = new HelGuildsImportService(plugin, repository, asyncRepository, mainThread,
                clock, itemRekeyer, () -> leaderService.leadersAsync(ignored -> { }));
        AdminCommand adminCommand = new AdminCommand(plugin, leaderService, guildService, importService, messages);
        return new EpicAiGuildsServiceBundle(plugin, guildService, leaderService, buffService, adminCommand, guildCommand,
                itemRekeyer);
    }

    public GuildService guildService() {
        return guildService;
    }

    public LeaderService leaderService() {
        return leaderService;
    }

    public BuffService buffService() {
        return buffService;
    }

    public GuildCommand guildCommand() {
        return guildCommand;
    }

    public AdminCommand adminCommand() {
        return adminCommand;
    }

    public LegacyItemMarkerRekeyer itemRekeyer() {
        return itemRekeyer;
    }

    public void configureFromCatalog(GuildCatalog catalog) {
        guildService.setCatalog(catalog);
        leaderService.setCatalog(catalog);
        buffService.setCatalog(catalog);
        adminCommand.setCatalog(catalog);
        guildService.recalculateStoredLevelsAsync(recalculated -> {
            if (recalculated > 0) {
                plugin.getLogger().info("Recalculated guild levels for " + recalculated + " player(s).");
            }
        });
    }

    public void startRuntime() {
        buffService.start();
        guildService.startTaskScoreboards();
        leaderService.startRuntime();
        guildService.warmOnlinePlayers();
    }

    public void stopRuntime() {
        buffService.stop();
        guildService.stopTaskScoreboards();
        guildService.clearGuildIdentityDisplays();
        leaderService.stopRuntime();
    }

    public void restoreLeadersLater() {
        plugin.getServer().getScheduler().runTask(plugin, () -> leaderService.restoreLeaders("startup", ignored -> {
        }));
        // Ensure is idempotent per leader, so one later pass retries any leader whose first ensure
        // EpicAI-Core refused for a transient reason (for example its per-tick spawn admission).
        plugin.getServer().getScheduler().runTaskLater(plugin, leaderService::retryStartupLeaders, 200L);
    }

    public void restartScoreboards() {
        guildService.startTaskScoreboards();
    }

    public void warmOnlinePlayers() {
        guildService.warmOnlinePlayers();
    }

}
