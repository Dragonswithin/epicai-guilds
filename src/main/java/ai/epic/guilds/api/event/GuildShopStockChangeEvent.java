package ai.epic.guilds.api.event;

import ai.epic.guilds.api.GuildPotionStockKey;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.event.HandlerList;

public final class GuildShopStockChangeEvent extends GuildApiCancellableEvent {
    public enum Action {
        ADD,
        REMOVE,
        SET,
        CLEAR_GUILD,
        CLEAR_ALL
    }

    private static final HandlerList HANDLERS = new HandlerList();
    private final String guildId;
    private final Action action;
    private final Map<Material, Integer> materials;
    private final Map<GuildPotionStockKey, Integer> potions;

    public GuildShopStockChangeEvent(String guildId, Action action, Map<Material, Integer> materials, Map<GuildPotionStockKey, Integer> potions, String source) {
        super(source);
        this.guildId = guildId;
        this.action = action;
        this.materials = Map.copyOf(materials == null ? Map.of() : materials);
        this.potions = Map.copyOf(potions == null ? Map.of() : potions);
    }

    public String guildId() {
        return guildId;
    }

    public Action action() {
        return action;
    }

    public Map<Material, Integer> materials() {
        return materials;
    }

    public Map<GuildPotionStockKey, Integer> potions() {
        return potions;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
