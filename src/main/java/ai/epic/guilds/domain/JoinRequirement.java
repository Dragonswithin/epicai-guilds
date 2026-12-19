package ai.epic.guilds.domain;

import java.util.Set;
import org.bukkit.Material;

public record JoinRequirement(
        String label,
        Set<Material> materials,
        int amount
) {
    public JoinRequirement {
        if (label == null || label.isBlank()) {
            throw new IllegalArgumentException("join requirement label cannot be blank");
        }
        if (materials == null || materials.isEmpty()) {
            throw new IllegalArgumentException("join requirement must accept at least one material");
        }
        if (amount <= 0) {
            throw new IllegalArgumentException("join requirement amount must be positive");
        }
        materials = Set.copyOf(materials);
    }

    public boolean accepts(Material material) {
        return materials.contains(material);
    }
}
