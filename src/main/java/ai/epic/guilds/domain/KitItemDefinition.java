package ai.epic.guilds.domain;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.bukkit.Material;

public record KitItemDefinition(
        Material material,
        List<Material> randomMaterials,
        KitItemLootTable lootTable,
        Set<Material> excludedMaterials,
        String randomGroup,
        boolean randomNoRepeat,
        int amount,
        boolean protectedItem,
        String nameFormat,
        Map<String, Integer> enchantments
) {
    public KitItemDefinition(Material material, int amount, boolean protectedItem, String nameFormat, Map<String, Integer> enchantments) {
        this(material, List.of(), null, Set.of(), "", false, amount, protectedItem, nameFormat, enchantments);
    }

    public KitItemDefinition(Material material, List<Material> randomMaterials, int amount, boolean protectedItem, String nameFormat, Map<String, Integer> enchantments) {
        this(material, randomMaterials, null, Set.of(), "", false, amount, protectedItem, nameFormat, enchantments);
    }

    public KitItemDefinition {
        randomMaterials = randomMaterials == null ? List.of() : List.copyOf(randomMaterials);
        excludedMaterials = excludedMaterials == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(excludedMaterials));
        int sources = (material == null ? 0 : 1)
                + (randomMaterials.isEmpty() ? 0 : 1)
                + (lootTable == null ? 0 : 1);
        if (sources == 0) {
            throw new IllegalArgumentException("kit item must define material, random materials, or loot table");
        }
        if (sources > 1) {
            throw new IllegalArgumentException("kit item must define only one item source");
        }
        if (!randomMaterials.isEmpty()) {
            material = randomMaterials.getFirst();
        }
        if (lootTable == null && !excludedMaterials.isEmpty()) {
            throw new IllegalArgumentException("excluded materials require a loot table");
        }
        randomGroup = randomGroup == null ? "" : randomGroup;
        if (randomNoRepeat && randomMaterials.isEmpty()) {
            throw new IllegalArgumentException("random no-repeat requires random materials");
        }
        if (amount <= 0) {
            throw new IllegalArgumentException("kit item amount must be positive");
        }
        nameFormat = nameFormat == null ? "" : nameFormat;
        enchantments = enchantments == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(enchantments));
    }

    public Material material(Random random) {
        if (lootTable != null) {
            throw new IllegalStateException("loot table kit items do not have a fixed material");
        }
        if (randomMaterials.isEmpty()) {
            return material;
        }
        return randomMaterials.get(random.nextInt(randomMaterials.size()));
    }

    public Material material(Random random, Set<Material> excludedChoices) {
        if (lootTable != null) {
            throw new IllegalStateException("loot table kit items do not have a fixed material");
        }
        if (randomMaterials.isEmpty()) {
            return material;
        }
        Set<Material> excluded = excludedChoices == null ? Set.of() : excludedChoices;
        List<Material> choices = randomMaterials.stream()
                .filter(candidate -> !excluded.contains(candidate))
                .collect(Collectors.toList());
        if (choices.isEmpty()) {
            choices = randomMaterials;
        }
        return choices.get(random.nextInt(choices.size()));
    }
}
