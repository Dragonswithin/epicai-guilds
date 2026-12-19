package ai.epic.guilds;

import ai.epic.guilds.config.ConfigLoadException;
import ai.epic.guilds.storage.StorageException;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

public final class EpicAiGuildsPlugin extends JavaPlugin {
    private EpicAiGuildsLifecycle lifecycle;

    @Override
    public void onEnable() {
        try {
            EpicAiGuildsLifecycle createdLifecycle = new EpicAiGuildsLifecycle(this);
            lifecycle = createdLifecycle;
            createdLifecycle.enable();
        } catch (ConfigLoadException | StorageException | IllegalStateException ex) {
            getLogger().severe("EpicAI Guilds failed to start: " + ex.getMessage());
            Bukkit.getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
        if (lifecycle != null) {
            lifecycle.disable();
        }
    }

    public void reloadPluginState() {
        if (lifecycle == null) {
            getLogger().warning("EpicAI Guilds reload requested before plugin startup completed.");
            return;
        }
        lifecycle.reloadState();
    }
}
