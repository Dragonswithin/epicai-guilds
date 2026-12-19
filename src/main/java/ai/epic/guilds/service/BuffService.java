package ai.epic.guilds.service;

import ai.epic.guilds.domain.BuffDefinition;
import ai.epic.guilds.domain.BuffType;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.PlayerGuildState;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class BuffService {
    private final GuildService guildService;
    private GuildCatalog catalog;

    public BuffService(JavaPlugin plugin, GuildService guildService) {
        this.guildService = guildService;
    }

    public void setCatalog(GuildCatalog catalog) {
        this.catalog = catalog;
    }

    public void start() {
        stop();
    }

    public void stop() {
    }

    public boolean hasEventPerk(Player player, String eventKey) {
        if (!guildService.passivePerkEnabled(player, eventKey)) {
            return false;
        }
        return eventPerkValue(player, eventKey) > 0D || hasZeroValueEventPerk(player, eventKey);
    }

    public double eventPerkValue(Player player, String eventKey) {
        if (!guildService.passivePerkEnabled(player, eventKey)) {
            return 0D;
        }
        PlayerGuildState state = guildService.cachedState(player);
        if (state == null || !state.hasGuild()) {
            return 0D;
        }
        GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
        if (guild == null) {
            return 0D;
        }
        return guild.buffs().stream()
                .filter(buff -> buff.type() == BuffType.EVENT)
                .filter(buff -> state.level() >= buff.level())
                .filter(buff -> buff.key().equalsIgnoreCase(eventKey))
                .mapToDouble(BuffDefinition::value)
                .max()
                .orElse(0D);
    }

    private boolean hasZeroValueEventPerk(Player player, String eventKey) {
        PlayerGuildState state = guildService.cachedState(player);
        if (state == null || !state.hasGuild()) {
            return false;
        }
        GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
        if (guild == null) {
            return false;
        }
        return guild.buffs().stream()
                .anyMatch(buff -> buff.type() == BuffType.EVENT
                        && state.level() >= buff.level()
                        && buff.key().equalsIgnoreCase(eventKey));
    }

}
