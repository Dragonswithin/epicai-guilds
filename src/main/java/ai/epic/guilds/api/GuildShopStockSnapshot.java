package ai.epic.guilds.api;

import java.util.Map;
import org.bukkit.Material;

public record GuildShopStockSnapshot(
        String guildId,
        Map<Material, Integer> materials,
        Map<GuildPotionStockKey, Integer> potions
) {
    public GuildShopStockSnapshot {
        materials = Map.copyOf(materials);
        potions = Map.copyOf(potions);
    }
}
