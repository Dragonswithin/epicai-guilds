package ai.epic.guilds.command;

import org.bukkit.command.CommandSender;

public final class AdminAccess {
    public static final String PERMISSION = "epicaiguilds.admin";

    private AdminAccess() {
    }

    public static boolean canUseAdminCommands(CommandSender sender) {
        return canUseAdminCommands(sender.isOp(), sender.hasPermission(PERMISSION));
    }

    static boolean canUseAdminCommands(boolean op, boolean hasAdminPermission) {
        return op || hasAdminPermission;
    }
}
