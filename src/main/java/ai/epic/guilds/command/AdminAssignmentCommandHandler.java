package ai.epic.guilds.command;

import ai.epic.guilds.service.GuildService;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class AdminAssignmentCommandHandler {
    private AdminAssignmentCommandHandler() {
    }

    public static void handle(GuildService guildService, CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage("/epicaiguilds assignment reroll <player>");
            sender.sendMessage("/epicaiguilds assignment clear <player>");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[2]);
        if (target == null) {
            sender.sendMessage("That player must be online for this command.");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "reroll" -> {
                guildService.rerollAssignments(target, result -> sendResult(
                        sender,
                        result.success(),
                        "Rerolled assignments for " + target.getName() + ".",
                        result.message()
                ));
            }
            case "clear" -> {
                guildService.clearAssignments(target, result -> sendResult(
                        sender,
                        result.success(),
                        "Cleared assignments for " + target.getName() + ".",
                        result.message()
                ));
            }
            default -> sender.sendMessage("/epicaiguilds assignment <reroll|clear>");
        }
    }

    public static java.util.List<String> tabComplete(String[] args) {
        if (args.length == 2) {
            return AdminCommandHandlers.filter(java.util.List.of("reroll", "clear"), args[1]);
        }
        return java.util.List.of();
    }

    private static void sendResult(
            CommandSender sender,
            boolean success,
            String successMessage,
            String failureMessage
    ) {
        sender.sendMessage(success ? successMessage : "Assignment update failed: " + failureMessage);
    }
}
