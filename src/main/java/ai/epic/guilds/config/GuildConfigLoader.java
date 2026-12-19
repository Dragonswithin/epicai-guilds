package ai.epic.guilds.config;

import ai.epic.core.api.economy.EconomySnapshot;
import ai.epic.guilds.domain.BuffDefinition;
import ai.epic.guilds.domain.BuffType;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.GuildWorkDefinition;
import ai.epic.guilds.domain.GuildWorkPerk;
import ai.epic.guilds.domain.GuildWorkPerkType;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.JoinRequirement;
import ai.epic.guilds.domain.KitItemDefinition;
import ai.epic.guilds.domain.KitItemLootTable;
import ai.epic.guilds.domain.KitDefinition;
import ai.epic.guilds.domain.LeaderCustomSkin;
import ai.epic.guilds.domain.LeaderEquipmentDefinition;
import ai.epic.guilds.domain.LeaderEquipmentTrim;
import ai.epic.guilds.domain.MannequinDefinition;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import ai.epic.guilds.economy.ShopPricing;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.key.Key;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.EntityType;
import org.bukkit.profile.PlayerTextures;
import org.bukkit.potion.PotionType;

/**
 * Reads the plugin's {@code config.yml} into the immutable {@link GuildCatalog}
 * that every guild rule works from: level thresholds, the guilds with their
 * Assignments, shops, Kits, Boosts, Passive Perks, Guild Works and leader
 * presentation.
 *
 * <p>Each guild's {@code shop.trades} and {@code shop.potion-effects} say what
 * it trades. EpicAI-Core's economy supplies the values.
 * The delivery Assignments and generated join costs are
 * derived here from each listed item's own worth in Core at load
 * ({@code ShopPricing.stackValue}: base times index, no money scale), so they
 * follow moved values and change only when the configuration
 * is loaded again: at a restart or {@code /epicaiguilds reload}.
 *
 * <p>{@link #load} validates as it reads and throws {@link ConfigLoadException}
 * naming the first invalid setting and its path; it never returns a partial
 * catalog. The loader holds no state, so {@code EpicAiGuildsConfiguration}
 * keeps one instance and calls it again on every reload.
 *
 * <p>Names are checked without a running server: materials through
 * {@link Material#matchMaterial}, and biomes against the fixed
 * {@code VALID_BIOMES} list, which must gain every biome a new Minecraft
 * version adds before a task can name it.
 */
public final class GuildConfigLoader {
    private static final int DEFAULT_GENERATED_JOIN_AMOUNT = 320;
    private static final int DEFAULT_GENERATED_JOIN_MAX_OPTIONS = 12;
    private static final double DEFAULT_GENERATED_JOIN_MAX_STACK_PRICE = 2D;
    private static final int DEFAULT_SILK_TOUCH_DELIVERY_MIN_LEVEL = 4;
    private static final int DEFAULT_WORK_PLACEMENT_RADIUS = 48;
    private static final int DEFAULT_WORK_MAX_BLOCKS = 5000;
    private static final Set<Material> RARE_LOOT_SHOP_TASK_EXCLUSIONS = Set.of(
            Material.DISC_FRAGMENT_5,
            Material.ECHO_SHARD,
            Material.ELYTRA,
            Material.ENCHANTED_GOLDEN_APPLE,
            Material.HEART_OF_THE_SEA,
            Material.HEAVY_CORE,
            Material.MACE,
            Material.OMINOUS_TRIAL_KEY,
            Material.RECOVERY_COMPASS,
            Material.TRIAL_KEY
    );
    private static final Set<Material> DEFAULT_SILK_TOUCH_DELIVERY_MATERIALS = Set.of(
            Material.AMETHYST_CLUSTER,
            Material.BEE_NEST,
            Material.BLUE_ICE,
            Material.BRAIN_CORAL,
            Material.BRAIN_CORAL_BLOCK,
            Material.BRAIN_CORAL_FAN,
            Material.BROWN_MUSHROOM_BLOCK,
            Material.BUBBLE_CORAL,
            Material.BUBBLE_CORAL_BLOCK,
            Material.BUBBLE_CORAL_FAN,
            Material.CALIBRATED_SCULK_SENSOR,
            Material.COAL_ORE,
            Material.COPPER_ORE,
            Material.CREAKING_HEART,
            Material.CRIMSON_NYLIUM,
            Material.DEAD_BRAIN_CORAL,
            Material.DEAD_BRAIN_CORAL_FAN,
            Material.DEAD_BUBBLE_CORAL,
            Material.DEAD_BUBBLE_CORAL_FAN,
            Material.DEAD_FIRE_CORAL,
            Material.DEAD_FIRE_CORAL_FAN,
            Material.DEAD_HORN_CORAL,
            Material.DEAD_HORN_CORAL_FAN,
            Material.DEAD_TUBE_CORAL,
            Material.DEAD_TUBE_CORAL_FAN,
            Material.DEEPSLATE_COAL_ORE,
            Material.DEEPSLATE_COPPER_ORE,
            Material.DEEPSLATE_DIAMOND_ORE,
            Material.DEEPSLATE_EMERALD_ORE,
            Material.DEEPSLATE_GOLD_ORE,
            Material.DEEPSLATE_IRON_ORE,
            Material.DEEPSLATE_LAPIS_ORE,
            Material.DEEPSLATE_REDSTONE_ORE,
            Material.DIAMOND_ORE,
            Material.EMERALD_ORE,
            Material.FIRE_CORAL,
            Material.FIRE_CORAL_BLOCK,
            Material.FIRE_CORAL_FAN,
            Material.GOLD_ORE,
            Material.GRASS_BLOCK,
            Material.HORN_CORAL,
            Material.HORN_CORAL_BLOCK,
            Material.HORN_CORAL_FAN,
            Material.ICE,
            Material.IRON_ORE,
            Material.LAPIS_ORE,
            Material.LARGE_AMETHYST_BUD,
            Material.MEDIUM_AMETHYST_BUD,
            Material.MUSHROOM_STEM,
            Material.MYCELIUM,
            Material.NETHER_GOLD_ORE,
            Material.NETHER_QUARTZ_ORE,
            Material.PACKED_ICE,
            Material.PODZOL,
            Material.RED_MUSHROOM_BLOCK,
            Material.REDSTONE_ORE,
            Material.SCULK,
            Material.SCULK_CATALYST,
            Material.SCULK_SENSOR,
            Material.SCULK_SHRIEKER,
            Material.SCULK_VEIN,
            Material.SMALL_AMETHYST_BUD,
            Material.TUBE_CORAL,
            Material.TUBE_CORAL_BLOCK,
            Material.TUBE_CORAL_FAN,
            Material.TURTLE_EGG,
            Material.WARPED_NYLIUM
    );

    private static final Set<String> VALID_LEADER_EQUIPMENT_SLOTS = Set.of(
            "main_hand",
            "off_hand",
            "head",
            "chest",
            "legs",
            "feet"
    );
    private static final Set<String> VALID_TRIM_MATERIALS = Set.of(
            "AMETHYST",
            "COPPER",
            "DIAMOND",
            "EMERALD",
            "GOLD",
            "IRON",
            "LAPIS",
            "NETHERITE",
            "QUARTZ",
            "REDSTONE",
            "RESIN"
    );
    private static final Set<String> VALID_TRIM_PATTERNS = Set.of(
            "BOLT",
            "COAST",
            "DUNE",
            "EYE",
            "FLOW",
            "HOST",
            "RAISER",
            "RIB",
            "SENTRY",
            "SHAPER",
            "SILENCE",
            "SNOUT",
            "SPIRE",
            "TIDE",
            "VEX",
            "WARD",
            "WAYFINDER",
            "WILD"
    );

    private static final Set<String> VALID_BIOMES = Set.of(
            "BADLANDS",
            "BAMBOO_JUNGLE",
            "BASALT_DELTAS",
            "BEACH",
            "BIRCH_FOREST",
            "CHERRY_GROVE",
            "COLD_OCEAN",
            "CRIMSON_FOREST",
            "DAPPLED_FOREST",
            "DARK_FOREST",
            "DEEP_COLD_OCEAN",
            "DEEP_DARK",
            "DEEP_FROZEN_OCEAN",
            "DEEP_LUKEWARM_OCEAN",
            "DEEP_OCEAN",
            "DESERT",
            "DRIPSTONE_CAVES",
            "END_BARRENS",
            "END_HIGHLANDS",
            "END_MIDLANDS",
            "ERODED_BADLANDS",
            "FLOWER_FOREST",
            "FOREST",
            "FROZEN_OCEAN",
            "FROZEN_PEAKS",
            "FROZEN_RIVER",
            "GROVE",
            "ICE_SPIKES",
            "JAGGED_PEAKS",
            "JUNGLE",
            "LUKEWARM_OCEAN",
            "LUSH_CAVES",
            "MANGROVE_SWAMP",
            "MEADOW",
            "MUSHROOM_FIELDS",
            "NETHER_WASTES",
            "OCEAN",
            "OLD_GROWTH_BIRCH_FOREST",
            "OLD_GROWTH_PINE_TAIGA",
            "OLD_GROWTH_SPRUCE_TAIGA",
            "PALE_GARDEN",
            "PLAINS",
            "RIVER",
            "SAVANNA",
            "SAVANNA_PLATEAU",
            "SMALL_END_ISLANDS",
            "SNOWY_BEACH",
            "SNOWY_PLAINS",
            "SNOWY_SLOPES",
            "SNOWY_TAIGA",
            "SOUL_SAND_VALLEY",
            "SPARSE_JUNGLE",
            "STONY_PEAKS",
            "STONY_SHORE",
            "SUNFLOWER_PLAINS",
            "SWAMP",
            "TAIGA",
            "THE_END",
            "THE_VOID",
            "WARM_OCEAN",
            "WARPED_FOREST",
            "WINDSWEPT_FOREST",
            "WINDSWEPT_GRAVELLY_HILLS",
            "WINDSWEPT_HILLS",
            "WINDSWEPT_SAVANNA",
            "WOODED_BADLANDS"
    );

    private static final Set<String> VALID_ENCHANTMENTS = Set.of(
            "PROTECTION",
            "FIRE_PROTECTION",
            "FEATHER_FALLING",
            "BLAST_PROTECTION",
            "PROJECTILE_PROTECTION",
            "RESPIRATION",
            "AQUA_AFFINITY",
            "THORNS",
            "DEPTH_STRIDER",
            "FROST_WALKER",
            "BINDING_CURSE",
            "SHARPNESS",
            "SMITE",
            "BANE_OF_ARTHROPODS",
            "KNOCKBACK",
            "FIRE_ASPECT",
            "LOOTING",
            "SWEEPING_EDGE",
            "EFFICIENCY",
            "SILK_TOUCH",
            "UNBREAKING",
            "FORTUNE",
            "POWER",
            "PUNCH",
            "FLAME",
            "INFINITY",
            "LUCK_OF_THE_SEA",
            "LURE",
            "LOYALTY",
            "IMPALING",
            "RIPTIDE",
            "CHANNELING",
            "MULTISHOT",
            "QUICK_CHARGE",
            "PIERCING",
            "DENSITY",
            "BREACH",
            "WIND_BURST",
            "MENDING",
            "VANISHING_CURSE",
            "SOUL_SPEED",
            "SWIFT_SNEAK",
            "LUNGE"
    );

    /**
     * Reads the configuration against what EpicAI-Core's economy says things are worth now.
     *
     * @param config the plugin's {@code config.yml}
     * @param economy Core's economy snapshot, which values the generated join costs and delivery
     *     Assignments (each guild's shop list says what it trades; Core says what that is worth)
     * @return the catalog
     * @throws ConfigLoadException naming the first invalid setting, or why the snapshot cannot value
     *     a guild shop
     */
    public GuildCatalog load(FileConfiguration config, EconomySnapshot economy) {
        ConfigurationSection guildsSection = requireSection(config, "guilds");
        Material shopCurrency = material(config.getString("settings.shop-currency", "DIAMOND"), "settings.shop-currency");
        ShopPricing values = ShopPricing.from(economy, shopCurrency).orElseThrow(() -> new ConfigLoadException(
                "EpicAI-Core's economy cannot value guild goods in " + shopCurrency + " ("
                        + ShopPricing.unavailableReason(economy, shopCurrency) + ")"));
        Map<Integer, Integer> levelThresholds = loadLevelThresholds(config);
        int silkTouchDeliveryMinLevel = Math.min(
                5,
                positiveInt(config, "settings.silk-touch-delivery-min-level", DEFAULT_SILK_TOUCH_DELIVERY_MIN_LEVEL)
        );
        Set<Material> silkTouchDeliveryMaterials = loadSilkTouchDeliveryMaterials(config);
        Map<String, GuildDefinition> guilds = new LinkedHashMap<>();

        for (String guildId : guildsSection.getKeys(false)) {
            ConfigurationSection section = requireSection(guildsSection, guildId);
            String normalizedId = normalize(guildId);
            guilds.put(normalizedId, loadGuild(
                    normalizedId,
                    section,
                    levelThresholds,
                    silkTouchDeliveryMinLevel,
                    silkTouchDeliveryMaterials,
                    values
            ));
        }

        return new GuildCatalog(
                guilds,
                positiveInt(config, "settings.assignment-count", 4),
                Duration.ofHours(positiveInt(config, "settings.assignment-duration-hours", 24)),
                config.getDouble("settings.leader-interact-distance", 4.5D),
                Duration.ofSeconds(positiveInt(config, "settings.buff-refresh-seconds", 30)),
                config.getBoolean("settings.task-scoreboard-enabled", true),
                config.getBoolean("settings.task-scoreboard-default-enabled", true),
                Duration.ofSeconds(positiveInt(config, "settings.task-scoreboard-refresh-seconds", 5)),
                positiveIntList(config, "settings.assignment-completion-bonus-xp", List.of(2, 3, 5, 8)),
                positiveInt(config, "settings.assignment-streak-max-days", 5),
                Math.max(0D, config.getDouble("settings.assignment-streak-bonus-percent-per-day", 0.5D)),
                shopCurrency
        );
    }

    private GuildDefinition loadGuild(
            String guildId,
            ConfigurationSection section,
            Map<Integer, Integer> levelThresholds,
            int silkTouchDeliveryMinLevel,
            Set<Material> silkTouchDeliveryMaterials,
            ShopPricing values
    ) {
        String name = section.getString("name", guildId);
        String memberTitle = section.getString("member-title", name);
        Material displayMaterial = material(section.getString("display-material"), section.getCurrentPath() + ".display-material");
        MannequinDefinition leader = loadLeader(requireSection(section, "leader"));
        Set<Material> shopTrades = loadShopTrades(section);
        Set<PotionType> potionTrades = loadPotionTrades(section);
        Map<Material, Double> stackValues = new LinkedHashMap<>();
        shopTrades.forEach(material -> stackValues.put(material, values.stackValue(material)));
        Map<PotionType, Double> potionValues = new LinkedHashMap<>();
        potionTrades.forEach(potion -> potionValues.put(potion, values.potionEffectStackValue(potion)));
        List<JoinRequirement> joinRequirements = loadJoinRequirements(
                section,
                memberTitle,
                stackValues,
                silkTouchDeliveryMinLevel,
                silkTouchDeliveryMaterials
        );
        Map<String, KitDefinition> kits = loadKits(section.getConfigurationSection("kits"));
        List<GuildWorkDefinition> works = loadWorks(section.getConfigurationSection("works"));
        List<TaskDefinition> tasks = addGeneratedShopDeliveryTasks(
                loadTasks(requireSection(section, "tasks")),
                stackValues,
                potionValues,
                silkTouchDeliveryMinLevel,
                silkTouchDeliveryMaterials
        );
        List<BuffDefinition> buffs = loadBuffs(section);

        return new GuildDefinition(guildId, name, memberTitle, displayMaterial, levelThresholds, joinRequirements, tasks, works, kits, shopTrades, potionTrades, buffs, leader);
    }

    private Map<Integer, Integer> loadLevelThresholds(FileConfiguration config) {
        ConfigurationSection section = requireSection(config, "level-thresholds");
        Map<Integer, Integer> thresholds = new LinkedHashMap<>();
        for (String key : section.getKeys(false)) {
            try {
                int level = Integer.parseInt(key);
                int xp = nonNegativeInt(config, "level-thresholds." + key, 0);
                thresholds.put(level, xp);
            } catch (NumberFormatException ex) {
                throw new ConfigLoadException("Invalid level key: " + key);
            }
        }
        if (!thresholds.containsKey(1) || thresholds.get(1) != 0) {
            throw new ConfigLoadException("level-thresholds must contain level 1 with 0 XP");
        }
        return thresholds;
    }

    private List<Integer> positiveIntList(FileConfiguration config, String path, List<Integer> defaults) {
        List<Integer> values = config.getIntegerList(path);
        if (values.isEmpty()) {
            values = defaults;
        }
        List<Integer> checked = new ArrayList<>();
        for (Integer value : values) {
            if (value == null || value < 0) {
                throw new ConfigLoadException(path + " must contain non-negative integers");
            }
            checked.add(value);
        }
        return checked;
    }

    private MannequinDefinition loadLeader(ConfigurationSection section) {
        Map<String, LeaderEquipmentDefinition> equipment = new LinkedHashMap<>();
        ConfigurationSection equipmentSection = section.getConfigurationSection("equipment");
        if (equipmentSection != null) {
            for (String slot : equipmentSection.getKeys(false)) {
                String normalizedSlot = leaderEquipmentSlot(slot, equipmentSection.getCurrentPath() + "." + slot);
                equipment.put(normalizedSlot, leaderEquipment(equipmentSection, slot));
            }
        }
        return new MannequinDefinition(
                section.getString("name", "Guild Leader"),
                section.getString("description", ""),
                section.getString("profile-name", ""),
                skinTexture(section),
                skinModel(section),
                customSkin(section),
                equipment
        );
    }

    private LeaderEquipmentDefinition leaderEquipment(ConfigurationSection equipmentSection, String slot) {
        String path = equipmentSection.getCurrentPath() + "." + slot;
        ConfigurationSection section = equipmentSection.getConfigurationSection(slot);
        if (section == null) {
            return LeaderEquipmentDefinition.simple(material(equipmentSection.getString(slot), path));
        }

        Material material = material(section.getString("material"), path + ".material");
        Color color = leaderEquipmentColor(section, material, path);
        LeaderEquipmentTrim trim = leaderEquipmentTrim(section, material, path);
        return new LeaderEquipmentDefinition(
                material,
                section.getString("name", ""),
                section.getBoolean("glint", false),
                color,
                trim
        );
    }

    private String leaderEquipmentSlot(String slot, String path) {
        String normalized = normalize(slot);
        normalized = switch (normalized) {
            case "main_hand" -> "main_hand";
            case "off_hand" -> "off_hand";
            case "helmet" -> "head";
            case "chestplate" -> "chest";
            case "leggings" -> "legs";
            case "boots" -> "feet";
            default -> normalized;
        };
        if (!VALID_LEADER_EQUIPMENT_SLOTS.contains(normalized)) {
            throw new ConfigLoadException("Invalid leader equipment slot " + slot + " at " + path);
        }
        return normalized;
    }

    private Color leaderEquipmentColor(ConfigurationSection section, Material material, String path) {
        String rawColor = section.getString("color", "");
        if (rawColor == null || rawColor.isBlank()) {
            return null;
        }
        if (!isLeatherArmor(material)) {
            throw new ConfigLoadException("Leader equipment color requires leather armor at " + path + ".color");
        }
        String hex = rawColor.startsWith("#") ? rawColor.substring(1) : rawColor;
        if (!hex.matches("[0-9a-fA-F]{6}")) {
            throw new ConfigLoadException("Invalid leader equipment color " + rawColor + " at " + path + ".color");
        }
        return Color.fromRGB(Integer.parseInt(hex, 16));
    }

    private LeaderEquipmentTrim leaderEquipmentTrim(ConfigurationSection section, Material material, String path) {
        ConfigurationSection trimSection = section.getConfigurationSection("trim");
        if (trimSection == null) {
            return null;
        }
        if (!isArmor(material)) {
            throw new ConfigLoadException("Leader equipment trim requires armor at " + path + ".trim");
        }
        String trimMaterial = trimMaterial(trimSection.getString("material"), path + ".trim.material");
        String trimPattern = trimPattern(trimSection.getString("pattern"), path + ".trim.pattern");
        return new LeaderEquipmentTrim(trimMaterial, trimPattern);
    }

    private boolean isLeatherArmor(Material material) {
        return material == Material.LEATHER_HELMET
                || material == Material.LEATHER_CHESTPLATE
                || material == Material.LEATHER_LEGGINGS
                || material == Material.LEATHER_BOOTS;
    }

    private boolean isArmor(Material material) {
        String name = material.name();
        return name.endsWith("_HELMET")
                || name.endsWith("_CHESTPLATE")
                || name.endsWith("_LEGGINGS")
                || name.endsWith("_BOOTS")
                || material == Material.TURTLE_HELMET;
    }

    private String trimMaterial(String name, String path) {
        String key = trimKey(name, path);
        if (!VALID_TRIM_MATERIALS.contains(key)) {
            throw new ConfigLoadException("Invalid trim material " + name + " at " + path);
        }
        return key;
    }

    private String trimPattern(String name, String path) {
        String key = trimKey(name, path);
        if (!VALID_TRIM_PATTERNS.contains(key)) {
            throw new ConfigLoadException("Invalid trim pattern " + name + " at " + path);
        }
        return key;
    }

    private String trimKey(String name, String path) {
        if (name == null || name.isBlank()) {
            throw new ConfigLoadException("Missing trim key at " + path);
        }
        return name.trim().toUpperCase(Locale.ROOT).replace("MINECRAFT:", "").replace('-', '_');
    }

    private LeaderCustomSkin customSkin(ConfigurationSection section) {
        ConfigurationSection customSkinSection = section.getConfigurationSection("custom-skin");
        if (customSkinSection == null) {
            return null;
        }
        String textureValue = customSkinSection.getString("texture-value", "");
        if (textureValue == null || textureValue.isBlank()) {
            throw new ConfigLoadException("Missing custom skin texture value at " + customSkinSection.getCurrentPath() + ".texture-value");
        }
        try {
            Base64.getDecoder().decode(textureValue);
        } catch (IllegalArgumentException exception) {
            throw new ConfigLoadException("Invalid custom skin texture value at " + customSkinSection.getCurrentPath() + ".texture-value");
        }
        return new LeaderCustomSkin(textureValue, customSkinSection.getString("texture-signature", ""));
    }

    private Key skinTexture(ConfigurationSection section) {
        String texture = section.getString("skin-texture", "");
        if (texture == null || texture.isBlank()) {
            return null;
        }
        if (!Key.parseable(texture)) {
            throw new ConfigLoadException("Invalid skin texture key " + texture + " at " + section.getCurrentPath() + ".skin-texture");
        }
        return Key.key(texture);
    }

    private PlayerTextures.SkinModel skinModel(ConfigurationSection section) {
        String model = section.getString("skin-model", "CLASSIC");
        try {
            return PlayerTextures.SkinModel.valueOf(model.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ConfigLoadException("Invalid skin model " + model + " at " + section.getCurrentPath() + ".skin-model");
        }
    }

    private List<JoinRequirement> loadJoinRequirements(
            ConfigurationSection section,
            String memberTitle,
            Map<Material, Double> stackValues,
            int silkTouchDeliveryMinLevel,
            Set<Material> silkTouchDeliveryMaterials
    ) {
        ConfigurationSection generatedSection = section.getConfigurationSection("join-cost");
        if (generatedSection != null && generatedSection.getBoolean("generated", false)) {
            return generatedJoinRequirements(
                    generatedSection,
                    memberTitle,
                    stackValues,
                    silkTouchDeliveryMinLevel,
                    silkTouchDeliveryMaterials
            );
        }

        List<JoinRequirement> requirements = new ArrayList<>();
        int index = 0;
        for (Map<?, ?> rawRequirement : section.getMapList("join-cost")) {
            String path = section.getCurrentPath() + ".join-cost[" + index + "]";
            Set<Material> acceptedMaterials = new LinkedHashSet<>();
            if (rawRequirement.containsKey("material")) {
                acceptedMaterials.add(material(String.valueOf(rawRequirement.get("material")), path + ".material"));
            }
            Object rawAnyOf = rawRequirement.get("any-of");
            if (rawAnyOf instanceof Iterable<?> values) {
                for (Object rawMaterial : values) {
                    acceptedMaterials.add(material(String.valueOf(rawMaterial), path + ".any-of"));
                }
            }
            if (acceptedMaterials.isEmpty()) {
                throw new ConfigLoadException("Missing material or any-of list at " + path);
            }
            Object rawLabel = rawRequirement.get("label");
            String label = rawLabel == null ? defaultRequirementLabel(acceptedMaterials) : String.valueOf(rawLabel);
            int amount = asPositiveInt(rawRequirement.get("amount"), path + ".amount", 1);
            requirements.add(new JoinRequirement(label, acceptedMaterials, amount));
            index++;
        }
        return requirements;
    }

    private List<JoinRequirement> generatedJoinRequirements(
            ConfigurationSection section,
            String memberTitle,
            Map<Material, Double> stackValues,
            int silkTouchDeliveryMinLevel,
            Set<Material> silkTouchDeliveryMaterials
    ) {
        int amount = positiveInt(section, "amount", DEFAULT_GENERATED_JOIN_AMOUNT);
        int maxOptions = positiveInt(section, "max-options", DEFAULT_GENERATED_JOIN_MAX_OPTIONS);
        double maxStackPrice = positiveDouble(section, "max-stack-price", DEFAULT_GENERATED_JOIN_MAX_STACK_PRICE);
        Set<Material> materials = stackValues.entrySet().stream()
                .filter(entry -> generatedJoinCandidate(
                        entry.getKey(),
                        entry.getValue(),
                        maxStackPrice,
                        silkTouchDeliveryMinLevel,
                        silkTouchDeliveryMaterials
                ))
                .sorted(Map.Entry.<Material, Double>comparingByValue()
                        .thenComparing(entry -> entry.getKey().name()))
                .limit(maxOptions)
                .map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        if (materials.isEmpty()) {
            throw new ConfigLoadException(section.getCurrentPath() + " generated join-cost has no easy shop materials");
        }
        String label = section.getString(
                "label",
                "any basic " + memberTitle.toLowerCase(Locale.ROOT) + " stock item"
        );
        return List.of(new JoinRequirement(label, materials, amount));
    }

    private boolean generatedJoinCandidate(
            Material material,
            double stackPrice,
            double maxStackPrice,
            int silkTouchDeliveryMinLevel,
            Set<Material> silkTouchDeliveryMaterials
    ) {
        if (isPotionMaterial(material) || !isGeneratedJoinStackableMaterial(material)) {
            return false;
        }
        if (stackPrice > maxStackPrice) {
            return false;
        }
        if (generatedShopDeliveryLevel(stackPrice, material, silkTouchDeliveryMinLevel, silkTouchDeliveryMaterials) > 1) {
            return false;
        }
        String name = material.name();
        return !name.endsWith("_SMITHING_TEMPLATE")
                && !name.endsWith("_POTTERY_SHERD")
                && !name.endsWith("_BANNER_PATTERN")
                && !name.startsWith("MUSIC_DISC_");
    }

    private boolean isGeneratedJoinStackableMaterial(Material material) {
        String name = material.name();
        if (name.endsWith("_SWORD")
                || name.endsWith("_PICKAXE")
                || name.endsWith("_AXE")
                || name.endsWith("_SHOVEL")
                || name.endsWith("_HOE")
                || name.endsWith("_HELMET")
                || name.endsWith("_CHESTPLATE")
                || name.endsWith("_LEGGINGS")
                || name.endsWith("_BOOTS")
                || name.endsWith("_HORSE_ARMOR")
                || name.endsWith("_NAUTILUS_ARMOR")
                || name.endsWith("_MINECART")
                || name.endsWith("_BUCKET")
                || name.endsWith("_BOAT")
                || name.endsWith("_CHEST_BOAT")
                || name.endsWith("_BUNDLE")
                || name.endsWith("_BED")
                || name.endsWith("_STEW")
                || name.endsWith("_SOUP")
                || name.endsWith("_POTION")
                || name.endsWith("_SPEAR")) {
            return false;
        }
        return switch (material) {
            case BOW,
                 BRUSH,
                 BUNDLE,
                 CAKE,
                 CROSSBOW,
                 ELYTRA,
                 FISHING_ROD,
                 FLINT_AND_STEEL,
                 LEAD,
                 MACE,
                 MINECART,
                 SADDLE,
                 SHEARS,
                 SHIELD,
                 TRIDENT,
                 WRITTEN_BOOK,
                 WRITABLE_BOOK -> false;
            default -> true;
        };
    }

    private Set<Material> loadShopTrades(ConfigurationSection guildSection) {
        Set<Material> trades = new LinkedHashSet<>();
        String path = guildSection.getCurrentPath() + ".shop.trades";
        int index = 0;
        for (String materialName : guildSection.getStringList("shop.trades")) {
            Material material = material(materialName, path + "[" + index + "]");
            index++;
            if (isRareLootShopTaskExclusion(material)) {
                continue;
            }
            if (!trades.add(material)) {
                throw new ConfigLoadException("Duplicate " + material + " at " + path);
            }
        }
        return trades;
    }

    private boolean isRareLootShopTaskExclusion(Material material) {
        String name = material.name();
        return RARE_LOOT_SHOP_TASK_EXCLUSIONS.contains(material)
                || name.endsWith("_NAUTILUS_ARMOR")
                || name.endsWith("_SMITHING_TEMPLATE")
                || name.endsWith("_POTTERY_SHERD")
                || name.endsWith("_BANNER_PATTERN")
                || name.startsWith("MUSIC_DISC_")
                || (name.endsWith("_HORSE_ARMOR") && material != Material.LEATHER_HORSE_ARMOR);
    }

    private Set<PotionType> loadPotionTrades(ConfigurationSection guildSection) {
        Set<PotionType> trades = new LinkedHashSet<>();
        String path = guildSection.getCurrentPath() + ".shop.potion-effects";
        int index = 0;
        for (String potionName : guildSection.getStringList("shop.potion-effects")) {
            PotionType potion = potion(potionName, path + "[" + index + "]");
            index++;
            if (!trades.add(potion)) {
                throw new ConfigLoadException("Duplicate " + potion + " at " + path);
            }
        }
        return trades;
    }

    private String defaultRequirementLabel(Set<Material> materials) {
        if (materials.size() == 1) {
            return prettyMaterial(materials.iterator().next());
        }
        return "any matching item";
    }

    private String prettyMaterial(Material material) {
        return material.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private List<GuildWorkDefinition> loadWorks(ConfigurationSection section) {
        if (section == null) {
            return List.of();
        }
        List<GuildWorkDefinition> works = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        for (String workId : section.getKeys(false)) {
            ConfigurationSection workSection = requireSection(section, workId);
            String normalizedId = normalize(workId);
            if (!ids.add(normalizedId)) {
                throw new ConfigLoadException("Duplicate Guild Works id " + workId + " at " + section.getCurrentPath());
            }
            String path = workSection.getCurrentPath();
            List<ItemAmount> requirements = loadWorkRequirements(requireSection(workSection, "requirements"));
            works.add(new GuildWorkDefinition(
                    normalizedId,
                    workSection.getString("name", workId),
                    material(workSection.getString("display-material", "STRUCTURE_BLOCK"), path + ".display-material"),
                    requiredString(workSection, "schematic", "Guild Works schematic path"),
                    strictPositiveInt(workSection, "placement-radius", DEFAULT_WORK_PLACEMENT_RADIUS, "Guild Works placement radius"),
                    strictPositiveInt(workSection, "max-blocks", DEFAULT_WORK_MAX_BLOCKS, "Guild Works max blocks"),
                    requirements,
                    loadWorkPerk(workSection.getConfigurationSection("perk"))
            ));
        }
        return works;
    }

    private List<ItemAmount> loadWorkRequirements(ConfigurationSection section) {
        List<ItemAmount> requirements = new ArrayList<>();
        for (String materialName : section.getKeys(false)) {
            Material material = material(materialName, section.getCurrentPath() + "." + materialName);
            if (material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR) {
                throw new ConfigLoadException("Guild Works requirement cannot use air at " + section.getCurrentPath() + "." + materialName);
            }
            requirements.add(new ItemAmount(material, strictPositiveInt(section, materialName, 1, "Guild Works requirement amount")));
        }
        if (requirements.isEmpty()) {
            throw new ConfigLoadException(section.getCurrentPath() + " must define at least one Guild Works requirement");
        }
        return List.copyOf(requirements);
    }

    private GuildWorkPerk loadWorkPerk(ConfigurationSection section) {
        if (section == null) {
            return null;
        }
        String path = section.getCurrentPath();
        String typeName = section.getString("type", "");
        GuildWorkPerkType type;
        try {
            type = GuildWorkPerkType.valueOf(normalize(typeName).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ConfigLoadException("Invalid Guild Works perk type " + typeName + " at " + path + ".type");
        }
        return new GuildWorkPerk(
                type,
                strictPositiveDouble(section, "radius", 12D, "Guild Works perk radius"),
                Math.max(0D, Math.min(100D, section.getDouble("chance-percent", 5D))),
                strictPositiveInt(section, "amount", 1, "Guild Works perk amount")
        );
    }

    private Map<String, KitDefinition> loadKits(ConfigurationSection section) {
        Map<String, KitDefinition> kits = new LinkedHashMap<>();
        if (section == null) {
            return kits;
        }
        for (String kitId : section.getKeys(false)) {
            ConfigurationSection kitSection = requireSection(section, kitId);
            List<KitItemDefinition> items = new ArrayList<>();
            int itemIndex = 0;
            for (Map<?, ?> rawItem : kitSection.getMapList("items")) {
                String itemPath = kitSection.getCurrentPath() + ".items[" + itemIndex + "]";
                Material material = rawItem.containsKey("material")
                        ? material(String.valueOf(rawItem.get("material")), itemPath + ".material")
                        : null;
                List<Material> randomMaterials = kitItemRandomMaterials(rawItem, itemPath);
                KitItemLootTable lootTable = kitItemLootTable(rawItem, itemPath);
                Set<Material> excludedMaterials = kitItemExcludedMaterials(rawItem, itemPath);
                int sources = (material == null ? 0 : 1)
                        + (randomMaterials.isEmpty() ? 0 : 1)
                        + (lootTable == null ? 0 : 1);
                if (sources == 0) {
                    throw new ConfigLoadException("Missing material, random-materials, or loot-table at " + itemPath);
                }
                if (sources > 1) {
                    throw new ConfigLoadException("Kit item can use only one of material, random-materials, or loot-table at " + itemPath);
                }
                if (lootTable == null && !excludedMaterials.isEmpty()) {
                    throw new ConfigLoadException("exclude-materials requires loot-table at " + itemPath);
                }
                if (lootTable != null && excludedMaterials.containsAll(lootTable.materials())) {
                    throw new ConfigLoadException("exclude-materials removes every loot-table entry at " + itemPath);
                }
                int amount = asPositiveInt(rawItem.get("amount"), itemPath + ".amount", 1);
                boolean protectedItem = asBoolean(rawItem.get("kit-bound"), false);
                String nameFormat = rawItem.containsKey("name") ? String.valueOf(rawItem.get("name")) : "";
                String randomGroup = rawItem.containsKey("random-group") ? normalize(String.valueOf(rawItem.get("random-group"))) : "";
                boolean randomNoRepeat = asBoolean(rawItem.get("random-no-repeat"), false);
                if (randomNoRepeat && randomMaterials.isEmpty()) {
                    throw new ConfigLoadException("random-no-repeat requires random-materials at " + itemPath);
                }
                items.add(new KitItemDefinition(
                        material,
                        randomMaterials,
                        lootTable,
                        excludedMaterials,
                        randomGroup,
                        randomNoRepeat,
                        amount,
                        protectedItem,
                        nameFormat,
                        kitItemEnchantments(rawItem, itemPath)
                ));
                itemIndex++;
            }
            kits.put(normalize(kitId), new KitDefinition(
                    normalize(kitId),
                    kitSection.getString("name", kitId),
                    positiveInt(kitSection, "level", 1),
                    Duration.ofHours(nonNegativeInt(kitSection, "cooldown-hours", 24)),
                    items
            ));
        }
        return kits;
    }

    private List<Material> kitItemRandomMaterials(Map<?, ?> rawItem, String itemPath) {
        Object rawMaterials = rawItem.get("random-materials");
        if (rawMaterials == null) {
            return List.of();
        }
        if (!(rawMaterials instanceof List<?> rawList)) {
            throw new ConfigLoadException("random-materials must be a list at " + itemPath);
        }
        List<Material> materials = new ArrayList<>();
        int index = 0;
        for (Object rawMaterial : rawList) {
            materials.add(material(String.valueOf(rawMaterial), itemPath + ".random-materials[" + index + "]"));
            index++;
        }
        if (materials.isEmpty()) {
            throw new ConfigLoadException("random-materials cannot be empty at " + itemPath);
        }
        return materials;
    }

    private KitItemLootTable kitItemLootTable(Map<?, ?> rawItem, String itemPath) {
        Object rawLootTable = rawItem.get("loot-table");
        if (rawLootTable == null) {
            return null;
        }
        String normalized = String.valueOf(rawLootTable)
                .trim()
                .toUpperCase(Locale.ROOT)
                .replace('-', '_')
                .replace("MINECRAFT:", "")
                .replace('/', '_');
        if (normalized.equals("GAMEPLAY_FISHING_TREASURE")) {
            normalized = "FISHING_TREASURE";
        }
        if (normalized.equals("ENCHANTED_BOOKS")) {
            normalized = "ENCHANTED_BOOK";
        }
        try {
            return KitItemLootTable.valueOf(normalized);
        } catch (IllegalArgumentException exception) {
            throw new ConfigLoadException("Invalid loot-table " + rawLootTable + " at " + itemPath);
        }
    }

    private Set<Material> kitItemExcludedMaterials(Map<?, ?> rawItem, String itemPath) {
        Object rawMaterials = rawItem.get("exclude-materials");
        if (rawMaterials == null) {
            return Set.of();
        }
        if (!(rawMaterials instanceof List<?> rawList)) {
            throw new ConfigLoadException("exclude-materials must be a list at " + itemPath);
        }
        Set<Material> materials = new LinkedHashSet<>();
        int index = 0;
        for (Object rawMaterial : rawList) {
            materials.add(material(String.valueOf(rawMaterial), itemPath + ".exclude-materials[" + index + "]"));
            index++;
        }
        return materials;
    }

    private Map<String, Integer> kitItemEnchantments(Map<?, ?> rawItem, String itemPath) {
        Map<String, Integer> enchantments = new LinkedHashMap<>();
        Object rawEnchantments = rawItem.get("enchantments");
        if (!(rawEnchantments instanceof Map<?, ?> rawMap)) {
            return enchantments;
        }
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            String enchantment = enchantment(String.valueOf(entry.getKey()), itemPath + ".enchantments");
            int level = asPositiveInt(entry.getValue(), itemPath + ".enchantments." + entry.getKey(), 1);
            enchantments.put(enchantment, level);
        }
        return enchantments;
    }

    private List<TaskDefinition> loadTasks(ConfigurationSection section) {
        List<TaskDefinition> tasks = new ArrayList<>();
        for (String taskId : section.getKeys(false)) {
            ConfigurationSection taskSection = requireSection(section, taskId);
            String path = taskSection.getCurrentPath();
            TaskType type;
            try {
                type = TaskType.valueOf(taskSection.getString("type", "").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                throw new ConfigLoadException("Invalid task type at " + path + ".type");
            }
            Set<Material> materials = materials(taskSection, "materials");
            Set<EntityType> entities = entities(taskSection, "entities");
            Set<String> biomes = biomes(taskSection, "biomes");
            Set<String> enchantments = enchantments(taskSection, "enchantments");
            Set<PotionType> potions = potions(taskSection, "potions");
            if (!potions.isEmpty()) {
                if (!supportsPotionFilters(type)) {
                    throw new ConfigLoadException("Potion filters require DELIVER_ITEM, BREW_POTION, or CONSUME_ITEM at " + path);
                }
                if (materials.stream().noneMatch(GuildConfigLoader::isPotionMaterial)) {
                    throw new ConfigLoadException("Potion filters require a potion item material at " + path + ".materials");
                }
            }
            tasks.add(new TaskDefinition(
                    normalize(taskId),
                    type,
                    taskSection.getString("description", taskId),
                    positiveInt(taskSection, "min-level", 1),
                    positiveInt(taskSection, "goal", 1),
                    nonNegativeInt(taskSection, "xp", 0),
                    materials,
                    entities,
                    biomes,
                    enchantments,
                    potions
            ));
        }
        if (tasks.isEmpty()) {
            throw new ConfigLoadException(section.getCurrentPath() + " must define at least one task");
        }
        return tasks;
    }

    private boolean supportsPotionFilters(TaskType type) {
        return type == TaskType.DELIVER_ITEM
                || type == TaskType.BREW_POTION
                || type == TaskType.CONSUME_ITEM;
    }

    private List<TaskDefinition> addGeneratedShopDeliveryTasks(
            List<TaskDefinition> configuredTasks,
            Map<Material, Double> stackValues,
            Map<PotionType, Double> potionValues,
            int silkTouchDeliveryMinLevel,
            Set<Material> silkTouchDeliveryMaterials
    ) {
        Set<Material> deliveredMaterials = new LinkedHashSet<>();
        Set<String> taskIds = new LinkedHashSet<>();
        for (TaskDefinition task : configuredTasks) {
            taskIds.add(task.id());
            if (task.type() == TaskType.DELIVER_ITEM) {
                deliveredMaterials.addAll(task.materials());
            }
        }

        List<TaskDefinition> tasks = new ArrayList<>(configuredTasks);
        Set<Material> potionMaterials = new LinkedHashSet<>(stackValues.keySet().stream()
                .filter(GuildConfigLoader::isPotionMaterial)
                .toList());
        if (!potionValues.isEmpty()) {
            if (potionMaterials.isEmpty()) {
                potionMaterials.add(Material.POTION);
            }
            for (Map.Entry<PotionType, Double> entry : potionValues.entrySet()) {
                PotionType potion = entry.getKey();
                String taskId = generatedPotionDeliveryTaskId(potion, taskIds);
                taskIds.add(taskId);
                int level = generatedPotionDeliveryLevel(entry.getValue());
                int goal = generatedPotionDeliveryGoal(entry.getValue());
                tasks.add(new TaskDefinition(
                        taskId,
                        TaskType.DELIVER_ITEM,
                        "Deliver " + goal + " " + prettyPotion(potion) + " potions",
                        level,
                        goal,
                        generatedShopDeliveryXp(level),
                        Set.copyOf(potionMaterials),
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        Set.of(potion)
                ));
            }
            deliveredMaterials.addAll(potionMaterials);
        }
        for (Map.Entry<Material, Double> entry : stackValues.entrySet()) {
            Material material = entry.getKey();
            if (deliveredMaterials.contains(material)) {
                continue;
            }
            String taskId = generatedShopDeliveryTaskId(material, taskIds);
            taskIds.add(taskId);
            int level = generatedShopDeliveryLevel(entry.getValue(), material, silkTouchDeliveryMinLevel, silkTouchDeliveryMaterials);
            int goal = generatedShopDeliveryGoal(entry.getValue(), material);
            tasks.add(new TaskDefinition(
                    taskId,
                    TaskType.DELIVER_ITEM,
                    "Deliver " + goal + " " + prettyMaterial(material),
                    level,
                    goal,
                    generatedShopDeliveryXp(level),
                    Set.of(material),
                    Set.of(),
                    Set.of(),
                    Set.of(),
                    Set.of()
            ));
        }
        return tasks;
    }

    private Set<Material> loadSilkTouchDeliveryMaterials(FileConfiguration config) {
        String path = "settings.silk-touch-delivery-materials";
        if (!config.contains(path)) {
            return DEFAULT_SILK_TOUCH_DELIVERY_MATERIALS;
        }
        Set<Material> materials = new LinkedHashSet<>();
        int index = 0;
        for (String name : config.getStringList(path)) {
            materials.add(material(name, path + "[" + index + "]"));
            index++;
        }
        return Set.copyOf(materials);
    }

    private String generatedPotionDeliveryTaskId(PotionType potion, Set<String> existingIds) {
        String base = "stock_" + potion.name().toLowerCase(Locale.ROOT) + "_potion";
        if (!existingIds.contains(base)) {
            return base;
        }
        int suffix = 2;
        while (existingIds.contains(base + "_" + suffix)) {
            suffix++;
        }
        return base + "_" + suffix;
    }

    private String generatedShopDeliveryTaskId(Material material, Set<String> existingIds) {
        String base = "stock_" + material.name().toLowerCase(Locale.ROOT);
        if (!existingIds.contains(base)) {
            return base;
        }
        int suffix = 2;
        while (existingIds.contains(base + "_" + suffix)) {
            suffix++;
        }
        return base + "_" + suffix;
    }

    private int generatedShopDeliveryLevel(double stackPrice) {
        if (stackPrice >= 256D) {
            return 5;
        }
        if (stackPrice >= 64D) {
            return 4;
        }
        if (stackPrice >= 16D) {
            return 3;
        }
        if (stackPrice >= 4D) {
            return 2;
        }
        return 1;
    }

    private int generatedShopDeliveryLevel(
            double stackPrice,
            Material material,
            int silkTouchDeliveryMinLevel,
            Set<Material> silkTouchDeliveryMaterials
    ) {
        int priceLevel = generatedShopDeliveryLevel(stackPrice);
        if (!silkTouchDeliveryMaterials.contains(material)) {
            return priceLevel;
        }
        return Math.max(priceLevel, silkTouchDeliveryMinLevel);
    }

    private int generatedPotionDeliveryLevel(double potionPrice) {
        if (potionPrice >= 8D) {
            return 5;
        }
        if (potionPrice >= 6D) {
            return 4;
        }
        if (potionPrice >= 4D) {
            return 3;
        }
        if (potionPrice >= 3D) {
            return 2;
        }
        return 1;
    }

    private int generatedPotionDeliveryGoal(double potionPrice) {
        return potionPrice >= 8D ? 2 : 3;
    }

    private int generatedShopDeliveryGoal(double stackPrice) {
        if (stackPrice >= 1024D) {
            return 1;
        }
        if (stackPrice >= 128D) {
            return 2;
        }
        if (stackPrice >= 32D) {
            return 4;
        }
        if (stackPrice >= 8D) {
            return 8;
        }
        if (stackPrice >= 2D) {
            return 16;
        }
        return 32;
    }

    private int generatedShopDeliveryGoal(double stackPrice, Material material) {
        int goal = generatedShopDeliveryGoal(stackPrice);
        return isGeneratedDeliveryNonStackable(material) ? Math.min(goal, 5) : goal;
    }

    private boolean isGeneratedDeliveryNonStackable(Material material) {
        String name = material.name();
        if (name.endsWith("_SWORD")
                || name.endsWith("_PICKAXE")
                || name.endsWith("_AXE")
                || name.endsWith("_SHOVEL")
                || name.endsWith("_HOE")
                || name.endsWith("_HELMET")
                || name.endsWith("_CHESTPLATE")
                || name.endsWith("_LEGGINGS")
                || name.endsWith("_BOOTS")
                || name.endsWith("_HORSE_ARMOR")
                || name.endsWith("_NAUTILUS_ARMOR")
                || name.endsWith("_MINECART")
                || name.endsWith("_BUCKET")
                || name.endsWith("_BOAT")
                || name.endsWith("_CHEST_BOAT")
                || name.endsWith("_BUNDLE")
                || name.endsWith("_BED")
                || name.endsWith("_SPEAR")) {
            return true;
        }
        return switch (material) {
            case BOW,
                 BRUSH,
                 BUNDLE,
                 CAKE,
                 CROSSBOW,
                 ELYTRA,
                 FISHING_ROD,
                 FLINT_AND_STEEL,
                 MACE,
                 MINECART,
                 SADDLE,
                 SHEARS,
                 SHIELD,
                 TRIDENT,
                 WRITABLE_BOOK,
                 WRITTEN_BOOK -> true;
            default -> false;
        };
    }

    private int generatedShopDeliveryXp(int level) {
        return switch (level) {
            case 1 -> 40;
            case 2 -> 55;
            case 3 -> 70;
            case 4 -> 85;
            default -> 105;
        };
    }

    private String prettyPotion(PotionType potion) {
        return potion.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private List<BuffDefinition> loadBuffs(ConfigurationSection section) {
        List<BuffDefinition> buffs = new ArrayList<>();
        for (Map<?, ?> rawBuff : section.getMapList("buffs")) {
            int level = asPositiveInt(rawBuff.get("level"), section.getCurrentPath() + ".buffs.level", 1);
            Object rawType = rawBuff.containsKey("type") ? rawBuff.get("type") : "potion";
            String typeName = String.valueOf(rawType).toUpperCase(Locale.ROOT);
            BuffType type;
            try {
                type = BuffType.valueOf(typeName);
            } catch (IllegalArgumentException ex) {
                throw new ConfigLoadException("Invalid buff type " + typeName + " in " + section.getCurrentPath());
            }

            if (type == BuffType.POTION) {
                String effect = String.valueOf(rawBuff.get("effect"));
                buffs.add(new BuffDefinition(
                        level,
                        type,
                        normalize(effect),
                        asNonNegativeInt(rawBuff.get("amplifier"), section.getCurrentPath() + ".buffs.amplifier", 0),
                        0D,
                        Duration.ofSeconds(asPositiveInt(rawBuff.get("duration-seconds"), section.getCurrentPath() + ".buffs.duration-seconds", 300)),
                        asPositiveInt(rawBuff.get("uses-per-day"), section.getCurrentPath() + ".buffs.uses-per-day", 3)
                ));
            } else {
                String event = String.valueOf(rawBuff.get("event"));
                double value = asDouble(rawBuff.get("value"), 0D);
                buffs.add(new BuffDefinition(level, type, normalize(event), 0, value, Duration.ZERO, 0));
            }
        }
        return buffs;
    }

    private Set<Material> materials(ConfigurationSection section, String key) {
        Set<Material> materials = new LinkedHashSet<>();
        for (String name : section.getStringList(key)) {
            materials.add(material(name, section.getCurrentPath() + "." + key));
        }
        return materials;
    }

    private Set<EntityType> entities(ConfigurationSection section, String key) {
        Set<EntityType> entities = new LinkedHashSet<>();
        for (String name : section.getStringList(key)) {
            try {
                entities.add(EntityType.valueOf(name.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ex) {
                throw new ConfigLoadException("Invalid entity type " + name + " at " + section.getCurrentPath() + "." + key);
            }
        }
        return entities;
    }

    private Set<String> biomes(ConfigurationSection section, String key) {
        Set<String> biomes = new LinkedHashSet<>();
        for (String name : section.getStringList(key)) {
            String biome = name.toUpperCase(Locale.ROOT).replace('-', '_').replace("MINECRAFT:", "");
            if (!VALID_BIOMES.contains(biome)) {
                throw new ConfigLoadException("Invalid biome " + name + " at " + section.getCurrentPath() + "." + key);
            }
            biomes.add(biome);
        }
        return biomes;
    }

    private Set<String> enchantments(ConfigurationSection section, String key) {
        Set<String> enchantments = new LinkedHashSet<>();
        for (String name : section.getStringList(key)) {
            enchantments.add(enchantment(name, section.getCurrentPath() + "." + key));
        }
        return enchantments;
    }

    private Set<PotionType> potions(ConfigurationSection section, String key) {
        Set<PotionType> potions = new LinkedHashSet<>();
        int index = 0;
        for (String name : section.getStringList(key)) {
            potions.add(potion(name, section.getCurrentPath() + "." + key + "[" + index + "]"));
            index++;
        }
        return potions;
    }

    private PotionType potion(String name, String path) {
        if (name == null || name.isBlank()) {
            throw new ConfigLoadException("Missing potion type at " + path);
        }
        String normalized = name.toUpperCase(Locale.ROOT).replace('-', '_').replace("MINECRAFT:", "");
        try {
            PotionType potion = PotionType.valueOf(normalized);
            if (potion == PotionType.WATER || potion == PotionType.AWKWARD
                    || potion == PotionType.MUNDANE || potion == PotionType.THICK) {
                throw new ConfigLoadException("Potion type " + name + " is not a finished potion at " + path);
            }
            return potion;
        } catch (IllegalArgumentException ex) {
            throw new ConfigLoadException("Invalid potion type " + name + " at " + path);
        }
    }

    private String enchantment(String name, String path) {
        if (name == null || name.isBlank()) {
            throw new ConfigLoadException("Missing enchantment at " + path);
        }
        String enchantment = name.toUpperCase(Locale.ROOT).replace('-', '_').replace("MINECRAFT:", "");
        if (!VALID_ENCHANTMENTS.contains(enchantment)) {
            throw new ConfigLoadException("Invalid enchantment " + name + " at " + path);
        }
        return enchantment;
    }

    private Material material(String name, String path) {
        if (name == null || name.isBlank()) {
            throw new ConfigLoadException("Missing material at " + path);
        }
        Material material = Material.matchMaterial(name);
        if (material == null) {
            throw new ConfigLoadException("Invalid material " + name + " at " + path);
        }
        return material;
    }

    private static boolean isPotionMaterial(Material material) {
        return material == Material.POTION
                || material == Material.SPLASH_POTION
                || material == Material.LINGERING_POTION;
    }

    private ConfigurationSection requireSection(ConfigurationSection parent, String path) {
        ConfigurationSection section = parent.getConfigurationSection(path);
        if (section == null) {
            throw new ConfigLoadException("Missing config section: " + parent.getCurrentPath() + "." + path);
        }
        return section;
    }

    private String requiredString(ConfigurationSection section, String path, String label) {
        String value = section.getString(path);
        if (value == null || value.isBlank()) {
            throw new ConfigLoadException("Missing " + label + " at " + section.getCurrentPath() + "." + path);
        }
        return value.trim();
    }

    private int strictPositiveInt(ConfigurationSection section, String path, int fallback, String label) {
        Object rawValue = section.get(path);
        if (rawValue == null) {
            return Math.max(1, fallback);
        }
        int value;
        if (rawValue instanceof Number number) {
            value = number.intValue();
        } else {
            try {
                value = Integer.parseInt(String.valueOf(rawValue));
            } catch (NumberFormatException ex) {
                throw new ConfigLoadException("Invalid integer at " + section.getCurrentPath() + "." + path);
            }
        }
        if (value <= 0) {
            throw new ConfigLoadException(label + " must be positive at " + section.getCurrentPath() + "." + path);
        }
        return value;
    }

    private double strictPositiveDouble(ConfigurationSection section, String path, double fallback, String label) {
        Object rawValue = section.get(path);
        if (rawValue == null) {
            return Math.max(0.01D, fallback);
        }
        double value;
        if (rawValue instanceof Number number) {
            value = number.doubleValue();
        } else {
            try {
                value = Double.parseDouble(String.valueOf(rawValue));
            } catch (NumberFormatException ex) {
                throw new ConfigLoadException("Invalid decimal at " + section.getCurrentPath() + "." + path);
            }
        }
        if (value <= 0D) {
            throw new ConfigLoadException(label + " must be positive at " + section.getCurrentPath() + "." + path);
        }
        return value;
    }

    private int positiveInt(ConfigurationSection section, String path, int fallback) {
        return Math.max(1, section.getInt(path, fallback));
    }

    private int nonNegativeInt(ConfigurationSection section, String path, int fallback) {
        return Math.max(0, section.getInt(path, fallback));
    }

    private double positiveDouble(ConfigurationSection section, String path, double fallback) {
        return Math.max(0.01D, section.getDouble(path, fallback));
    }

    private int asPositiveInt(Object value, String path, int fallback) {
        return Math.max(1, asNonNegativeInt(value, path, fallback));
    }

    private int asNonNegativeInt(Object value, String path, int fallback) {
        if (value == null) {
            return Math.max(0, fallback);
        }
        if (value instanceof Number number) {
            return Math.max(0, number.intValue());
        }
        try {
            return Math.max(0, Integer.parseInt(String.valueOf(value)));
        } catch (NumberFormatException ex) {
            throw new ConfigLoadException("Invalid integer at " + path);
        }
    }

    private double asDouble(Object value, double fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private boolean asBoolean(Object value, boolean fallback) {
        return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }

    private String normalize(String value) {
        return value.toLowerCase(Locale.ROOT).replace('-', '_');
    }
}
