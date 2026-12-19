package ai.epic.guilds.api;

import ai.epic.guilds.domain.TaskType;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.potion.PotionType;

public record GuildAssignmentProgressRequest(
        TaskType type,
        Material material,
        EntityType entityType,
        String biome,
        Set<String> enchantments,
        PotionType potionType,
        int amount
) {
    public GuildAssignmentProgressRequest {
        enchantments = enchantments == null ? Set.of() : Set.copyOf(enchantments);
    }
}
