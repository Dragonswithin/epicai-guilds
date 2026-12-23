package ai.epic.guilds.tools;

import ai.epic.guilds.config.PreparedReload;
import ai.epic.guilds.config.SettingsFiles;
import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.service.GuildsCoreContract;
import ai.epic.guilds.service.LeaderService;
import java.time.Clock;
import java.util.Map;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Server;

/**
 * The owners that {@link GuildTools} asks, and that {@link GuildToolChanges} and
 * {@link MemberToolChanges} make changes through, handed over when the plugin opens its AI tools. The
 * suppliers are asked anew for every answer, so a reload shows at once. All of them except
 * {@code lanes}, {@code clock} and {@code log} belong to the server thread. A read reaches it through
 * {@link GuildToolLanes#onServer}, and a change comes there by {@link GuildToolLanes#changes}.
 *
 * @param version the running plugin version
 * @param guilds the owner of the loaded guild configuration and of the players' live guild state
 * @param leaders the owner of the guild leaders
 * @param server the running server, asked who is online and which worlds are loaded
 * @param core EpicAI-Core as it is registered now, checked against Guilds' contract
 * @param integrations what became of each optional integration, by plugin name
 * @param settings the settings files that the plugin runs with
 * @param reload reads and checks the files as {@code /epicaiguilds reload} does, or throws a
 *     {@code ConfigLoadException}
 * @param lanes the way to the server thread and to {@code guilds.db}; the tools' socket has to send
 *     changes by its {@code changes()}
 * @param clock the clock that Assignments expire by
 * @param log the plugin's logger, for a fault that an answer reports and gets past, and for how a
 *     change ended that was not finished when it was answered
 */
public record GuildToolSources(
        String version,
        GuildService guilds,
        LeaderService leaders,
        Server server,
        Supplier<GuildsCoreContract.Finding> core,
        Supplier<Map<String, String>> integrations,
        Supplier<SettingsFiles> settings,
        Supplier<PreparedReload> reload,
        GuildToolLanes lanes,
        Clock clock,
        Logger log
) {
}
