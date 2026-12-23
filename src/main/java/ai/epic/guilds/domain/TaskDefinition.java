package ai.epic.guilds.domain;

import java.util.Set;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.potion.PotionType;

/**
 * One Guild Assignment a guild can give, as configured under {@code tasks} or generated from the
 * guild's shop trades by {@code GuildConfigLoader}. {@link AssignmentSelector} draws from these, and
 * a drawn one becomes the player's {@link ActiveAssignment}. Immutable. An empty set of materials,
 * entities, biomes, enchantments or potions means that any of them counts.
 */
public record TaskDefinition(
        String id,
        TaskType type,
        String description,
        int minLevel,
        int goal,
        int xp,
        Set<Material> materials,
        Set<EntityType> entities,
        Set<String> biomes,
        Set<String> enchantments,
        Set<PotionType> potions
) {
    public TaskDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("task id cannot be blank");
        }
        if (type == null) {
            throw new IllegalArgumentException("task type cannot be null");
        }
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("task description cannot be blank");
        }
        if (minLevel < 1) {
            throw new IllegalArgumentException("task min level must be at least 1");
        }
        if (goal <= 0) {
            throw new IllegalArgumentException("task goal must be positive");
        }
        if (xp < 0) {
            throw new IllegalArgumentException("task xp cannot be negative");
        }
        materials = Set.copyOf(materials);
        entities = Set.copyOf(entities);
        biomes = Set.copyOf(biomes);
        enchantments = Set.copyOf(enchantments);
        potions = Set.copyOf(potions);
    }

    /**
     * Whether a member of this Guild Level can be given the Assignment. Open does not mean it will be
     * drawn.
     *
     * @param guildLevel the member's Guild Level; anything below 1 counts as 1
     * @return true when the level is high enough
     */
    public boolean openAt(int guildLevel) {
        return minLevel <= Math.max(1, guildLevel);
    }

    public boolean matches(Material material) {
        return materials.isEmpty() || materials.contains(material);
    }

    public boolean matches(EntityType entityType) {
        return entities.isEmpty() || entities.contains(entityType);
    }

    public boolean matchesBiome(String biome) {
        return biomes.isEmpty() || biomes.contains(biome);
    }

    public boolean matchesAnyEnchantments(Set<String> appliedEnchantments) {
        return enchantments.isEmpty() || appliedEnchantments.stream().anyMatch(enchantments::contains);
    }

    public boolean matchesPotion(PotionType potionType) {
        return potions.isEmpty() || potionType != null && potions.contains(potionType);
    }
}
