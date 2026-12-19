package ai.epic.guilds;

import ai.epic.guilds.service.BlueMapGuildMapMarkerService;
import ai.epic.guilds.service.DiscordSrvGuildChatBridge;
import ai.epic.guilds.service.GuildMapMarkerService;
import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.service.GuildWorkSchematicService;
import ai.epic.guilds.service.LeaderService;
import ai.epic.guilds.service.MainThreadHandoff;
import ai.epic.guilds.service.WorldEditGuildWorkSchematicService;
import org.bukkit.Bukkit;

/**
 * Connects the optional plugin integrations for {@link EpicAiGuildsLifecycle}: BlueMap leader
 * markers, WorldEdit Guild Works schematics and DiscordSRV outgoing chat prefixes. A missing
 * plugin, or one whose API fails to link, yields the disabled service or no-op cleanup.
 */
public final class EpicAiGuildsIntegrations {
    private EpicAiGuildsIntegrations() {
    }

    public static Runnable configureDiscordChat(EpicAiGuildsPlugin plugin, GuildService guildService) {
        if (!Bukkit.getPluginManager().isPluginEnabled("DiscordSRV")) {
            return () -> { };
        }
        try {
            Runnable unregister = DiscordSrvGuildChatBridge.register(guildService::cachedGuildIdentityPrefix);
            plugin.getLogger().info("DiscordSRV guild chat prefix integration enabled.");
            return unregister;
        } catch (LinkageError ex) {
            plugin.getLogger().warning("DiscordSRV is installed, but EpicAI Guilds could not load its chat API: "
                    + ex.getMessage());
            return () -> { };
        }
    }

    public static GuildMapMarkerService configureMapMarkers(
            EpicAiGuildsPlugin plugin,
            LeaderService leaderService,
            MainThreadHandoff mainThread
    ) {
        GuildMapMarkerService guildMapMarkerService = GuildMapMarkerService.disabled();
        if (Bukkit.getPluginManager().getPlugin("BlueMap") == null) {
            leaderService.setMapMarkerService(guildMapMarkerService);
            return guildMapMarkerService;
        }
        try {
            GuildMapMarkerService service = BlueMapGuildMapMarkerService.create(plugin, mainThread);
            leaderService.setMapMarkerService(service);
            return service;
        } catch (LinkageError ex) {
            plugin.getLogger().warning("BlueMap is installed, but EpicAI Guilds could not load the BlueMap API: " + ex.getMessage());
            GuildMapMarkerService disabled = GuildMapMarkerService.disabled();
            leaderService.setMapMarkerService(disabled);
            return disabled;
        }
    }

    public static GuildWorkSchematicService configureWorkSchematic(EpicAiGuildsPlugin plugin) {
        if (!EpicAiGuildsFeatures.GUILD_WORKS_ENABLED) {
            return GuildWorkSchematicService.DISABLED;
        }
        if (Bukkit.getPluginManager().getPlugin("WorldEdit") == null
                && Bukkit.getPluginManager().getPlugin("FastAsyncWorldEdit") == null) {
            return GuildWorkSchematicService.DISABLED;
        }
        try {
            GuildWorkSchematicService service = new WorldEditGuildWorkSchematicService(plugin);
            plugin.getLogger().info("WorldEdit Guild Works schematic integration enabled.");
            return service;
        } catch (LinkageError ex) {
            plugin.getLogger().warning("WorldEdit is installed, but EpicAI Guilds could not load the WorldEdit API: " + ex.getMessage());
            return GuildWorkSchematicService.DISABLED;
        }
    }

}
