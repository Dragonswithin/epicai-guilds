package ai.epic.guilds.command;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.service.GuildService;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /epicaiguilds shop ...} for operators: {@code clear} empties every guild's shop stock;
 * {@code offers <guild>} prints that shop's current visitor and member offers at its stock, priced
 * from EpicAI-Core's economy; {@code work <guild>} prints its join requirements and generated
 * delivery Assignments. The two reads change nothing; their line form is
 * {@code ShopPriceReport}'s. A player sees the lines in chat. Any other sender (the console, or
 * RCON, which keeps only what is said while the command runs and so would lose the offers, read
 * after the shop's stock loads) gets them in the server log through the plugin's logger instead,
 * where an integration check reads them.
 */
public final class AdminShopCommandHandler {
    private static final String CLEAR = "/epicaiguilds shop clear - empties the Guild Shop of every guild";
    private static final String OFFERS = "/epicaiguilds shop offers <guild>";
    private static final String WORK = "/epicaiguilds shop work <guild>";
    static final List<String> FORMS = List.of(CLEAR, OFFERS, WORK);

    private AdminShopCommandHandler() {
    }

    public static void handle(GuildService guildService, MessageService messages, Logger logger, CommandSender sender,
            String[] args) {
        if (args.length < 2) {
            FORMS.forEach(sender::sendMessage);
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "clear" -> {
                if (AdminCommandHandlers.refusesExtraWords(sender, args, CLEAR)) {
                    return;
                }
                guildService.adminClearAllShopStock(result -> {
                    if (!result.success()) {
                        sender.sendMessage("Guild Shop clear failed: " + result.message());
                        return;
                    }
                    messages.send(sender, "shop-stock-cleared", Map.of(
                            "material_rows", String.valueOf(result.value().materialRows()),
                            "potion_rows", String.valueOf(result.value().potionRows()),
                            "total_rows", String.valueOf(result.value().totalRows())
                    ));
                });
            }
            case "offers" -> {
                if (args.length < 3) {
                    sender.sendMessage(OFFERS);
                    return;
                }
                if (AdminCommandHandlers.refusesExtraWords(sender, args, OFFERS)) {
                    return;
                }
                String guildId = args[2].toLowerCase(Locale.ROOT);
                Consumer<String> out = output(logger, sender);
                if (!(sender instanceof Player)) {
                    sender.sendMessage("Reading guild shop offers of " + guildId + " into the server log.");
                }
                guildService.adminShopOfferLines(guildId, result -> {
                    if (!result.success()) {
                        out.accept("OFFERS-FAILED " + guildId + " " + result.code() + ": " + result.message());
                        return;
                    }
                    result.value().forEach(out);
                    out.accept("OFFERS-END " + guildId + " " + result.value().size());
                });
            }
            case "work" -> {
                if (args.length < 3) {
                    sender.sendMessage(WORK);
                    return;
                }
                if (AdminCommandHandlers.refusesExtraWords(sender, args, WORK)) {
                    return;
                }
                String guildId = args[2].toLowerCase(Locale.ROOT);
                Consumer<String> out = output(logger, sender);
                guildService.adminGeneratedWorkLines(guildId).ifPresentOrElse(lines -> {
                    lines.forEach(out);
                    out.accept("WORK-END " + guildId + " " + lines.size());
                }, () -> out.accept("WORK-FAILED " + guildId + " unknown_guild"));
            }
            default -> FORMS.forEach(sender::sendMessage);
        }
    }

    private static Consumer<String> output(Logger logger, CommandSender sender) {
        return sender instanceof Player ? sender::sendMessage : logger::info;
    }

    public static List<String> tabComplete(String[] args) {
        if (args.length == 2) {
            return AdminCommandHandlers.filter(List.of("clear", "offers", "work"), args[1]);
        }
        return List.of();
    }
}
