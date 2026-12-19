package ai.epic.guilds.api;

import ai.epic.guilds.domain.TaskType;
import java.time.Instant;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.potion.PotionType;

public record GuildAssignmentSnapshot(
        long id,
        String taskId,
        TaskType type,
        String description,
        int goal,
        int progress,
        int guildXp,
        Set<Material> materials,
        Set<EntityType> entities,
        Set<String> biomes,
        Set<String> enchantments,
        Set<PotionType> potions,
        Instant issuedAt,
        Instant expiresAt,
        boolean complete,
        boolean turnedIn
) {
    public GuildAssignmentSnapshot {
        materials = Set.copyOf(materials);
        entities = Set.copyOf(entities);
        biomes = Set.copyOf(biomes);
        enchantments = Set.copyOf(enchantments);
        potions = Set.copyOf(potions);
    }
}
