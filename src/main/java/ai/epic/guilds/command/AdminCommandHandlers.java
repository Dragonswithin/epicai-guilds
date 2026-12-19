package ai.epic.guilds.command;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.service.LeaderService;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.CommandSender;

/**
 * Dispatch helpers shared by {@link AdminCommand}: per-subcommand delegation, tab completion and
 * the help listing. Each subcommand's own handler owns its arguments and replies.
 */
public final class AdminCommandHandlers {
    private AdminCommandHandlers() {
    }

    public static void handleReload(MessageService messages, CommandSender sender, Runnable reloadAction) {
        reloadAction.run();
        messages.send(sender, "reload");
    }

    public static void handleLeader(LeaderService leaderService, MessageService messages, GuildCatalog catalog, CommandSender sender, String[] args) {
        AdminLeaderCommandHandler.handle(leaderService, messages, catalog, sender, args);
    }

    public static void handleShop(GuildService guildService, MessageService messages, java.util.logging.Logger logger,
            CommandSender sender, String[] args) {
        AdminShopCommandHandler.handle(guildService, messages, logger, sender, args);
    }

    public static void handleProgress(GuildService guildService, CommandSender sender, String[] args) {
        AdminProgressCommandHandler.handle(guildService, sender, args);
    }

    public static void handleAssignment(GuildService guildService, CommandSender sender, String[] args) {
        AdminAssignmentCommandHandler.handle(guildService, sender, args);
    }

    public static List<String> tabComplete(GuildCatalog catalog, String[] args) {
        if (args.length == 1) {
            return filter(List.of("reload", "leader", "shop", "progress", "assignment", "import"), args[0]);
        }
        if (args.length >= 2 && "leader".equalsIgnoreCase(args[0])) {
            return AdminLeaderCommandHandler.tabComplete(catalog, args);
        }
        if (args.length >= 2 && "shop".equalsIgnoreCase(args[0])) {
            return AdminShopCommandHandler.tabComplete(args);
        }
        if (args.length >= 2 && "progress".equalsIgnoreCase(args[0])) {
            return AdminProgressCommandHandler.tabComplete(args);
        }
        if (args.length >= 2 && "assignment".equalsIgnoreCase(args[0])) {
            return AdminAssignmentCommandHandler.tabComplete(args);
        }
        if (args.length >= 2 && "import".equalsIgnoreCase(args[0])) {
            return AdminImportCommandHandler.tabComplete(args);
        }
        return List.of();
    }

    public static void sendHelp(String label, CommandSender sender) {
        sender.sendMessage("/" + label + " reload");
        sender.sendMessage("/" + label + " leader spawn <guild>");
        sender.sendMessage("/" + label + " leader remove <id>");
        sender.sendMessage("/" + label + " leader list");
        sender.sendMessage("/" + label + " shop clear|offers <guild>|work <guild>");
        sender.sendMessage("/" + label + " progress set|add|reset <player> [xp]");
        sender.sendMessage("/" + label + " assignment reroll|clear <player>");
        sender.sendMessage("/" + label + " import helguilds [confirm]");
    }

    static List<String> filter(List<String> values, String prefix) {
        String normalized = prefix.toLowerCase(Locale.ROOT);
        return values.stream()
                .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(normalized))
                .toList();
    }
}
