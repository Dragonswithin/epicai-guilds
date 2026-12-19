package ai.epic.guilds.domain;

import java.util.List;
import org.bukkit.Material;

public record GuildWorkDefinition(
        String id,
        String name,
        Material displayMaterial,
        String schematicPath,
        int placementRadius,
        int maxBlocks,
        List<ItemAmount> requirements,
        GuildWorkPerk perk
) {
    public GuildWorkDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("work id cannot be blank");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("work name cannot be blank");
        }
        if (displayMaterial == null) {
            throw new IllegalArgumentException("work display material cannot be null");
        }
        if (schematicPath == null || schematicPath.isBlank()) {
            throw new IllegalArgumentException("work schematic path cannot be blank");
        }
        if (placementRadius <= 0) {
            throw new IllegalArgumentException("work placement radius must be positive");
        }
        if (maxBlocks <= 0) {
            throw new IllegalArgumentException("work max blocks must be positive");
        }
        requirements = List.copyOf(requirements);
        if (requirements.isEmpty()) {
            throw new IllegalArgumentException("work requirements cannot be empty");
        }
    }
}
