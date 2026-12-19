package ai.epic.guilds.api;

import org.bukkit.Material;
import org.bukkit.potion.PotionType;

public record GuildPotionStockKey(Material material, PotionType potionType) {
    public GuildPotionStockKey {
        if (material == null) {
            throw new IllegalArgumentException("material cannot be null");
        }
        if (potionType == null) {
            throw new IllegalArgumentException("potion type cannot be null");
        }
    }
}
