package ai.epic.guilds.command;

import java.lang.reflect.Method;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.plugin.java.JavaPlugin;

public final class CommandRegistrar {
    private CommandRegistrar() {
    }

    public static void register(JavaPlugin plugin, String name, String permission, TabExecutor executor) {
        PluginCommand pluginCommand = plugin.getCommand(name);
        if (pluginCommand != null) {
            if (permission != null && !permission.isBlank()) {
                pluginCommand.setPermission(permission);
            }
            pluginCommand.setExecutor(executor);
            pluginCommand.setTabCompleter(executor);
            return;
        }
        try {
            Method method = Bukkit.getServer().getClass().getMethod("getCommandMap");
            CommandMap commandMap = (CommandMap) method.invoke(Bukkit.getServer());
            commandMap.register(plugin.getName().toLowerCase(), new DelegatingCommand(name, permission, executor));
        } catch (ReflectiveOperationException ex) {
            plugin.getLogger().severe("Could not register command /" + name + ": " + ex.getMessage());
        }
    }

    private static final class DelegatingCommand extends Command {
        private final TabExecutor executor;

        private DelegatingCommand(String name, String permission, TabExecutor executor) {
            super(name);
            this.executor = executor;
            if (permission != null && !permission.isBlank()) {
                setPermission(permission);
            }
        }

        @Override
        public boolean execute(org.bukkit.command.CommandSender sender, String commandLabel, String[] args) {
            return executor.onCommand(sender, this, commandLabel, args);
        }

        @Override
        public List<String> tabComplete(org.bukkit.command.CommandSender sender, String alias, String[] args) {
            List<String> completions = executor.onTabComplete(sender, this, alias, args);
            return completions == null ? super.tabComplete(sender, alias, args) : completions;
        }
    }
}
