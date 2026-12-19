package ai.epic.guilds.command;

import ai.epic.guilds.EpicAiGuildsPlugin;
import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.service.HelGuildsImportService;
import ai.epic.guilds.service.LeaderService;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;

/**
 * Executor for {@code /epicaiguilds}, the operator command. It checks {@link AdminAccess} and
 * routes each subcommand to its handler through {@link AdminCommandHandlers}; the handlers own
 * argument parsing and replies. The command is described in {@code plugin.yml}.
 */
public final class AdminCommand implements TabExecutor {
    private final EpicAiGuildsPlugin plugin;
    private final LeaderService leaderService;
    private final GuildService guildService;
    private final MessageService messages;
    private final HelGuildsImportService importService;
    private GuildCatalog catalog;

    public AdminCommand(EpicAiGuildsPlugin plugin, LeaderService leaderService, GuildService guildService,
            HelGuildsImportService importService, MessageService messages) {
        this.plugin = plugin;
        this.leaderService = leaderService;
        this.guildService = guildService;
        this.messages = messages;
        this.importService = importService;
    }

    public void setCatalog(GuildCatalog catalog) {
        this.catalog = catalog;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!AdminAccess.canUseAdminCommands(sender)) {
            messages.send(sender, "no-permission");
            return true;
        }
        if (args.length == 0) {
            AdminCommandHandlers.sendHelp(label, sender);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "reload" -> AdminCommandHandlers.handleReload(messages, sender, plugin::reloadPluginState);
            case "leader" -> AdminCommandHandlers.handleLeader(leaderService, messages, catalog, sender, args);
            case "shop" -> AdminCommandHandlers.handleShop(guildService, messages, plugin.getLogger(), sender, args);
            case "progress" -> AdminCommandHandlers.handleProgress(guildService, sender, args);
            case "assignment" -> AdminCommandHandlers.handleAssignment(guildService, sender, args);
            case "import" -> AdminImportCommandHandler.handle(importService, sender, args);
            default -> AdminCommandHandlers.sendHelp(command.getName(), sender);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!AdminAccess.canUseAdminCommands(sender)) {
            return List.of();
        }
        return AdminCommandHandlers.tabComplete(catalog, args);
    }
}
