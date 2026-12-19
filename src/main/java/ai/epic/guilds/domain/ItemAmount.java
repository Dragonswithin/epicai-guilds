package ai.epic.guilds.domain;

import org.bukkit.Material;

public record ItemAmount(Material material, int amount) {
    public ItemAmount {
        if (material == null) {
            throw new IllegalArgumentException("material cannot be null");
        }
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
    }
}
