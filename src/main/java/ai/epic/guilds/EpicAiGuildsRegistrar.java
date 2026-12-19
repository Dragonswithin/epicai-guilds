package ai.epic.guilds;

import ai.epic.guilds.command.AdminAccess;
import ai.epic.guilds.command.AdminCommand;
import ai.epic.guilds.command.CommandRegistrar;
import ai.epic.guilds.command.GuildCommand;
import ai.epic.guilds.api.EpicAiGuildsApi;
import ai.epic.guilds.listener.GuildIdentityListener;
import ai.epic.guilds.listener.GuildShopListener;
import ai.epic.guilds.listener.GuildWorkPerkListener;
import ai.epic.guilds.listener.GuildWorkPlacementListener;
import ai.epic.guilds.listener.KitItemGuardListener;
import ai.epic.guilds.listener.LegacyItemMarkerListener;
import ai.epic.guilds.listener.TaskProgressListener;
import ai.epic.guilds.service.BuffService;
import ai.epic.guilds.service.BukkitEpicAiGuildsApi;
import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.service.LeaderService;
import ai.epic.guilds.service.LegacyItemMarkerRekeyer;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Registers the plugin's public API service, its two commands and its Paper listeners with the
 * server for {@link EpicAiGuildsLifecycle}. Guild Works listeners register only while
 * {@link EpicAiGuildsFeatures#GUILD_WORKS_ENABLED} is set.
 */
public final class EpicAiGuildsRegistrar {
    private EpicAiGuildsRegistrar() {
    }

    public static EpicAiGuildsApi registerApi(JavaPlugin plugin, GuildService guildService, LeaderService leaderService) {
        EpicAiGuildsApi apiService = new BukkitEpicAiGuildsApi(plugin, guildService, leaderService);
        Bukkit.getServicesManager().register(EpicAiGuildsApi.class, apiService, plugin, ServicePriority.Normal);
        return apiService;
    }

    public static void registerCommands(JavaPlugin plugin, GuildCommand guildCommand, AdminCommand adminCommand) {
        CommandRegistrar.register(plugin, "guild", null, guildCommand);
        CommandRegistrar.register(plugin, "epicaiguilds", AdminAccess.PERMISSION, adminCommand);
    }

    public static void registerListeners(JavaPlugin plugin, GuildService guildService, LeaderService leaderService, BuffService buffService,
            LegacyItemMarkerRekeyer itemRekeyer) {
        // EpicAI-Core reports a player's use of a leader body; Guilds answers by opening the guild menu.
        leaderService.setLeaderUseHandler(guildService::handleLeaderInteraction);
        Bukkit.getPluginManager().registerEvents(new GuildIdentityListener(guildService), plugin);
        Bukkit.getPluginManager().registerEvents(new GuildShopListener(guildService, leaderService), plugin);
        if (EpicAiGuildsFeatures.GUILD_WORKS_ENABLED) {
            Bukkit.getPluginManager().registerEvents(new GuildWorkPlacementListener(guildService), plugin);
            Bukkit.getPluginManager().registerEvents(new GuildWorkPerkListener(guildService), plugin);
        }
        Bukkit.getPluginManager().registerEvents(new LegacyItemMarkerListener(itemRekeyer), plugin);
        Bukkit.getPluginManager().registerEvents(new KitItemGuardListener(guildService), plugin);
        Bukkit.getPluginManager().registerEvents(new TaskProgressListener(plugin, guildService, buffService), plugin);
    }
}
