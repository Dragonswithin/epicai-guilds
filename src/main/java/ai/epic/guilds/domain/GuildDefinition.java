package ai.epic.guilds.domain;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;

/**
 * One guild as configured: identity, level curve, join costs, Assignments, Guild Works, Kits, the
 * goods its shop trades, Boosts and Passive Perks, and its leader's presentation. Built by
 * {@code GuildConfigLoader} and immutable.
 *
 * <p>{@code shopTrades} and {@code potionTrades} say only what the guild trades (its shop lists);
 * what those goods are worth is EpicAI-Core's economy, read per decision through
 * {@code ai.epic.guilds.economy.ShopPricing}.
 */
public record GuildDefinition(
        String id,
        String name,
        String memberTitle,
        Material displayMaterial,
        Map<Integer, Integer> levelThresholds,
        List<JoinRequirement> joinRequirements,
        List<TaskDefinition> tasks,
        List<GuildWorkDefinition> works,
        Map<String, KitDefinition> kits,
        Set<Material> shopTrades,
        Set<PotionType> potionTrades,
        List<BuffDefinition> buffs,
        MannequinDefinition leader
) {
    public GuildDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("guild id cannot be blank");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("guild name cannot be blank");
        }
        if (memberTitle == null || memberTitle.isBlank()) {
            throw new IllegalArgumentException("guild member title cannot be blank");
        }
        if (displayMaterial == null) {
            throw new IllegalArgumentException("display material cannot be null");
        }
        levelThresholds = Map.copyOf(levelThresholds);
        joinRequirements = List.copyOf(joinRequirements);
        tasks = List.copyOf(tasks);
        works = List.copyOf(works);
        kits = Map.copyOf(kits);
        shopTrades = Set.copyOf(shopTrades);
        potionTrades = Set.copyOf(potionTrades);
        buffs = List.copyOf(buffs);
        if (leader == null) {
            throw new IllegalArgumentException("leader definition cannot be null");
        }
    }

    public Optional<KitDefinition> kit(String kitId) {
        return Optional.ofNullable(kits.get(kitId.toLowerCase()));
    }

    /** Every Kit in the order players see them: by the Guild Level that unlocks it, then by ID. */
    public List<KitDefinition> kitsByLevel() {
        return kits.values().stream()
                .sorted(Comparator.comparingInt(KitDefinition::requiredLevel).thenComparing(KitDefinition::id))
                .toList();
    }

    /**
     * What one Guild Level itself adds, without what lower levels already gave.
     *
     * @param level the Guild Level
     * @param type {@link BuffType#POTION} for Boosts, {@link BuffType#EVENT} for Passive Perks
     * @return its entries by key
     */
    public List<BuffDefinition> buffsAtLevel(int level, BuffType type) {
        return buffs.stream()
                .filter(buff -> buff.type() == type && buff.level() == level)
                .sorted(Comparator.comparing(BuffDefinition::key))
                .toList();
    }

    public int maxLevel() {
        return levelThresholds.keySet().stream().max(Comparator.naturalOrder()).orElse(1);
    }
}
