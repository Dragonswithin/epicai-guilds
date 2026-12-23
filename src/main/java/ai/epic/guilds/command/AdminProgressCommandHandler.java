package ai.epic.guilds.command;

import ai.epic.guilds.service.GuildService;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * The {@code /epicaiguilds progress} subcommands, which set, add to or reset the Guild XP of a
 * connected player. {@link GuildService} makes the change and answers when it is stored; this class
 * reads the arguments and tells the sender the result, or why it was refused.
 *
 * <p>The amount is everything after the player's name, so that {@code 10 000} is refused as
 * {@code 10k} is, and not read as 10. One that is not a whole number, or does not fit an {@code int},
 * is refused before a player is looked up or anything starts, and so is a negative one for {@code set}.
 * {@code add} accepts a negative one and takes that much Guild XP away, down to 0. Server thread.
 */
public final class AdminProgressCommandHandler {
    private static final String SET = "/epicaiguilds progress set <player> <xp>";
    private static final String ADD = "/epicaiguilds progress add <player> <xp> - a negative amount takes Guild XP away";
    private static final String RESET =
            "/epicaiguilds progress reset <player> - clears Guild XP, Assignments, streak and Kit cooldowns";
    static final List<String> FORMS = List.of(SET, ADD, RESET);

    private AdminProgressCommandHandler() {
    }

    public static void handle(GuildService guildService, CommandSender sender, String[] args) {
        if (args.length < 3) {
            FORMS.forEach(sender::sendMessage);
            return;
        }
        String change = args[1].toLowerCase(Locale.ROOT);
        OptionalInt xp = OptionalInt.empty();
        if (change.equals("set") || change.equals("add")) {
            if (args.length < 4) {
                sender.sendMessage(change.equals("set") ? SET : ADD);
                return;
            }
            String typed = String.join(" ", Arrays.asList(args).subList(3, args.length));
            int least = change.equals("set") ? 0 : Integer.MIN_VALUE;
            xp = wholeNumber(typed, least);
            if (xp.isEmpty()) {
                sender.sendMessage("\"" + typed + "\" is not a valid amount. Type a whole number from "
                        + least + " to " + Integer.MAX_VALUE
                        + " without spaces, commas or letters. No Guild XP was changed.");
                return;
            }
        } else if (change.equals("reset") && AdminCommandHandlers.refusesExtraWords(sender, args, RESET)) {
            return;
        }
        Player target = Bukkit.getPlayerExact(args[2]);
        if (target == null) {
            sender.sendMessage("That player must be online for this command.");
            return;
        }
        switch (change) {
            case "set" -> guildService.adminSetProgress(
                    target,
                    xp.orElseThrow(),
                    result -> sendResult(
                            sender,
                            result.success(),
                            "Set guild XP for " + target.getName() + ".",
                            result.message()
                    )
            );
            case "add" -> guildService.adminAddProgress(
                    target,
                    xp.orElseThrow(),
                    result -> sendResult(
                            sender,
                            result.success(),
                            "Added guild XP for " + target.getName() + ".",
                            result.message()
                    )
            );
            case "reset" -> guildService.adminResetProgress(
                    target,
                    result -> sendResult(
                            sender,
                            result.success(),
                            "Reset guild progress for " + target.getName() + ".",
                            result.message()
                    )
            );
            default -> sender.sendMessage("/epicaiguilds progress <set|add|reset>");
        }
    }

    public static List<String> tabComplete(String[] args) {
        if (args.length == 2) {
            return AdminCommandHandlers.filter(List.of("set", "add", "reset"), args[1]);
        }
        return List.of();
    }

    /** The number that somebody typed, or empty when it is none, is below the least or does not fit an {@code int}. */
    private static OptionalInt wholeNumber(String typed, int least) {
        try {
            int number = Integer.parseInt(typed);
            return number < least ? OptionalInt.empty() : OptionalInt.of(number);
        } catch (NumberFormatException ex) {
            return OptionalInt.empty();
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
}
