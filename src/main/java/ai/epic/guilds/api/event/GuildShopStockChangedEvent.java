package ai.epic.guilds.api.event;

import ai.epic.guilds.api.GuildPotionStockKey;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Notification emitted only after a trusted Guild Shop stock mutation commits. */
public final class GuildShopStockChangedEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final String guildId;
    private final GuildShopStockChangeEvent.Action action;
    private final Map<Material, Integer> materials;
    private final Map<GuildPotionStockKey, Integer> potions;
    private final String source;

    public GuildShopStockChangedEvent(
            String guildId,
            GuildShopStockChangeEvent.Action action,
            Map<Material, Integer> materials,
            Map<GuildPotionStockKey, Integer> potions,
            String source
    ) {
        this.guildId = guildId;
        this.action = action;
        this.materials = Map.copyOf(materials == null ? Map.of() : materials);
        this.potions = Map.copyOf(potions == null ? Map.of() : potions);
        this.source = source == null ? "" : source;
    }

    public String guildId() {
        return guildId;
    }

    public GuildShopStockChangeEvent.Action action() {
        return action;
    }

    public Map<Material, Integer> materials() {
        return materials;
    }

    public Map<GuildPotionStockKey, Integer> potions() {
        return potions;
    }

    public String source() {
        return source;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
