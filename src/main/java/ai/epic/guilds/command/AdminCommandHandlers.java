package ai.epic.guilds.command;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.service.LeaderService;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.CommandSender;

/**
 * Dispatch helpers shared by {@link AdminCommand} and its handlers: per-subcommand delegation, tab
 * completion, the help listing and the refusal of extra words. Each subcommand's own handler owns its
 * forms, its arguments and its replies. A form is the command as it has to be typed, for example
 * {@code /epicaiguilds leader remove <id>}; where more goes than one might expect, it says so after a
 * dash. The usage lines, the help and a refusal all show these same forms.
 */
public final class AdminCommandHandlers {
    private static final String RELOAD = "/epicaiguilds reload";

    private AdminCommandHandlers() {
    }

    public static void handleReload(MessageService messages, CommandSender sender, String[] args, Runnable reloadAction) {
        if (refusesExtraWords(sender, args, RELOAD)) {
            return;
        }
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

    /** Lists every form of the command, one on each line. */
    public static void sendHelp(CommandSender sender) {
        sender.sendMessage(RELOAD);
        AdminLeaderCommandHandler.FORMS.forEach(sender::sendMessage);
        AdminShopCommandHandler.FORMS.forEach(sender::sendMessage);
        AdminProgressCommandHandler.FORMS.forEach(sender::sendMessage);
        AdminAssignmentCommandHandler.FORMS.forEach(sender::sendMessage);
        sender.sendMessage(AdminImportCommandHandler.USAGE);
    }

    /**
     * Refuses a command that has more words than its form. {@code shop clear miner} would otherwise
     * empty the shops of all guilds. A handler asks this before it looks anything up or starts, for
     * every form but those whose last word takes the rest of the line.
     *
     * @param form what should have been typed; the sender is shown it
     * @return whether there were such words: then the sender has been told, and nothing may be done
     */
    static boolean refusesExtraWords(CommandSender sender, String[] args, String form) {
        int words = form.split(" - ")[0].split(" ").length - 1;
        if (args.length <= words) {
            return false;
        }
        sender.sendMessage("\"" + String.join(" ", Arrays.asList(args).subList(words, args.length))
                + "\" does not belong to this command. Nothing was changed. Its right form is:");
        sender.sendMessage(form);
        return true;
    }

    static List<String> filter(List<String> values, String prefix) {
        String normalized = prefix.toLowerCase(Locale.ROOT);
        return values.stream()
                .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(normalized))
                .toList();
    }
}
