package ai.epic.guilds.command;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.api.GuildLeaderSnapshot;
import ai.epic.guilds.service.LeaderService;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * The {@code /epicaiguilds leader} subcommands. {@link LeaderService} decides and answers when it is
 * done; this class reads the arguments and tells the sender the result, or why it was refused.
 */
public final class AdminLeaderCommandHandler {
    private static final String SPAWN = "/epicaiguilds leader spawn <guild>";
    private static final String REMOVE = "/epicaiguilds leader remove <id>";
    private static final String LIST = "/epicaiguilds leader list";
    static final List<String> FORMS = List.of(SPAWN, REMOVE, LIST);

    private AdminLeaderCommandHandler() {
    }

    public static void handle(LeaderService leaderService, MessageService messages, GuildCatalog catalog, CommandSender sender, String[] args) {
        if (args.length < 2) {
            FORMS.forEach(sender::sendMessage);
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "spawn" -> spawn(leaderService, messages, catalog, sender, args);
            case "remove" -> remove(leaderService, messages, sender, args);
            case "list" -> list(leaderService, sender, args);
            default -> sender.sendMessage("/epicaiguilds leader <spawn|remove|list>");
        }
    }

    private static void spawn(LeaderService leaderService, MessageService messages, GuildCatalog catalog, CommandSender sender, String[] args) {
        if (AdminCommandHandlers.refusesExtraWords(sender, args, SPAWN)) {
            return;
        }
        if (!(sender instanceof Player player)) {
            messages.send(sender, "player-only");
            return;
        }
        if (args.length < 3 || catalog == null || catalog.guild(args[2]).isEmpty()) {
            messages.send(sender, "unknown-guild");
            return;
        }
        String guildId = args[2];
        Location location = player.getLocation();
        leaderService.spawnLeaderAsync(guildId, location, result -> reportSpawn(messages, sender, guildId, result));
    }

    static void reportSpawn(MessageService messages, CommandSender sender, String guildId, LeaderService.LeaderSpawnResult result) {
        if (!result.success()) {
            sender.sendMessage(result.message());
            return;
        }
        messages.send(sender, "leader-spawned", java.util.Map.of("guild", guildId, "id", String.valueOf(result.id())));
        for (long prior : result.replacedLeaderIds()) {
            messages.send(sender, "leader-replaced", java.util.Map.of("guild", guildId,
                    "old", String.valueOf(prior), "id", String.valueOf(result.id())));
        }
    }

    private static void remove(LeaderService leaderService, MessageService messages, CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(REMOVE);
            return;
        }
        if (AdminCommandHandlers.refusesExtraWords(sender, args, REMOVE)) {
            return;
        }
        long id = parseLong(args[2], -1);
        if (id < 0) {
            messages.send(sender, "leader-not-found");
            return;
        }
        leaderService.removeLeaderDetailedAsync(id, removed -> {
            if (removed.success()) {
                messages.send(sender, "leader-removed", java.util.Map.of("id", String.valueOf(id)));
            } else if (removed.record() == null) {
                messages.send(sender, "leader-not-found");
            } else {
                sender.sendMessage(removed.message());
            }
        });
    }

    private static void list(LeaderService leaderService, CommandSender sender, String[] args) {
        if (AdminCommandHandlers.refusesExtraWords(sender, args, LIST)) {
            return;
        }
        leaderService.leadersAsync(leaders -> {
            sender.sendMessage("Guild leaders:");
            for (LeaderRecord leader : leaders) {
                sender.sendMessage("#" + leader.id() + " " + leader.guildId() + " " + leader.worldName()
                        + " " + Math.round(leader.x()) + "," + Math.round(leader.y()) + "," + Math.round(leader.z())
                        + " owner=" + GuildLeaderSnapshot.runtimeOwnerKey(leader.id())
                        + " epic-agent=" + (leader.epicAiAgentId() == null ? "unbound" : leader.epicAiAgentId())
                        + " entity=" + (leader.entityUuid() == null ? "unbound" : leader.entityUuid()));
            }
        });
    }

    public static List<String> tabComplete(GuildCatalog catalog, String[] args) {
        if (args.length == 2) {
            return AdminCommandHandlers.filter(List.of("spawn", "remove", "list"), args[1]);
        }
        if (args.length == 3 && "spawn".equalsIgnoreCase(args[1]) && catalog != null) {
            return AdminCommandHandlers.filter(new ArrayList<>(catalog.guilds().keySet()), args[2]);
        }
        return List.of();
    }

    private static long parseLong(String value, long fallback) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
