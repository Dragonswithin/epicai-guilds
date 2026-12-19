package ai.epic.guilds.command;

import ai.epic.guilds.service.GuildService;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class AdminProgressCommandHandler {
    private AdminProgressCommandHandler() {
    }

    public static void handle(GuildService guildService, CommandSender sender, String[] args) {
        if (args.length < 3) {
            sendUsage(sender);
            return;
        }
        Player target = Bukkit.getPlayerExact(args[2]);
        if (target == null) {
            sender.sendMessage("That player must be online for this command.");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "set" -> {
                if (args.length < 4) {
                    sender.sendMessage("/epicaiguilds progress set <player> <xp>");
                    return;
                }
                guildService.adminSetProgress(
                        target,
                        parseInt(args[3], 0),
                        result -> sendResult(
                                sender,
                                result.success(),
                                "Set guild XP for " + target.getName() + ".",
                                result.message()
                        )
                );
            }
            case "add" -> {
                if (args.length < 4) {
                    sender.sendMessage("/epicaiguilds progress add <player> <xp>");
                    return;
                }
                guildService.adminAddProgress(
                        target,
                        parseInt(args[3], 0),
                        result -> sendResult(
                                sender,
                                result.success(),
                                "Added guild XP for " + target.getName() + ".",
                                result.message()
                        )
                );
            }
            case "reset" -> {
                guildService.adminResetProgress(
                        target,
                        result -> sendResult(
                                sender,
                                result.success(),
                                "Reset guild progress for " + target.getName() + ".",
                                result.message()
                        )
                );
            }
            default -> sender.sendMessage("/epicaiguilds progress <set|add|reset>");
        }
    }

    public static java.util.List<String> tabComplete(String[] args) {
        if (args.length == 2) {
            return AdminCommandHandlers.filter(java.util.List.of("set", "add", "reset"), args[1]);
        }
        return java.util.List.of();
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static void sendResult(
            CommandSender sender,
            boolean success,
            String successMessage,
            String failureMessage
    ) {
        sender.sendMessage(success ? successMessage : "Guild progress update failed: " + failureMessage);
    }

    private static void sendUsage(CommandSender sender) {
        sender.sendMessage("/epicaiguilds progress set <player> <xp>");
        sender.sendMessage("/epicaiguilds progress add <player> <xp>");
        sender.sendMessage("/epicaiguilds progress reset <player>");
    }
}
