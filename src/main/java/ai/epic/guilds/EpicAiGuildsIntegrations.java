package ai.epic.guilds;

import ai.epic.guilds.service.BlueMapGuildMapMarkerService;
import ai.epic.guilds.service.DiscordSrvGuildChatBridge;
import ai.epic.guilds.service.GuildMapMarkerService;
import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.service.GuildWorkSchematicService;
import ai.epic.guilds.service.LeaderService;
import ai.epic.guilds.service.MainThreadHandoff;
import ai.epic.guilds.service.WorldEditGuildWorkSchematicService;
import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.Bukkit;

/**
 * Connects the optional plugin integrations for {@link EpicAiGuildsLifecycle}: BlueMap leader
 * markers, WorldEdit Guild Works schematics and DiscordSRV outgoing chat prefixes. A missing
 * plugin, or one whose API fails to link, yields the disabled service or no-op cleanup.
 *
 * <p>It remembers what became of each one when it was last connected ({@link #states}). Server
 * thread only.
 */
public final class EpicAiGuildsIntegrations {
    private static final String ACTIVE = "active";
    private static final String NOT_INSTALLED = "not installed";
    private static final String API_NOT_LOADED = "installed, but its API could not be loaded; the server log has the reason";

    private final Map<String, String> states = new LinkedHashMap<>();

    /**
     * What became of each optional integration, by plugin name.
     *
     * @return a copy: active, or in words why not
     */
    public Map<String, String> states() {
        return new LinkedHashMap<>(states);
    }

    public Runnable configureDiscordChat(EpicAiGuildsPlugin plugin, GuildService guildService) {
        if (!Bukkit.getPluginManager().isPluginEnabled("DiscordSRV")) {
            states.put("DiscordSRV", Bukkit.getPluginManager().getPlugin("DiscordSRV") == null
                    ? NOT_INSTALLED : "installed, but not enabled when Guilds started");
            return () -> { };
        }
        try {
            Runnable unregister = DiscordSrvGuildChatBridge.register(guildService::cachedGuildIdentityPrefix);
            plugin.getLogger().info("DiscordSRV guild chat prefix integration enabled.");
            states.put("DiscordSRV", ACTIVE);
            return unregister;
        } catch (LinkageError ex) {
            plugin.getLogger().warning("DiscordSRV is installed, but EpicAI Guilds could not load its chat API: "
                    + ex.getMessage());
            states.put("DiscordSRV", API_NOT_LOADED);
            return () -> { };
        }
    }

    public GuildMapMarkerService configureMapMarkers(
            EpicAiGuildsPlugin plugin,
            LeaderService leaderService,
            MainThreadHandoff mainThread
    ) {
        GuildMapMarkerService guildMapMarkerService = GuildMapMarkerService.disabled();
        if (Bukkit.getPluginManager().getPlugin("BlueMap") == null) {
            states.put("BlueMap", NOT_INSTALLED);
            leaderService.setMapMarkerService(guildMapMarkerService);
            return guildMapMarkerService;
        }
        try {
            GuildMapMarkerService service = BlueMapGuildMapMarkerService.create(plugin, mainThread);
            leaderService.setMapMarkerService(service);
            states.put("BlueMap", ACTIVE);
            return service;
        } catch (LinkageError ex) {
            plugin.getLogger().warning("BlueMap is installed, but EpicAI Guilds could not load the BlueMap API: " + ex.getMessage());
            GuildMapMarkerService disabled = GuildMapMarkerService.disabled();
            leaderService.setMapMarkerService(disabled);
            states.put("BlueMap", API_NOT_LOADED);
            return disabled;
        }
    }

    public GuildWorkSchematicService configureWorkSchematic(EpicAiGuildsPlugin plugin) {
        if (!EpicAiGuildsFeatures.GUILD_WORKS_ENABLED) {
            states.put("WorldEdit", "not used while Guild Works are disabled in this version");
            return GuildWorkSchematicService.DISABLED;
        }
        if (Bukkit.getPluginManager().getPlugin("WorldEdit") == null
                && Bukkit.getPluginManager().getPlugin("FastAsyncWorldEdit") == null) {
            states.put("WorldEdit", NOT_INSTALLED);
            return GuildWorkSchematicService.DISABLED;
        }
        try {
            GuildWorkSchematicService service = new WorldEditGuildWorkSchematicService(plugin);
            plugin.getLogger().info("WorldEdit Guild Works schematic integration enabled.");
            states.put("WorldEdit", ACTIVE);
            return service;
        } catch (LinkageError ex) {
            plugin.getLogger().warning("WorldEdit is installed, but EpicAI Guilds could not load the WorldEdit API: " + ex.getMessage());
            states.put("WorldEdit", API_NOT_LOADED);
            return GuildWorkSchematicService.DISABLED;
        }
    }

}
