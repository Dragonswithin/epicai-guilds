package ai.epic.guilds.command;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.service.GuildService;
import java.util.List;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

public final class GuildCommand implements TabExecutor {
    private final GuildService guildService;
    private final MessageService messages;

    public GuildCommand(GuildService guildService, MessageService messages) {
        this.guildService = guildService;
        this.messages = messages;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "player-only");
            return true;
        }
        if (args.length > 0) {
            sender.sendMessage("Use /" + label + " to open your guild menu. Visit a guildmaster to join, shop, turn in assignments, or switch guilds.");
        }
        guildService.openPlayerGuildMenu(player);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return List.of();
    }
}
