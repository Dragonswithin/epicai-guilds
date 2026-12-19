package ai.epic.guilds.domain;

import org.bukkit.Material;
import org.bukkit.potion.PotionType;

public record PotionStockEntry(Material material, PotionType potionType, int amount) {
    public PotionStockEntry {
        if (material != Material.POTION
                && material != Material.SPLASH_POTION
                && material != Material.LINGERING_POTION) {
            throw new IllegalArgumentException("material must be a potion item");
        }
        if (potionType == null) {
            throw new IllegalArgumentException("potion type cannot be null");
        }
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
    }
}
