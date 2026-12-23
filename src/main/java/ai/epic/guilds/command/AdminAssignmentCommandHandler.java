package ai.epic.guilds.command;

import ai.epic.guilds.service.GuildService;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * The {@code /epicaiguilds assignment} subcommands, which replace or delete the whole Assignment set of
 * a connected player. There is none for a single Assignment, so an Assignment's name after the player is
 * refused like any extra word. {@link GuildService} makes the change and answers when it is stored; this
 * class reads the arguments and tells the sender the result, or why it was refused. Server thread.
 */
public final class AdminAssignmentCommandHandler {
    private static final String REROLL = "/epicaiguilds assignment reroll <player> - replaces the whole Assignment set";
    private static final String CLEAR = "/epicaiguilds assignment clear <player> - deletes the whole Assignment set";
    static final List<String> FORMS = List.of(REROLL, CLEAR);

    private AdminAssignmentCommandHandler() {
    }

    public static void handle(GuildService guildService, CommandSender sender, String[] args) {
        if (args.length < 3) {
            FORMS.forEach(sender::sendMessage);
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "reroll" -> forTarget(sender, args, REROLL, target ->
                    guildService.rerollAssignments(target, result -> sendResult(sender, result.success(),
                            "Rerolled assignments for " + target.getName() + ".", result.message())));
            case "clear" -> forTarget(sender, args, CLEAR, target ->
                    guildService.clearAssignments(target, result -> sendResult(sender, result.success(),
                            "Cleared assignments for " + target.getName() + ".", result.message())));
            default -> sender.sendMessage("/epicaiguilds assignment <reroll|clear>");
        }
    }

    public static List<String> tabComplete(String[] args) {
        if (args.length == 2) {
            return AdminCommandHandlers.filter(List.of("reroll", "clear"), args[1]);
        }
        return List.of();
    }

    /** Starts the change for the named player, or tells the sender why it cannot. */
    private static void forTarget(CommandSender sender, String[] args, String form, Consumer<Player> change) {
        if (AdminCommandHandlers.refusesExtraWords(sender, args, form)) {
            return;
        }
        Player target = Bukkit.getPlayerExact(args[2]);
        if (target == null) {
            sender.sendMessage("That player must be online for this command.");
            return;
        }
        change.accept(target);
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
