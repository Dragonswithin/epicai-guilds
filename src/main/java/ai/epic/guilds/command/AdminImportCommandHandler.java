package ai.epic.guilds.command;

import ai.epic.guilds.service.HelGuildsImportService;
import ai.epic.guilds.storage.HelGuildsImportReport;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.bukkit.command.CommandSender;

/**
 * Handles {@code /epicaiguilds import helguilds [confirm]}, the operator's one-time HELGuilds
 * data import.
 *
 * <p>Inspection reports the row counts, complete original leader roster and blockers.
 * Confirmation delegates the one-time transaction to {@link HelGuildsImportService}.
 * Successful storage reads and imports return their reports on the server thread.
 */
public final class AdminImportCommandHandler {
    static final String USAGE = "/epicaiguilds import helguilds [confirm]";

    private AdminImportCommandHandler() {
    }

    public static void handle(HelGuildsImportService importService, CommandSender sender, String[] args) {
        if (AdminCommandHandlers.refusesExtraWords(sender, args, USAGE)) {
            return;
        }
        if (args.length < 2 || !"helguilds".equalsIgnoreCase(args[1])
                || (args.length == 3 && !"confirm".equalsIgnoreCase(args[2]))) {
            sender.sendMessage(USAGE);
            return;
        }
        Runnable failure = () -> sender.sendMessage("HELGuilds import failed; see the server log. Nothing was imported.");
        if (args.length == 2) {
            importService.inspect(report -> sendInspection(sender::sendMessage, report), failure);
            return;
        }
        sender.sendMessage("Importing HELGuilds data from " + importService.sourcePath() + "...");
        importService.importOnce(report -> sendImport(sender, report), failure);
    }

    public static List<String> tabComplete(String[] args) {
        if (args.length == 2) {
            return AdminCommandHandlers.filter(List.of("helguilds"), args[1]);
        }
        if (args.length == 3 && "helguilds".equalsIgnoreCase(args[1])) {
            return AdminCommandHandlers.filter(List.of("confirm"), args[2]);
        }
        return List.of();
    }

    static void sendInspection(Consumer<String> reply, HelGuildsImportReport report) {
        reply.accept("HELGuilds import check for " + report.source() + ":");
        sendDetails(reply, report);
        if (report.ready()) {
            reply.accept("Ready. Run " + USAGE.replace(" [confirm]", " confirm") + " to import once.");
        }
    }

    private static void sendImport(CommandSender sender, HelGuildsImportReport report) {
        if (!report.applied()) {
            sender.sendMessage("HELGuilds import refused; nothing was written.");
            sendDetails(sender::sendMessage, report);
            return;
        }
        sender.sendMessage("Imported " + report.totalSourceRows() + " HELGuilds row(s).");
        sendDetails(sender::sendMessage, report);
        sender.sendMessage("Reconcile the legacy leader roster before restarting. On restart Guilds renames old "
                + "guild ids, recalculates levels and restores the imported guildmasters through EpicAI-Core.");
    }

    private static void sendDetails(Consumer<String> reply, HelGuildsImportReport report) {
        for (Map.Entry<String, Long> table : report.sourceRows().entrySet()) {
            reply.accept("  " + table.getKey() + ": " + table.getValue());
        }
        for (String blocker : report.blockers()) {
            reply.accept("  Blocked: " + blocker);
        }
        for (var leader : report.legacyLeaders()) {
            reply.accept("  " + leader.description());
        }
    }
}
