package ai.epic.guilds.domain;

import java.time.Instant;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.potion.PotionType;

public record ActiveAssignment(
        long id,
        String taskId,
        TaskType type,
        String description,
        int goal,
        int progress,
        int xp,
        Set<Material> materials,
        Set<EntityType> entities,
        Set<String> biomes,
        Set<String> enchantments,
        Set<PotionType> potions,
        Instant issuedAt,
        Instant expiresAt,
        boolean turnedIn
) {
    public ActiveAssignment {
        materials = Set.copyOf(materials);
        entities = Set.copyOf(entities);
        biomes = Set.copyOf(biomes);
        enchantments = Set.copyOf(enchantments);
        potions = Set.copyOf(potions);
    }

    public boolean complete() {
        return progress >= goal;
    }

    public boolean expired(Instant now) {
        return !now.isBefore(expiresAt);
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

    public ActiveAssignment withProgress(int newProgress) {
        return new ActiveAssignment(
                id,
                taskId,
                type,
                description,
                goal,
                Math.min(goal, Math.max(progress, newProgress)),
                xp,
                materials,
                entities,
                biomes,
                enchantments,
                potions,
                issuedAt,
                expiresAt,
                turnedIn
        );
    }

    public ActiveAssignment withTurnedIn(boolean newTurnedIn) {
        return new ActiveAssignment(
                id,
                taskId,
                type,
                description,
                goal,
                progress,
                xp,
                materials,
                entities,
                biomes,
                enchantments,
                potions,
                issuedAt,
                expiresAt,
                newTurnedIn
        );
    }
}
