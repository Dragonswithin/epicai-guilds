package ai.epic.guilds.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.BuffType;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildWorkPerkType;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.economy.ShopPricing;
import ai.epic.guilds.economy.TestEconomy;
import ai.epic.guilds.domain.KitItemLootTable;
import ai.epic.guilds.domain.LeaderEquipmentDefinition;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.Test;

/**
 * Tests {@link GuildConfigLoader} against the bundled
 * {@code src/main/resources/config.yml}: the default roster's balance and
 * coverage (Assignments, shops, Kits, Boosts, Passive Perks, Guild Works and
 * their bundled schematics), and rejection of invalid materials, biomes,
 * enchantments, loot tables, Guild Works and leader presentation with
 * {@link ConfigLoadException}. Runs without a server; each invalid case edits
 * one setting of a freshly loaded copy. Values come from a snapshot of
 * EpicAI-Core's seed catalog ({@code TestEconomy}), and generated work follows
 * the values Core gives at load.
 */
class GuildConfigLoaderTest {
    private static final String VALID_CUSTOM_SKIN_VALUE =
            "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvYWJjIn19fQ==";
    private static final Set<String> RARE_LOOT_SHOP_TASK_EXCLUSION_NAMES = Set.of(
            "ANGLER_POTTERY_SHERD",
            "ARCHER_POTTERY_SHERD",
            "ARMS_UP_POTTERY_SHERD",
            "BLADE_POTTERY_SHERD",
            "BOLT_ARMOR_TRIM_SMITHING_TEMPLATE",
            "BORDURE_INDENTED_BANNER_PATTERN",
            "BREWER_POTTERY_SHERD",
            "BURN_POTTERY_SHERD",
            "COAST_ARMOR_TRIM_SMITHING_TEMPLATE",
            "COPPER_HORSE_ARMOR",
            "COPPER_NAUTILUS_ARMOR",
            "CREEPER_BANNER_PATTERN",
            "DANGER_POTTERY_SHERD",
            "DIAMOND_HORSE_ARMOR",
            "DIAMOND_NAUTILUS_ARMOR",
            "DISC_FRAGMENT_5",
            "DUNE_ARMOR_TRIM_SMITHING_TEMPLATE",
            "ECHO_SHARD",
            "ELYTRA",
            "ENCHANTED_GOLDEN_APPLE",
            "EXPLORER_POTTERY_SHERD",
            "EYE_ARMOR_TRIM_SMITHING_TEMPLATE",
            "FIELD_MASONED_BANNER_PATTERN",
            "FLOWER_BANNER_PATTERN",
            "FLOW_ARMOR_TRIM_SMITHING_TEMPLATE",
            "FLOW_BANNER_PATTERN",
            "FLOW_POTTERY_SHERD",
            "FRIEND_POTTERY_SHERD",
            "GLOBE_BANNER_PATTERN",
            "GOLDEN_HORSE_ARMOR",
            "GOLDEN_NAUTILUS_ARMOR",
            "GUSTER_BANNER_PATTERN",
            "GUSTER_POTTERY_SHERD",
            "HEARTBREAK_POTTERY_SHERD",
            "HEART_OF_THE_SEA",
            "HEART_POTTERY_SHERD",
            "HEAVY_CORE",
            "HOST_ARMOR_TRIM_SMITHING_TEMPLATE",
            "HOWL_POTTERY_SHERD",
            "IRON_HORSE_ARMOR",
            "IRON_NAUTILUS_ARMOR",
            "MACE",
            "MINER_POTTERY_SHERD",
            "MOJANG_BANNER_PATTERN",
            "MOURNER_POTTERY_SHERD",
            "MUSIC_DISC_11",
            "MUSIC_DISC_13",
            "MUSIC_DISC_5",
            "MUSIC_DISC_BLOCKS",
            "MUSIC_DISC_CAT",
            "MUSIC_DISC_CHIRP",
            "MUSIC_DISC_CREATOR",
            "MUSIC_DISC_CREATOR_MUSIC_BOX",
            "MUSIC_DISC_FAR",
            "MUSIC_DISC_LAVA_CHICKEN",
            "MUSIC_DISC_MALL",
            "MUSIC_DISC_MELLOHI",
            "MUSIC_DISC_OTHERSIDE",
            "MUSIC_DISC_PIGSTEP",
            "MUSIC_DISC_PRECIPICE",
            "MUSIC_DISC_RELIC",
            "MUSIC_DISC_STAL",
            "MUSIC_DISC_STRAD",
            "MUSIC_DISC_TEARS",
            "MUSIC_DISC_WAIT",
            "MUSIC_DISC_WARD",
            "NETHERITE_HORSE_ARMOR",
            "NETHERITE_NAUTILUS_ARMOR",
            "NETHERITE_UPGRADE_SMITHING_TEMPLATE",
            "OMINOUS_TRIAL_KEY",
            "PIGLIN_BANNER_PATTERN",
            "PLENTY_POTTERY_SHERD",
            "PRIZE_POTTERY_SHERD",
            "RAISER_ARMOR_TRIM_SMITHING_TEMPLATE",
            "RECOVERY_COMPASS",
            "RIB_ARMOR_TRIM_SMITHING_TEMPLATE",
            "SCRAPE_POTTERY_SHERD",
            "SENTRY_ARMOR_TRIM_SMITHING_TEMPLATE",
            "SHAPER_ARMOR_TRIM_SMITHING_TEMPLATE",
            "SHEAF_POTTERY_SHERD",
            "SHELTER_POTTERY_SHERD",
            "SILENCE_ARMOR_TRIM_SMITHING_TEMPLATE",
            "SKULL_BANNER_PATTERN",
            "SKULL_POTTERY_SHERD",
            "SNORT_POTTERY_SHERD",
            "SNOUT_ARMOR_TRIM_SMITHING_TEMPLATE",
            "SPIRE_ARMOR_TRIM_SMITHING_TEMPLATE",
            "TIDE_ARMOR_TRIM_SMITHING_TEMPLATE",
            "TRIAL_KEY",
            "VEX_ARMOR_TRIM_SMITHING_TEMPLATE",
            "WARD_ARMOR_TRIM_SMITHING_TEMPLATE",
            "WAYFINDER_ARMOR_TRIM_SMITHING_TEMPLATE",
            "WILD_ARMOR_TRIM_SMITHING_TEMPLATE"
    );

    @Test
    void loadsDefaultGuildRoster() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        assertThat(catalog.guilds()).containsKeys(
                "miner",
                "farmer",
                "angler",
                "builder",
                "forester",
                "beastmaster",
                "engineer",
                "chef",
                "librarian",
                "alchemist",
                "adventurer"
        );
        assertThat(catalog.guilds()).doesNotContainKeys("fisher", "lumberjack", "supplier");
        assertThat(catalog.assignmentCount()).isEqualTo(4);
        assertThat(catalog.assignmentCompletionBonusXp()).containsExactly(2, 3, 5, 8);
        assertThat(catalog.assignmentStreakMaxDays()).isEqualTo(5);
        assertThat(catalog.assignmentStreakBonusPercentPerDay()).isEqualTo(0.5D);
        assertThat(catalog.taskScoreboardEnabled()).isTrue();
        assertThat(catalog.taskScoreboardDefaultEnabled()).isTrue();
        assertThat(catalog.taskScoreboardRefresh()).isEqualTo(java.time.Duration.ofSeconds(5));
        assertThat(catalog.guild("miner").orElseThrow().levelThresholds())
                .containsEntry(1, 0)
                .containsEntry(2, 1100)
                .containsEntry(3, 6800)
                .containsEntry(4, 25000)
                .containsEntry(5, 97000);
        assertThat(catalog.shopCurrency()).isEqualTo(org.bukkit.Material.DIAMOND);
        assertThat(catalog.guild("forester")).isPresent();
        assertThat(catalog.guild("miner").orElseThrow()).satisfies(guild -> {
            assertThat(guild.name()).isEqualTo("Mining");
            assertThat(guild.memberTitle()).isEqualTo("Miner");
        });
        assertThat(catalog.guild("farmer").orElseThrow()).satisfies(guild -> {
            assertThat(guild.name()).isEqualTo("Farming");
            assertThat(guild.memberTitle()).isEqualTo("Farmer");
        });
        assertThat(catalog.guild("beastmaster").orElseThrow()).satisfies(guild -> {
            assertThat(guild.name()).isEqualTo("Beastmasters");
            assertThat(guild.memberTitle()).isEqualTo("Beastmaster");
        });
        assertThat(catalog.guild("librarian").orElseThrow()).satisfies(guild -> {
            assertThat(guild.name()).isEqualTo("Library");
            assertThat(guild.memberTitle()).isEqualTo("Librarian");
        });
        assertThat(catalog.allGuilds())
                .extracting(guild -> guild.memberTitle())
                .containsExactlyInAnyOrder(
                        "Miner",
                        "Farmer",
                        "Angler",
                        "Builder",
                        "Forester",
                        "Beastmaster",
                        "Engineer",
                        "Chef",
                        "Librarian",
                        "Alchemist",
                        "Adventurer"
                );
        assertThat(catalog.allGuilds())
                .allSatisfy(guild -> {
                    assertThat(guild.leader().profileName()).isNotIn("Alex", "Steve");
                    assertThat(guild.leader().skinTexture()).isNotNull();
                    assertThat(guild.leader().skinTexture().asString()).startsWith("minecraft:entity/player/");
                    assertThat(guild.leader().equipment()).hasSizeGreaterThanOrEqualTo(3);
                });
        assertThat(catalog.allGuilds())
                .extracting(guild -> guild.leader().profileName())
                .doesNotHaveDuplicates();
    }

    @Test
    void memberTitleFallsBackToNameForLegacyGuildConfigs() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.miner.member-title", null);

        GuildCatalog catalog = new GuildConfigLoader().load(config, TestEconomy.seed());

        assertThat(catalog.guild("miner").orElseThrow()).satisfies(guild -> {
            assertThat(guild.name()).isEqualTo("Mining");
            assertThat(guild.memberTitle()).isEqualTo("Mining");
        });
    }

    @Test
    void allStarterGuildsHaveTasksAndKitsForEveryLevel() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        catalog.allGuilds().forEach(guild -> {
            assertThat(guild.works())
                    .as(guild.id() + " finite Guild Works list")
                    .hasSize(4)
                    .allSatisfy(work -> {
                        assertThat(work.schematicPath()).endsWith(".schem");
                        assertThat(work.requirements()).isNotEmpty();
                        assertThat(work.placementRadius()).isPositive();
                        assertThat(work.maxBlocks()).isPositive();
                        assertThat(work.perk()).as(guild.id() + "." + work.id() + " area perk").isNotNull();
                    });
            assertThat(guild.works())
                    .as(guild.id() + " Guild Works ids")
                    .extracting(work -> work.id())
                    .doesNotHaveDuplicates();
            assertThat(guild.joinRequirements())
                    .as(guild.id() + " join cost")
                    .singleElement()
                    .satisfies(requirement -> {
                        Set<Material> levelOneDeliveryMaterials = guild.tasks().stream()
                                .filter(task -> task.type() == TaskType.DELIVER_ITEM)
                                .filter(task -> task.minLevel() == 1)
                                .flatMap(task -> task.materials().stream())
                                .collect(Collectors.toSet());
                        assertThat(requirement.amount()).isEqualTo(320);
                        assertThat(requirement.materials())
                                .hasSizeBetween(1, 12)
                                .doesNotContain(
                                        catalog.shopCurrency(),
                                        Material.POTION,
                                        Material.SPLASH_POTION,
                                        Material.LINGERING_POTION
                                );
                        assertThat(stackValues(guild).keySet())
                                .as(guild.id() + " generated join cost should use shop stock")
                                .containsAll(requirement.materials());
                        assertThat(levelOneDeliveryMaterials)
                                .as(guild.id() + " generated join cost should use Level I delivery stock")
                                .containsAll(requirement.materials());
                    });
            assertThat(guild.tasks())
                    .as(guild.id() + " task level coverage")
                    .extracting(task -> task.minLevel())
                    .contains(1, 2, 3, 4, 5);
            assertThat(guild.kits().values())
                    .as(guild.id() + " kit level coverage")
                    .extracting(kit -> kit.requiredLevel())
                    .contains(1, 2, 3, 4, 5);
        });
        assertThat(catalog.guild("miner").orElseThrow().joinRequirements().getFirst().materials())
                .contains(org.bukkit.Material.COBBLESTONE)
                .doesNotContain(org.bukkit.Material.DIAMOND, org.bukkit.Material.DIAMOND_BLOCK);
        assertThat(stackValues(catalog.guild("miner").orElseThrow()))
                .containsEntry(org.bukkit.Material.COBBLESTONE, 1D)
                .containsEntry(org.bukkit.Material.RAW_COPPER, 1D)
                .containsEntry(org.bukkit.Material.REDSTONE, 1D)
                .containsEntry(org.bukkit.Material.LAPIS_LAZULI, 1D)
                .containsEntry(org.bukkit.Material.DIAMOND_ORE, 32D)
                .containsEntry(org.bukkit.Material.NETHERITE_SCRAP, 320D)
                .containsEntry(org.bukkit.Material.NETHERITE_INGOT, 1152D)
                .containsEntry(org.bukkit.Material.NETHERITE_BLOCK, 10368D);
        assertThat(stackValues(catalog.guild("alchemist").orElseThrow()))
                .containsEntry(Material.POTION, 1D)
                .containsEntry(Material.SPLASH_POTION, 2D)
                .containsEntry(Material.LINGERING_POTION, 8D);
        assertThat(potionValues(catalog.guild("alchemist").orElseThrow()))
                .containsEntry(PotionType.SWIFTNESS, 1D)
                .containsEntry(PotionType.REGENERATION, 6D)
                .containsEntry(PotionType.TURTLE_MASTER, 8D);
        assertThat(catalog.guild("miner").orElseThrow().kit("master").orElseThrow().items().getFirst())
                .satisfies(item -> {
                    assertThat(item.material()).isEqualTo(org.bukkit.Material.GOLDEN_PICKAXE);
                    assertThat(item.protectedItem()).isTrue();
                    assertThat(item.nameFormat()).contains("%player%");
                    assertThat(item.enchantments())
                            .containsEntry("EFFICIENCY", 7)
                            .containsEntry("UNBREAKING", 5)
                            .containsEntry("FORTUNE", 3);
                });
        assertThat(catalog.guild("miner").orElseThrow().buffs())
                .filteredOn(buff -> buff.key().equals("haste") && buff.level() == 4)
                .singleElement()
                .satisfies(buff -> {
                    assertThat(buff.duration()).isEqualTo(java.time.Duration.ofSeconds(300));
                    assertThat(buff.usesPerDay()).isEqualTo(3);
                });
        assertThat(catalog.guild("forester").orElseThrow().buffs())
                .filteredOn(buff -> buff.key().equals("timber_harvest") && buff.level() == 3)
                .singleElement()
                .satisfies(buff -> {
                    assertThat(buff.level()).isEqualTo(3);
                    assertThat(buff.value()).isEqualTo(64D);
                });
        assertThat(catalog.guild("farmer").orElseThrow().kit("apprentice").orElseThrow().items())
                .extracting(item -> item.material())
                .contains(org.bukkit.Material.BONE_MEAL);
        assertThat(catalog.guild("beastmaster").orElseThrow().kit("apprentice").orElseThrow().items())
                .anySatisfy(item -> assertThat(item.randomMaterials())
                        .containsExactly(
                                org.bukkit.Material.COW_SPAWN_EGG,
                                org.bukkit.Material.SHEEP_SPAWN_EGG,
                                org.bukkit.Material.PIG_SPAWN_EGG,
                                org.bukkit.Material.CHICKEN_SPAWN_EGG
                        ));
        assertThat(stackValues(catalog.guild("beastmaster").orElseThrow()))
                .containsEntry(Material.RABBIT_HIDE, 1D)
                .containsEntry(Material.RABBIT_FOOT, 4D);
        assertThat(catalog.guild("engineer").orElseThrow().kit("apprentice").orElseThrow().items())
                .extracting(item -> item.material())
                .contains(org.bukkit.Material.REDSTONE_BLOCK);
        assertThat(catalog.guild("angler").orElseThrow().buffs())
                .filteredOn(buff -> buff.type() == BuffType.POTION && buff.level() == 2)
                .singleElement()
                .satisfies(buff -> assertThat(buff.key()).isEqualTo("luck"));
        assertThat(catalog.guild("angler").orElseThrow().buffs())
                .filteredOn(buff -> buff.type() == BuffType.POTION && buff.level() == 4)
                .singleElement()
                .satisfies(buff -> {
                    assertThat(buff.key()).isEqualTo("breath_of_the_nautilus");
                    assertThat(buff.duration()).isEqualTo(java.time.Duration.ofSeconds(300));
                    assertThat(buff.usesPerDay()).isEqualTo(3);
                });
        assertFishingTreasureKit(catalog, "apprentice", 1);
        assertFishingTreasureKit(catalog, "journeyman", 2);
        assertFishingTreasureKit(catalog, "expert", 3);
        assertFishingTreasureKit(catalog, "master", 4);
        assertThat(catalog.guild("angler").orElseThrow().kit("apprentice").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials())
                            .contains(
                                    Material.COD_SPAWN_EGG,
                                    Material.SALMON_SPAWN_EGG,
                                    Material.PUFFERFISH_SPAWN_EGG,
                                    Material.TROPICAL_FISH_SPAWN_EGG,
                                    Material.TURTLE_SPAWN_EGG,
                                    Material.NAUTILUS_SPAWN_EGG
                            );
                });
        assertThat(catalog.guild("farmer").orElseThrow().kit("apprentice").orElseThrow().items())
                .filteredOn(item -> item.randomNoRepeat())
                .hasSize(2)
                .allSatisfy(item -> assertThat(item.randomGroup()).isEqualTo("farmer_field"));
        assertThat(catalog.guild("librarian").orElseThrow().kit("apprentice").orElseThrow().items())
                .anySatisfy(item -> assertThat(item.randomMaterials())
                        .containsExactly(Material.BOOKSHELF, Material.CHISELED_BOOKSHELF))
                .anySatisfy(item -> {
                    assertThat(item.lootTable()).isEqualTo(KitItemLootTable.ENCHANTED_BOOK);
                    assertThat(item.amount()).isEqualTo(1);
                    assertThat(item.lootTable().materials()).containsExactly(Material.ENCHANTED_BOOK);
                });
        assertThat(catalog.guild("librarian").orElseThrow().buffs())
                .filteredOn(buff -> buff.type() == BuffType.POTION && buff.level() == 2)
                .singleElement()
                .satisfies(buff -> assertThat(buff.key()).isEqualTo("slow_falling"));
        assertThat(catalog.guild("chef").orElseThrow().tasks())
                .anySatisfy(task -> {
                    assertThat(task.id()).isEqualTo("butcher_livestock");
                    assertThat(task.type()).isEqualTo(TaskType.KILL_MOB);
                    assertThat(task.minLevel()).isEqualTo(1);
                    assertThat(task.entities())
                            .containsExactlyInAnyOrder(
                                    org.bukkit.entity.EntityType.COW,
                                    org.bukkit.entity.EntityType.PIG,
                                    org.bukkit.entity.EntityType.SHEEP,
                                    org.bukkit.entity.EntityType.CHICKEN,
                                    org.bukkit.entity.EntityType.RABBIT
                            );
                });
        assertThat(catalog.guild("adventurer").orElseThrow().buffs())
                .filteredOn(buff -> buff.type() == BuffType.POTION && buff.level() == 4)
                .singleElement()
                .satisfies(buff -> {
                    assertThat(buff.key()).isEqualTo("resistance");
                    assertThat(buff.duration()).isEqualTo(java.time.Duration.ofSeconds(300));
                    assertThat(buff.usesPerDay()).isEqualTo(3);
                });
        assertThat(catalog.guild("adventurer").orElseThrow().tasks())
                .filteredOn(task -> task.type() == TaskType.VISIT_UNINHABITED_CHUNK)
                .extracting(task -> task.minLevel() + ":" + task.goal() + ":" + task.xp())
                .containsExactly(
                        "1:3:35",
                        "2:5:55",
                        "3:8:70",
                        "4:12:85",
                        "5:16:105"
                );
        assertAdventurerTrialChamberRewards(catalog);
        assertBuilderEngineerLateKitRewards(catalog);
    }

    @Test
    void configuredGuildWorksHaveBundledSchematicResources() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());
        Path resourceRoot = Path.of("src/main/resources");

        catalog.allGuilds().forEach(guild -> guild.works().forEach(work -> {
            Path schematicFile = resourceRoot.resolve(work.schematicPath());
            assertThat(schematicFile)
                    .as(guild.id() + "." + work.id() + " bundled schematic")
                    .isRegularFile();
            try {
                assertThat(Files.size(schematicFile))
                        .as(guild.id() + "." + work.id() + " bundled schematic size")
                        .isPositive();
            } catch (IOException ex) {
                throw new AssertionError("Could not inspect " + schematicFile, ex);
            }
        }));
    }

    @Test
    void defaultGuildsHaveDeepNonDeliveryAssignmentPools() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        catalog.allGuilds().forEach(guild -> {
            for (int level = 1; level <= 5; level++) {
                int guildLevel = level;
                long nonDeliveryTasks = guild.tasks().stream()
                        .filter(task -> task.minLevel() == guildLevel)
                        .filter(task -> task.type() != TaskType.DELIVER_ITEM)
                        .count();
                assertThat(nonDeliveryTasks)
                        .as(guild.id() + " level " + guildLevel + " non-delivery assignment count")
                        .isGreaterThanOrEqualTo(5);
            }
        });

        long totalNonDeliveryTasks = catalog.allGuilds().stream()
                .flatMap(guild -> guild.tasks().stream())
                .filter(task -> task.type() != TaskType.DELIVER_ITEM)
                .count();
        assertThat(totalNonDeliveryTasks).isGreaterThanOrEqualTo(275);
        assertThat(catalog.guild("adventurer").orElseThrow().tasks().stream()
                        .filter(task -> task.minLevel() == 5)
                        .filter(task -> task.type() == TaskType.KILL_MOB)
                        .flatMap(task -> task.entities().stream()))
                .contains(
                        org.bukkit.entity.EntityType.WARDEN,
                        org.bukkit.entity.EntityType.WITHER,
                        org.bukkit.entity.EntityType.ENDER_DRAGON
                );
    }

    @Test
    void defaultGuildsUseExpandedAssignmentTaskTypes() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        Set<TaskType> configuredTypes = catalog.allGuilds().stream()
                .flatMap(guild -> guild.tasks().stream())
                .map(TaskDefinition::type)
                .collect(Collectors.toSet());

        assertThat(configuredTypes).contains(
                TaskType.ACTIVATE_REDSTONE,
                TaskType.BREW_POTION,
                TaskType.BUCKET_ENTITY,
                TaskType.CATCH_JUNK,
                TaskType.CATCH_TREASURE,
                TaskType.COMPLETE_RAID,
                TaskType.COMPOST_ITEM,
                TaskType.CONSUME_ITEM,
                TaskType.DEAL_DAMAGE,
                TaskType.EMPTY_CAULDRON,
                TaskType.ENTER_DIMENSION,
                TaskType.FILL_CAULDRON,
                TaskType.HATCH_EGG,
                TaskType.KILL_BOSS,
                TaskType.LEASH_ENTITY,
                TaskType.MILK_ENTITY,
                TaskType.PLACE_POWERED_COMPONENT,
                TaskType.REPAIR_ITEM,
                TaskType.RIDE_DISTANCE,
                TaskType.SHEAR_ENTITY,
                TaskType.STRIP_LOG,
                TaskType.SWIM_DISTANCE,
                TaskType.TRADE_VILLAGER,
                TaskType.TRIGGER_EXPLOSION,
                TaskType.TRIGGER_RAID,
                TaskType.USE_BONE_MEAL,
                TaskType.USE_ENDER_PEARL,
                TaskType.USE_FISHING_ROD_HOOK,
                TaskType.USE_PROJECTILE,
                TaskType.USE_TOTEM
        );
    }

    @Test
    void defaultConfigDoesNotHandWriteDeliveryAssignments() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        org.bukkit.configuration.ConfigurationSection guilds = config.getConfigurationSection("guilds");

        assertThat(guilds).isNotNull();
        guilds.getKeys(false).forEach(guildId -> {
            org.bukkit.configuration.ConfigurationSection tasks =
                    config.getConfigurationSection("guilds." + guildId + ".tasks");
            assertThat(tasks).isNotNull();
            tasks.getKeys(false).forEach(taskId ->
                    assertThat(tasks.getString(taskId + ".type"))
                            .as(guildId + "." + taskId + " should use generated delivery/restock tasks")
                            .isNotEqualTo("DELIVER_ITEM"));
        });
    }

    @Test
    void luckPotionBuffsAreOnlyUsedByAngler() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        catalog.allGuilds().forEach(guild -> guild.buffs().stream()
                .filter(buff -> buff.key().equals("luck"))
                .forEach(buff -> assertThat(guild.id())
                        .as("Luck only affects fishing treasure, so only Angler should use it")
                        .isEqualTo("angler")));
        assertThat(catalog.guild("angler").orElseThrow().buffs())
                .filteredOn(buff -> buff.key().equals("luck"))
                .extracting(buff -> buff.level())
                .containsExactlyInAnyOrder(2, 5);
    }

    @Test
    void defaultPotionBoostsCoverMidgameProgression() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        assertPotionBoost(catalog, "farmer", "haste", 3, 240, 2);
        assertPotionBoost(catalog, "angler", "dolphins_grace", 3, 240, 2);
        assertPotionBoost(catalog, "builder", "slow_falling", 3, 180, 2);
        assertPotionBoost(catalog, "beastmaster", "jump_boost", 3, 240, 2);
        assertPotionBoost(catalog, "engineer", "night_vision", 3, 240, 2);
        assertPotionBoost(catalog, "chef", "speed", 3, 240, 2);
        assertPotionBoost(catalog, "librarian", "haste", 3, 240, 2);
        assertPotionBoost(catalog, "alchemist", "water_breathing", 3, 240, 2);
        assertPotionBoost(catalog, "adventurer", "night_vision", 3, 240, 2);

        assertEventPerk(catalog, "miner", "blast_padding", 3, 0.1D);
        assertEventPerk(catalog, "forester", "timber_harvest", 3, 64D);
    }

    @Test
    void defaultPassivePerksAreConfiguredForGuildBalance() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        assertEventPerk(catalog, "miner", "cave_hardened", 4, 0.2D);
        assertEventPerkProgression(catalog, "miner", "mining_stamina");
        assertEventPerk(catalog, "miner", "relic_mining", 5, 1D);
        assertEventPerkProgression(catalog, "farmer", "farming_stamina");
        assertEventPerk(catalog, "farmer", "no_crop_trample", 4, 0D);
        assertEventPerk(catalog, "farmer", "harvest_bounty", 5, 0.25D);
        assertEventPerk(catalog, "farmer", "crop_renewal", 5, 0D);
        assertEventPerkProgression(catalog, "angler", "swimming_stamina");
        assertEventPerk(catalog, "angler", "ocean_veteran", 5, 0.2D);
        assertEventPerkProgression(catalog, "builder", "building_stamina");
        assertEventPerk(catalog, "builder", "reduce_fall_damage", 3, 0.2D);
        assertEventPerk(catalog, "builder", "scaffold_safety", 4, 0.5D);
        assertEventPerk(catalog, "builder", "reduce_fall_damage", 5, 0.35D);
        assertEventPerk(catalog, "forester", "timber_harvest", 3, 64D);
        assertThat(catalog.guild("forester").orElseThrow().buffs())
                .filteredOn(buff -> buff.key().equals("timber_harvest"))
                .singleElement();
        assertEventPerkProgression(catalog, "forester", "logging_stamina");
        assertEventPerk(catalog, "forester", "woodland_footing", 4, 0.5D);
        assertEventPerk(catalog, "forester", "woodland_camouflage", 5, 12D);
        assertEventPerkProgression(catalog, "beastmaster", "mount_endurance");
        assertEventPerk(catalog, "beastmaster", "animal_bond", 4, 0.2D);
        assertEventPerk(catalog, "beastmaster", "animal_bond", 5, 0.35D);
        assertEventPerkProgression(catalog, "engineer", "engineering_stamina");
        assertEventPerk(catalog, "engineer", "precision_disassembly", 1, 0D);
        assertEventPerk(catalog, "engineer", "blast_padding", 4, 0.25D);
        assertEventPerk(catalog, "engineer", "blast_padding", 5, 0.4D);
        assertEventPerkCustomProgression(catalog, "chef", "culinary_magic", 0.05D, 0.08D, 0.12D, 0.16D, 0.2D);
        assertEventPerk(catalog, "chef", "well_fed", 4, 0.15D);
        assertEventPerk(catalog, "chef", "well_fed", 5, 0.25D);
        assertEventPerkCustomProgression(catalog, "librarian", "enchanting_xp_refund", 0.03D, 0.05D, 0.075D, 0.1D, 0.15D);
        assertEventPerk(catalog, "librarian", "enchanting_xp_refund", 4, 0.1D);
        assertEventPerk(catalog, "librarian", "scholarly_ward", 5, 0.25D);
        assertEventPerkCustomProgression(catalog, "alchemist", "potion_mastery", 0.03D, 0.06D, 0.1D, 0.15D, 0.2D);
        assertEventPerk(catalog, "alchemist", "alchemical_tolerance", 4, 0.25D);
        assertEventPerk(catalog, "alchemist", "alchemical_tolerance", 5, 0.4D);
        assertEventPerkProgression(catalog, "adventurer", "adventuring_stamina");
        assertEventPerk(catalog, "adventurer", "survivor_instinct", 5, 0.2D);
    }

    @Test
    void defaultKitsIncludeAdditiveBalanceCurveImprovements() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        assertThat(catalog.guild("miner").orElseThrow().kit("master").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(Material.DIAMOND, Material.EMERALD);
                    assertThat(item.amount()).isEqualTo(8);
                })
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.NETHERITE_SCRAP);
                    assertThat(item.amount()).isEqualTo(2);
                })
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.TNT);
                    assertThat(item.amount()).isEqualTo(16);
                });
        assertThat(catalog.guild("farmer").orElseThrow().kit("expert").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(Material.HONEY_BLOCK, Material.HONEYCOMB_BLOCK, Material.BEEHIVE);
                    assertThat(item.amount()).isEqualTo(16);
                });
        assertThat(catalog.guild("builder").orElseThrow().kit("apprentice").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(Material.LANTERN, Material.IRON_CHAIN, Material.IRON_BARS);
                    assertThat(item.amount()).isEqualTo(16);
                });
        assertThat(catalog.guild("forester").orElseThrow().kit("expert").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.CHARCOAL);
                    assertThat(item.amount()).isEqualTo(96);
                })
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(Material.STRIPPED_OAK_LOG, Material.STRIPPED_MANGROVE_LOG, Material.STRIPPED_PALE_OAK_LOG);
                    assertThat(item.amount()).isEqualTo(128);
                })
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(Material.MOSS_BLOCK, Material.PODZOL, Material.MYCELIUM, Material.ROOTED_DIRT);
                    assertThat(item.amount()).isEqualTo(24);
                });
        assertThat(catalog.guild("beastmaster").orElseThrow().kit("journeyman").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.LEAD);
                    assertThat(item.amount()).isEqualTo(8);
                })
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(Material.HAY_BLOCK, Material.GOLDEN_CARROT);
                    assertThat(item.amount()).isEqualTo(16);
                });
        assertThat(catalog.guild("engineer").orElseThrow().kit("expert").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(Material.STICKY_PISTON, Material.HOPPER, Material.COPPER_CHEST, Material.CRAFTER);
                    assertThat(item.amount()).isEqualTo(12);
                })
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.COPPER_INGOT);
                    assertThat(item.amount()).isEqualTo(96);
                });
    }

    @Test
    void defaultGuildWorksAreFiniteThemedBuildouts() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        assertThat(catalog.guild("miner").orElseThrow().works())
                .extracting(work -> work.id())
                .containsExactly("smeltery", "ore_yard", "mine_office", "deepcore_depot");
        assertThat(catalog.guild("beastmaster").orElseThrow().works())
                .anySatisfy(work -> {
                    assertThat(work.id()).isEqualTo("hatchery");
                    assertThat(work.perk()).isNotNull();
                    assertThat(work.perk().type()).isEqualTo(GuildWorkPerkType.ANIMAL_GROWTH);
                });
        assertThat(catalog.allGuilds())
                .allSatisfy(guild -> assertThat(guild.works())
                        .as(guild.id() + " should be fully buildable and finite")
                        .hasSize(4)
                        .allSatisfy(work -> {
                            assertThat(work.perk()).as(guild.id() + "." + work.id() + " area perk").isNotNull();
                            assertThat(work.perk().radius()).isPositive();
                            assertThat(work.perk().chancePercent()).isBetween(0D, 100D);
                            assertThat(work.perk().amount()).isPositive();
                        }));
    }

    @Test
    void rejectsInvalidGuildWorkRequirementMaterials() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.miner.works.smeltery.requirements.NOT_A_REAL_ITEM", 1);

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("Invalid material");
    }

    @Test
    void rejectsInvalidGuildWorkRequirementAmounts() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.miner.works.smeltery.requirements.BRICKS", 0);

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("Guild Works requirement amount must be positive");
    }

    @Test
    void rejectsDuplicateGuildWorkIds() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        String duplicatePath = "guilds.miner.works.ore-yard";
        config.set(duplicatePath + ".name", "Ore Yard Duplicate");
        config.set(duplicatePath + ".display-material", "RAIL");
        config.set(duplicatePath + ".schematic", "schematics/miner/ore_yard_duplicate.schem");
        config.set(duplicatePath + ".placement-radius", 48);
        config.set(duplicatePath + ".max-blocks", 5000);
        config.set(duplicatePath + ".requirements.COBBLESTONE", 1);

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("Duplicate Guild Works id");
    }

    @Test
    void rejectsMissingGuildWorkSchematicPaths() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.miner.works.smeltery.schematic", null);

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("Missing Guild Works schematic path");
    }

    @Test
    void rejectsInvalidGuildWorkSizeLimits() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.miner.works.smeltery.max-blocks", 0);

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("Guild Works max blocks must be positive");
    }

    @Test
    void rejectsInvalidGuildWorkPerkTypes() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.miner.works.smeltery.perk.type", "guild_xp_bonus");

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("Invalid Guild Works perk type");
    }

    @Test
    void alchemistPotionAssignmentsUsePotionItemsAndFinishedPotionStock() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        var alchemist = catalog.guild("alchemist").orElseThrow();
        assertThat(alchemist.tasks())
                .filteredOn(task -> !task.potions().isEmpty())
                .allSatisfy(task -> {
                    assertThat(task.type()).isIn(TaskType.DELIVER_ITEM, TaskType.BREW_POTION, TaskType.CONSUME_ITEM);
                    assertThat(task.materials()).allMatch(GuildConfigLoaderTest::isPotionMaterial);
                });
        assertThat(alchemist.tasks().stream()
                        .filter(task -> task.type() == TaskType.DELIVER_ITEM)
                        .flatMap(task -> task.potions().stream())
                        .collect(Collectors.toSet()))
                .containsAll(potionValues(alchemist).keySet());
    }

    @Test
    void defaultKitSpawnEggRewardsStaySmallAndThemed() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        catalog.allGuilds().forEach(guild -> guild.kits().values().forEach(kit -> {
            int spawnEggAmount = kit.items().stream()
                    .filter(item -> {
                        boolean fixedSpawnEgg = item.material() != null && item.material().name().endsWith("_SPAWN_EGG");
                        boolean randomSpawnEgg = item.randomMaterials().stream().anyMatch(material -> material.name().endsWith("_SPAWN_EGG"));
                        return fixedSpawnEgg || randomSpawnEgg;
                    })
                    .mapToInt(item -> item.amount())
                    .sum();
            assertThat(spawnEggAmount)
                    .as(guild.id() + " " + kit.id() + " total spawn egg amount")
                    .isLessThanOrEqualTo(2);
                kit.items().forEach(item -> {
                    boolean fixedSpawnEgg = item.material() != null && item.material().name().endsWith("_SPAWN_EGG");
                    boolean randomSpawnEgg = item.randomMaterials().stream().anyMatch(material -> material.name().endsWith("_SPAWN_EGG"));
                    if (fixedSpawnEgg || randomSpawnEgg) {
                        assertThat(item.amount())
                                    .as(guild.id() + " " + kit.id() + " spawn egg amount")
                                    .isLessThanOrEqualTo(2);
                    }
                });
        }));

        assertThat(catalog.guild("angler").orElseThrow().kit("master").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.amount()).isEqualTo(2);
                    assertThat(item.randomMaterials())
                            .contains(Material.NAUTILUS_SPAWN_EGG, Material.DOLPHIN_SPAWN_EGG, Material.AXOLOTL_SPAWN_EGG);
                });
        assertThat(catalog.guild("engineer").orElseThrow().kit("master").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.COPPER_GOLEM_SPAWN_EGG);
                    assertThat(item.amount()).isEqualTo(1);
                });
    }

    @Test
    void defaultKitsAvoidPermanentHighValueTools() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());
        Set<org.bukkit.Material> bannedKitMaterials = Set.of(
                org.bukkit.Material.IRON_PICKAXE,
                org.bukkit.Material.DIAMOND_PICKAXE,
                org.bukkit.Material.NETHERITE_PICKAXE,
                org.bukkit.Material.IRON_HOE,
                org.bukkit.Material.DIAMOND_HOE,
                org.bukkit.Material.IRON_AXE,
                org.bukkit.Material.DIAMOND_AXE,
                org.bukkit.Material.NETHERITE_AXE,
                org.bukkit.Material.DIAMOND_SWORD,
                org.bukkit.Material.BEACON,
                org.bukkit.Material.ENCHANTING_TABLE,
                org.bukkit.Material.HEART_OF_THE_SEA,
                org.bukkit.Material.SADDLE
        );

        catalog.allGuilds().forEach(guild -> guild.kits().values().forEach(kit ->
                assertThat(kit.items())
                        .as(guild.id() + " " + kit.id() + " kit contents")
                        .allSatisfy(item -> {
                            assertThat(bannedKitMaterials).doesNotContain(item.material());
                            assertThat(item.randomMaterials()).doesNotContainAnyElementsOf(bannedKitMaterials);
                        })));
    }

    @Test
    void shopPricesCoverDeliveredTaskItems() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        catalog.allGuilds().forEach(guild -> {
            Set<org.bukkit.Material> priced = stackValues(guild).keySet();
            Set<org.bukkit.Material> required = new HashSet<>();
            guild.tasks().stream()
                    .filter(task -> task.type() == ai.epic.guilds.domain.TaskType.DELIVER_ITEM)
                    .flatMap(task -> task.materials().stream())
                    .forEach(required::add);
            Set<PotionType> missingPotionPrices = guild.tasks().stream()
                    .filter(task -> task.type() == ai.epic.guilds.domain.TaskType.DELIVER_ITEM)
                    .flatMap(task -> task.potions().stream())
                    .filter(potion -> !potionValues(guild).containsKey(potion))
                    .collect(Collectors.toSet());
            Set<org.bukkit.Material> missing = required.stream()
                    .filter(material -> material != catalog.shopCurrency())
                    .filter(material -> !priced.contains(material))
                    .collect(Collectors.toSet());

            assertThat(missing)
                    .as(guild.id() + " shop prices must cover delivered task items")
                    .isEmpty();
            assertThat(missingPotionPrices)
                    .as(guild.id() + " potion shop prices must cover delivered potion types")
                .isEmpty();
        });
    }

    @Test
    void shopMaterialsHaveDeliveryAssignments() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        catalog.allGuilds().forEach(guild -> {
            Set<Material> delivered = guild.tasks().stream()
                    .filter(task -> task.type() == TaskType.DELIVER_ITEM)
                    .flatMap(task -> task.materials().stream())
                    .collect(Collectors.toSet());

            assertThat(delivered)
                    .as(guild.id() + " delivery assignments must cover every configured shop item")
                    .containsAll(stackValues(guild).keySet());
        });
    }

    @Test
    void generatedShopDeliveryExcludesRareLootTrophies() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());
        Set<String> sold = catalog.allGuilds().stream()
                .flatMap(guild -> stackValues(guild).keySet().stream())
                .map(Material::name)
                .collect(Collectors.toSet());
        Set<String> delivered = catalog.allGuilds().stream()
                .flatMap(guild -> guild.tasks().stream())
                .filter(task -> task.type() == TaskType.DELIVER_ITEM)
                .flatMap(task -> task.materials().stream())
                .map(Material::name)
                .collect(Collectors.toSet());

        assertThat(sold)
                .as("rare loot-only trophies should not appear in guild shops")
                .doesNotContainAnyElementsOf(RARE_LOOT_SHOP_TASK_EXCLUSION_NAMES);
        assertThat(delivered)
                .as("rare loot-only trophies should not be generated as delivery assignments")
                .doesNotContainAnyElementsOf(RARE_LOOT_SHOP_TASK_EXCLUSION_NAMES);
        assertThat(sold)
                .as("approved high-level exceptions should remain shop/task eligible")
                .contains("NETHER_STAR", "TRIDENT", "CREEPER_HEAD", "PLAYER_HEAD");
    }

    @Test
    void generatedDeliveryGoalsForNonStackableItemsAreCappedAtFive() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());
        Map<Material, Integer> deliveryGoals = catalog.allGuilds().stream()
                .flatMap(guild -> guild.tasks().stream())
                .filter(task -> task.type() == TaskType.DELIVER_ITEM)
                .filter(task -> task.materials().size() == 1)
                .collect(Collectors.toMap(
                        task -> task.materials().iterator().next(),
                        TaskDefinition::goal,
                        Math::min
                ));

        assertThat(deliveryGoals)
                .containsEntry(Material.SADDLE, 5)
                .containsEntry(Material.LEATHER_HORSE_ARMOR, 5)
                .containsEntry(Material.FISHING_ROD, 5);
    }

    @Test
    void defaultGuildShopsCoverShopEligibleOwnershipReference() throws IOException {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());
        Set<String> soldMaterials = catalog.allGuilds().stream()
                .flatMap(guild -> stackValues(guild).keySet().stream())
                .map(Material::name)
                .collect(Collectors.toSet());
        Set<String> expectedShopCoverage = new HashSet<>();
        Set<String> notForShop = new HashSet<>();

        List<String> rows = Files.readAllLines(Path.of("docs/item-guild-ownership.csv"));
        List<String> header = List.of(rows.getFirst().split(","));
        int shopCatalogColumn = header.indexOf("shop_catalog");
        assertThat(shopCatalogColumn).as("shop_catalog column").isPositive();
        for (String row : rows.subList(1, rows.size())) {
            String[] columns = row.split(",", header.size());
            String material = columns[0];
            String shopCatalog = columns[shopCatalogColumn];
            if (shopCatalog.equals("not_for_shop")) {
                notForShop.add(material);
            } else {
                expectedShopCoverage.add(material);
            }
        }

        assertThat(soldMaterials)
                .as("every normal/restricted ownership item should be sold by at least one guild shop")
                .containsAll(expectedShopCoverage)
                .doesNotContainAnyElementsOf(notForShop);
        assertThat(notForShop)
                .as("extremely rare/currency items intentionally excluded from all shops")
                .contains("DIAMOND", "DIAMOND_BLOCK", "DRAGON_EGG");
    }

    @Test
    void generatedShopDeliveryAssignmentsGateSilkTouchBlocksToHighLevels() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        Map<Material, Integer> minerDeliveryLevels = catalog.guild("miner").orElseThrow().tasks().stream()
                .filter(task -> task.type() == TaskType.DELIVER_ITEM)
                .filter(task -> task.materials().size() == 1)
                .collect(Collectors.toMap(
                        task -> task.materials().iterator().next(),
                        TaskDefinition::minLevel,
                        Math::max
                ));

        assertThat(minerDeliveryLevels)
                .containsEntry(Material.RAW_COPPER, 1)
                .containsEntry(Material.COPPER_ORE, 4)
                .containsEntry(Material.REDSTONE_ORE, 4)
                .containsEntry(Material.NETHER_QUARTZ_ORE, 4)
                .containsEntry(Material.DIAMOND_ORE, 4);
    }

    /**
     * a wooden or stone tool, a fishing rod and shears are priced as the one item
     * each is, near what they are made of, since a tool at one diamond stood at sixty-four logs.
     */
    private static final java.util.Set<Material> PRICED_AS_ONE_ITEM = java.util.EnumSet.of(
            Material.WOODEN_HOE, Material.WOODEN_AXE, Material.WOODEN_PICKAXE, Material.WOODEN_SHOVEL,
            Material.WOODEN_SWORD, Material.STONE_HOE, Material.STONE_AXE, Material.STONE_PICKAXE,
            Material.STONE_SHOVEL, Material.STONE_SWORD, Material.FISHING_ROD, Material.SHEARS);

    @Test
    void shopStackPricesDoNotStartBelowOneDiamondExceptToolsPricedAsOneItem() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());

        catalog.allGuilds().forEach(guild -> stackValues(guild).forEach((material, price) -> {
            if (PRICED_AS_ONE_ITEM.contains(material)) {
                // No lower than the shop can sell it: one diamond for shop-max-bundles-per-diamond (10) of them.
                assertThat(price).as(guild.id() + " " + material + " priced as one item").isBetween(0.1D, 1D);
            } else {
                assertThat(price).as(guild.id() + " " + material + " low-stock stack price").isGreaterThanOrEqualTo(1D);
            }
        }));
    }

    @Test
    void rejectsInvalidMaterialNames() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.miner.display-material", "NOT_A_REAL_MATERIAL");

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("Invalid material");
    }

    @Test
    void rejectsInvalidBiomeNames() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.adventurer.tasks.visit_sparse_jungle.biomes", java.util.List.of("NOT_A_REAL_BIOME"));

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("Invalid biome");
    }

    @Test
    void acceptsMinecraft263DappledForestBiome() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.adventurer.tasks.visit_sparse_jungle.biomes", java.util.List.of("DAPPLED_FOREST"));

        assertThatCode(() -> new GuildConfigLoader().load(config, TestEconomy.seed())).doesNotThrowAnyException();
    }

    @Test
    void rejectsInvalidEnchantmentNames() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.librarian.tasks.enchant_tool_efficiency.enchantments", java.util.List.of("NOT_A_REAL_ENCHANTMENT"));

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("Invalid enchantment");
    }

    @Test
    void rejectsInvalidKitLootTableNames() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        replaceAnglerApprenticeSecondItem(config, Map.of(
                "loot-table", "NOT_A_REAL_LOOT_TABLE",
                "amount", 1
        ));

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("Invalid loot-table");
    }

    @Test
    void loadsLegacyAndRichLeaderVisualConfig() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.miner.leader.custom-skin.texture-value", VALID_CUSTOM_SKIN_VALUE);
        config.set("guilds.miner.leader.custom-skin.texture-signature", "signature");
        config.set("guilds.miner.leader.equipment.main-hand", "GOLDEN_PICKAXE");
        config.set("guilds.miner.leader.equipment.chest", null);
        config.set("guilds.miner.leader.equipment.chest.material", "LEATHER_CHESTPLATE");
        config.set("guilds.miner.leader.equipment.chest.name", "<gold>Surveyor Vest</gold>");
        config.set("guilds.miner.leader.equipment.chest.glint", true);
        config.set("guilds.miner.leader.equipment.chest.color", "#5B3A22");
        config.set("guilds.miner.leader.equipment.chest.trim.material", "COPPER");
        config.set("guilds.miner.leader.equipment.chest.trim.pattern", "RIB");

        var leader = new GuildConfigLoader().load(config, TestEconomy.seed()).guild("miner").orElseThrow().leader();

        assertThat(leader.customSkin()).isNotNull();
        assertThat(leader.customSkin().textureValue()).isEqualTo(VALID_CUSTOM_SKIN_VALUE);
        assertThat(leader.customSkin().textureSignature()).isEqualTo("signature");
        assertThat(leader.skinTexture()).isNotNull();
        assertThat(leader.equipment().get("main_hand").material()).isEqualTo(Material.GOLDEN_PICKAXE);
        LeaderEquipmentDefinition chest = leader.equipment().get("chest");
        assertThat(chest.material()).isEqualTo(Material.LEATHER_CHESTPLATE);
        assertThat(chest.name()).isEqualTo("<gold>Surveyor Vest</gold>");
        assertThat(chest.glint()).isTrue();
        assertThat(chest.color().asRGB()).isEqualTo(0x5B3A22);
        assertThat(chest.trim().materialKey()).isEqualTo("COPPER");
        assertThat(chest.trim().patternKey()).isEqualTo("RIB");
    }

    @Test
    void rejectsInvalidLeaderEquipmentSlot() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.miner.leader.equipment.back", "DIAMOND");

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("Invalid leader equipment slot");
    }

    @Test
    void rejectsLeaderEquipmentColorOnNonLeatherArmor() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.miner.leader.equipment.main-hand", null);
        config.set("guilds.miner.leader.equipment.main-hand.material", "DIAMOND_PICKAXE");
        config.set("guilds.miner.leader.equipment.main-hand.color", "#FFFFFF");

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("color requires leather armor");
    }

    @Test
    void rejectsInvalidLeaderEquipmentTrim() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.miner.leader.equipment.head", null);
        config.set("guilds.miner.leader.equipment.head.material", "IRON_HELMET");
        config.set("guilds.miner.leader.equipment.head.trim.material", "NOT_A_TRIM");
        config.set("guilds.miner.leader.equipment.head.trim.pattern", "RIB");

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("Invalid trim material");
    }

    @Test
    void rejectsInvalidLeaderCustomSkinTextureValue() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        config.set("guilds.miner.leader.custom-skin.texture-value", "not base64");

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("Invalid custom skin texture value");
    }

    @Test
    void rejectsKitLootTableWithEveryEntryExcluded() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        replaceAnglerApprenticeSecondItem(config, Map.of(
                "loot-table", "FISHING_TREASURE",
                "amount", 1,
                "exclude-materials", List.of(
                        "NAME_TAG",
                        "SADDLE",
                        "BOW",
                        "FISHING_ROD",
                        "BOOK",
                        "NAUTILUS_SHELL"
                )
        ));

        assertThatThrownBy(() -> new GuildConfigLoader().load(config, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("removes every loot-table entry");
    }

    private void assertFishingTreasureKit(GuildCatalog catalog, String kitId, int amount) {
        assertThat(catalog.guild("angler").orElseThrow().kit(kitId).orElseThrow().items())
                .as("angler " + kitId + " fishing treasure")
                .anySatisfy(item -> {
                    assertThat(item.lootTable()).isEqualTo(KitItemLootTable.FISHING_TREASURE);
                    assertThat(item.amount()).isEqualTo(amount);
                    assertThat(item.excludedMaterials()).containsExactly(Material.NAME_TAG);
                    assertThat(item.lootTable().materials())
                            .contains(
                                    Material.SADDLE,
                                    Material.BOW,
                                    Material.FISHING_ROD,
                                    Material.BOOK,
                                    Material.NAUTILUS_SHELL
                            );
                });
    }

    private void assertAdventurerTrialChamberRewards(GuildCatalog catalog) {
        assertThat(catalog.guild("adventurer").orElseThrow().kit("expert").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.TRIAL_KEY);
                    assertThat(item.amount()).isEqualTo(1);
                })
                .anySatisfy(item -> {
                    assertThat(item.lootTable()).isEqualTo(KitItemLootTable.TRIAL_CHAMBER_REWARD);
                    assertThat(item.amount()).isEqualTo(2);
                    assertThat(item.lootTable().materials())
                            .contains(
                                    Material.WIND_CHARGE,
                                    Material.OMINOUS_BOTTLE,
                                    Material.BOLT_ARMOR_TRIM_SMITHING_TEMPLATE,
                                    Material.MUSIC_DISC_PRECIPICE,
                                    Material.GUSTER_BANNER_PATTERN
                            )
                            .doesNotContain(Material.HEAVY_CORE);
                });
        assertThat(catalog.guild("adventurer").orElseThrow().kit("master").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.TRIAL_KEY);
                    assertThat(item.amount()).isEqualTo(2);
                })
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.OMINOUS_TRIAL_KEY);
                    assertThat(item.amount()).isEqualTo(1);
                })
                .anySatisfy(item -> {
                    assertThat(item.lootTable()).isEqualTo(KitItemLootTable.TRIAL_CHAMBER_REWARD);
                    assertThat(item.amount()).isEqualTo(2);
                })
                .anySatisfy(item -> {
                    assertThat(item.lootTable()).isEqualTo(KitItemLootTable.OMINOUS_TRIAL_CHAMBER_REWARD);
                    assertThat(item.amount()).isEqualTo(1);
                    assertThat(item.lootTable().materials())
                            .contains(
                                    Material.HEAVY_CORE,
                                    Material.ENCHANTED_GOLDEN_APPLE,
                                    Material.FLOW_ARMOR_TRIM_SMITHING_TEMPLATE,
                                    Material.FLOW_BANNER_PATTERN,
                                    Material.MUSIC_DISC_CREATOR
                            );
                });
    }

    private void assertBuilderEngineerLateKitRewards(GuildCatalog catalog) {
        assertThat(catalog.guild("builder").orElseThrow().kit("expert").orElseThrow().items())
                .filteredOn(item -> item.randomGroup().equals("builder_civic_blocks"))
                .hasSize(2)
                .allSatisfy(item -> {
                    assertThat(item.amount()).isEqualTo(64);
                    assertThat(item.randomNoRepeat()).isTrue();
                });
        assertThat(catalog.guild("builder").orElseThrow().kit("expert").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.SEA_LANTERN);
                    assertThat(item.amount()).isEqualTo(24);
                })
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(Material.COPPER_GRATE, Material.COPPER_CHAIN, Material.COPPER_LANTERN, Material.COPPER_CHEST);
                    assertThat(item.amount()).isEqualTo(12);
                })
                .anySatisfy(item -> {
                    assertThat(item.lootTable()).isEqualTo(KitItemLootTable.BUILDER_RELIC_BLOCK);
                    assertThat(item.amount()).isEqualTo(1);
                });
        assertThat(catalog.guild("builder").orElseThrow().kit("master").orElseThrow().items())
                .filteredOn(item -> item.randomGroup().equals("builder_master_blocks"))
                .hasSize(2)
                .allSatisfy(item -> {
                    assertThat(item.amount()).isEqualTo(96);
                    assertThat(item.randomNoRepeat()).isTrue();
                });
        assertThat(catalog.guild("builder").orElseThrow().kit("master").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.SEA_LANTERN);
                    assertThat(item.amount()).isEqualTo(32);
                })
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(Material.COPPER_CHEST, Material.COPPER_GRATE, Material.COPPER_LANTERN);
                    assertThat(item.amount()).isEqualTo(24);
                })
                .anySatisfy(item -> {
                    assertThat(item.lootTable()).isEqualTo(KitItemLootTable.BUILDER_RELIC_BLOCK);
                    assertThat(item.amount()).isEqualTo(2);
                });
        assertThat(KitItemLootTable.BUILDER_RELIC_BLOCK.materials())
                .contains(Material.END_PORTAL_FRAME, Material.REINFORCED_DEEPSLATE)
                .doesNotContain(
                        Material.BARRIER,
                        Material.BEDROCK,
                        Material.COMMAND_BLOCK,
                        Material.CHAIN_COMMAND_BLOCK,
                        Material.REPEATING_COMMAND_BLOCK,
                        Material.COMMAND_BLOCK_MINECART,
                        Material.JIGSAW,
                        Material.LIGHT,
                        Material.STRUCTURE_BLOCK,
                        Material.STRUCTURE_VOID,
                        Material.TEST_BLOCK,
                        Material.TEST_INSTANCE_BLOCK
                );
        assertThat(KitItemLootTable.BUILDER_RELIC_BLOCK.materials())
                .filteredOn(material -> material == Material.END_PORTAL_FRAME)
                .hasSize(1);
        assertThat(KitItemLootTable.BUILDER_RELIC_BLOCK.materials())
                .filteredOn(material -> material == Material.REINFORCED_DEEPSLATE)
                .hasSize(1);

        assertThat(catalog.guild("engineer").orElseThrow().kit("starter").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(
                            Material.POLISHED_BLACKSTONE_BUTTON,
                            Material.POLISHED_BLACKSTONE_PRESSURE_PLATE,
                            Material.LIGHT_WEIGHTED_PRESSURE_PLATE,
                            Material.HEAVY_WEIGHTED_PRESSURE_PLATE,
                            Material.TRIPWIRE_HOOK,
                            Material.TARGET,
                            Material.COPPER_TORCH,
                            Material.LIGHTNING_ROD
                    );
                    assertThat(item.amount()).isEqualTo(24);
                })
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(
                            Material.REDSTONE_LAMP,
                            Material.NOTE_BLOCK,
                            Material.COPPER_BULB,
                            Material.DAYLIGHT_DETECTOR,
                            Material.COPPER_GRATE
                    );
                    assertThat(item.amount()).isEqualTo(12);
                });
        assertThat(catalog.guild("engineer").orElseThrow().kit("apprentice").orElseThrow().items())
                .filteredOn(item -> item.randomGroup().equals("engineer_components"))
                .hasSize(2)
                .allSatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(
                            Material.OBSERVER,
                            Material.DAYLIGHT_DETECTOR,
                            Material.TARGET,
                            Material.REDSTONE_LAMP,
                            Material.ACTIVATOR_RAIL,
                            Material.DETECTOR_RAIL,
                            Material.NOTE_BLOCK
                    );
                    assertThat(item.amount()).isEqualTo(16);
                    assertThat(item.randomNoRepeat()).isTrue();
                });
        assertThat(catalog.guild("engineer").orElseThrow().kit("apprentice").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(
                            Material.COPPER_BULB,
                            Material.COPPER_TORCH,
                            Material.COPPER_LANTERN,
                            Material.COPPER_GRATE,
                            Material.LIGHTNING_ROD
                    );
                    assertThat(item.amount()).isEqualTo(12);
                });
        assertThat(catalog.guild("engineer").orElseThrow().kit("journeyman").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(
                            Material.MINECART,
                            Material.CHEST_MINECART,
                            Material.HOPPER_MINECART,
                            Material.TNT_MINECART,
                            Material.FURNACE_MINECART
                    );
                    assertThat(item.amount()).isEqualTo(3);
                })
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(
                            Material.SCULK_SENSOR,
                            Material.CALIBRATED_SCULK_SENSOR,
                            Material.DAYLIGHT_DETECTOR,
                            Material.TARGET,
                            Material.NOTE_BLOCK,
                            Material.JUKEBOX,
                            Material.TRAPPED_CHEST
                    );
                    assertThat(item.amount()).isEqualTo(8);
                });
        assertThat(catalog.guild("engineer").orElseThrow().kit("expert").orElseThrow().items())
                .filteredOn(item -> item.randomGroup().equals("engineer_mechanisms"))
                .hasSize(2)
                .allSatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(
                            Material.COPPER_BULB,
                            Material.REDSTONE_LAMP,
                            Material.TARGET,
                            Material.DAYLIGHT_DETECTOR,
                            Material.OBSERVER
                    );
                    assertThat(item.amount()).isEqualTo(16);
                    assertThat(item.randomNoRepeat()).isTrue();
                });
        assertThat(catalog.guild("engineer").orElseThrow().kit("expert").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(
                            Material.STICKY_PISTON,
                            Material.HOPPER,
                            Material.COPPER_CHEST,
                            Material.CALIBRATED_SCULK_SENSOR,
                            Material.SCULK_SENSOR,
                            Material.CRAFTER,
                            Material.SLIME_BLOCK,
                            Material.HONEY_BLOCK,
                            Material.TRAPPED_CHEST
                    );
                    assertThat(item.amount()).isEqualTo(12);
                })
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(Material.TNT, Material.TNT_MINECART, Material.HOPPER_MINECART, Material.CHEST_MINECART);
                    assertThat(item.amount()).isEqualTo(4);
                })
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(Material.OAK_SHELF, Material.BAMBOO_SHELF, Material.WARPED_SHELF);
                    assertThat(item.amount()).isEqualTo(8);
                })
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.REDSTONE_BLOCK);
                    assertThat(item.amount()).isEqualTo(6);
                })
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.COPPER_INGOT);
                    assertThat(item.amount()).isEqualTo(96);
                });
        assertThat(catalog.guild("engineer").orElseThrow().kit("master").orElseThrow().items())
                .filteredOn(item -> item.randomGroup().equals("engineer_master"))
                .hasSize(2)
                .allSatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(
                            Material.CALIBRATED_SCULK_SENSOR,
                            Material.SCULK_SENSOR,
                            Material.COPPER_CHEST,
                            Material.HOPPER,
                            Material.CRAFTER,
                            Material.SLIME_BLOCK,
                            Material.HONEY_BLOCK,
                            Material.TRAPPED_CHEST
                    );
                    assertThat(item.amount()).isEqualTo(16);
                    assertThat(item.randomNoRepeat()).isTrue();
                });
        assertThat(catalog.guild("engineer").orElseThrow().kit("master").orElseThrow().items())
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(
                            Material.POWERED_RAIL,
                            Material.REDSTONE_BLOCK,
                            Material.COPPER_BULB,
                            Material.REDSTONE_LAMP,
                            Material.TARGET,
                            Material.DAYLIGHT_DETECTOR
                    );
                    assertThat(item.amount()).isEqualTo(32);
                })
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(Material.OAK_SHELF, Material.BAMBOO_SHELF, Material.WARPED_SHELF);
                    assertThat(item.amount()).isEqualTo(16);
                })
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(
                            Material.COPPER_GOLEM_STATUE,
                            Material.WAXED_COPPER_GOLEM_STATUE,
                            Material.LIGHTNING_ROD,
                            Material.WAXED_LIGHTNING_ROD,
                            Material.COPPER_CHEST,
                            Material.WAXED_COPPER_CHEST,
                            Material.COPPER_DOOR,
                            Material.COPPER_TRAPDOOR
                    );
                    assertThat(item.amount()).isEqualTo(4);
                })
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(Material.HOPPER_MINECART, Material.CHEST_MINECART, Material.TNT_MINECART, Material.MINECART);
                    assertThat(item.amount()).isEqualTo(6);
                })
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.REDSTONE_BLOCK);
                    assertThat(item.amount()).isEqualTo(12);
                })
                .anySatisfy(item -> {
                    assertThat(item.material()).isEqualTo(Material.COPPER_INGOT);
                    assertThat(item.amount()).isEqualTo(128);
                })
                .anySatisfy(item -> {
                    assertThat(item.randomMaterials()).contains(Material.ALLAY_SPAWN_EGG, Material.COPPER_GOLEM_SPAWN_EGG);
                    assertThat(item.amount()).isEqualTo(1);
                });
    }

    private void replaceAnglerApprenticeSecondItem(YamlConfiguration config, Map<String, Object> replacement) {
        List<Map<?, ?>> items = new ArrayList<>(config.getMapList("guilds.angler.kits.apprentice.items"));
        items.set(1, new LinkedHashMap<>(replacement));
        config.set("guilds.angler.kits.apprentice.items", items);
    }

    private void assertPotionBoost(GuildCatalog catalog, String guildId, String key, int level, long seconds, int usesPerDay) {
        assertThat(catalog.guild(guildId).orElseThrow().buffs())
                .filteredOn(buff -> buff.type() == BuffType.POTION && buff.key().equals(key) && buff.level() == level)
                .singleElement()
                .satisfies(buff -> {
                    assertThat(buff.duration().getSeconds()).isEqualTo(seconds);
                    assertThat(buff.usesPerDay()).isEqualTo(usesPerDay);
                });
    }

    private void assertEventPerk(GuildCatalog catalog, String guildId, String key, int level, double value) {
        assertThat(catalog.guild(guildId).orElseThrow().buffs())
                .filteredOn(buff -> buff.type() == BuffType.EVENT && buff.key().equals(key) && buff.level() == level)
                .singleElement()
                .satisfies(buff -> assertThat(buff.value()).isEqualTo(value));
    }

    private void assertEventPerkProgression(GuildCatalog catalog, String guildId, String key) {
        assertEventPerk(catalog, guildId, key, 1, 0.1D);
        assertEventPerk(catalog, guildId, key, 2, 0.15D);
        assertEventPerk(catalog, guildId, key, 3, 0.2D);
        assertEventPerk(catalog, guildId, key, 4, 0.25D);
        assertEventPerk(catalog, guildId, key, 5, 0.5D);
    }

    private void assertEventPerkCustomProgression(
            GuildCatalog catalog,
            String guildId,
            String key,
            double levelOne,
            double levelTwo,
            double levelThree,
            double levelFour,
            double levelFive
    ) {
        assertEventPerk(catalog, guildId, key, 1, levelOne);
        assertEventPerk(catalog, guildId, key, 2, levelTwo);
        assertEventPerk(catalog, guildId, key, 3, levelThree);
        assertEventPerk(catalog, guildId, key, 4, levelFour);
        assertEventPerk(catalog, guildId, key, 5, levelFive);
    }

    private static boolean isPotionMaterial(Material material) {
        return material == Material.POTION
                || material == Material.SPLASH_POTION
                || material == Material.LINGERING_POTION;
    }

    @Test
    void refusesADuplicateTradeAndACurrencyCoreDoesNotValue() {
        YamlConfiguration duplicate = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        List<String> trades = new ArrayList<>(duplicate.getStringList("guilds.miner.shop.trades"));
        trades.add(trades.getFirst());
        duplicate.set("guilds.miner.shop.trades", trades);
        assertThatThrownBy(() -> new GuildConfigLoader().load(duplicate, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("Duplicate");

        YamlConfiguration unvalued = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        unvalued.set("settings.shop-currency", "BEDROCK");
        assertThatThrownBy(() -> new GuildConfigLoader().load(unvalued, TestEconomy.seed()))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("currency_unvalued:minecraft:bedrock");
    }

    @Test
    void generatedWorkFollowsAGoodsOwnMovedValueAndNothingElse() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        Map<String, List<String>> atBase = generatedWork(new GuildConfigLoader().load(config, TestEconomy.seed()));
        assertThat(atBase.get("miner")).anyMatch(line -> line.startsWith("stock_cobblestone ") && line.contains(" goal 32 "));

        Map<ai.epic.core.api.economy.ValueKey, ai.epic.core.api.economy.ValueEntry> values =
                new LinkedHashMap<>(TestEconomy.seed().values());
        ai.epic.core.api.economy.ValueKey cobblestone = ShopPricing.itemKey(Material.COBBLESTONE);
        values.put(cobblestone, new ai.epic.core.api.economy.ValueEntry(cobblestone, 64, 1D, 2D, 2D / 64D));
        Map<String, List<String>> moved = generatedWork(new GuildConfigLoader().load(config, snapshot(values)));

        for (String guildId : atBase.keySet()) {
            List<String> expected = atBase.get(guildId).stream()
                    .map(line -> line.startsWith("stock_cobblestone ")
                            ? line.replace(" goal 32 ", " goal 16 ").replace("Deliver 32 ", "Deliver 16 ")
                            : line)
                    .toList();
            List<String> actual = moved.get(guildId).stream()
                    .filter(line -> !line.startsWith("join "))
                    .toList();
            assertThat(actual).as(guildId).isEqualTo(expected.stream().filter(line -> !line.startsWith("join ")).toList());
        }
    }

    @Test
    void aMoneyScaleMovesNoGeneratedWork() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        Map<String, List<String>> atBase = generatedWork(new GuildConfigLoader().load(config, TestEconomy.seed()));
        assertThat(atBase.get("miner")).anyMatch(line -> line.startsWith("stock_emerald "));

        Map<ai.epic.core.api.economy.ValueKey, ai.epic.core.api.economy.ValueEntry> values =
                new LinkedHashMap<>(TestEconomy.seed().values());
        values.replaceAll((key, entry) -> TestEconomy.seed().money().contains(key)
                ? new ai.epic.core.api.economy.ValueEntry(key, entry.stackSize(), entry.basePerStack(), entry.index(),
                        entry.valuePerOne() * 4D)
                : entry);

        assertThat(generatedWork(new GuildConfigLoader().load(config, snapshot(values)))).isEqualTo(atBase);
    }

    private static ai.epic.core.api.economy.EconomySnapshot snapshot(
            Map<ai.epic.core.api.economy.ValueKey, ai.epic.core.api.economy.ValueEntry> values) {
        return new ai.epic.core.api.economy.EconomySnapshot(
                2L, java.time.Instant.EPOCH, true, TestEconomy.seed().money(), values, TestEconomy.GUILDS_FACTORS);
    }

    /** Each guild's generated join costs and delivery Assignments, one line each, in order. */
    private static Map<String, List<String>> generatedWork(GuildCatalog catalog) {
        Map<String, List<String>> work = new LinkedHashMap<>();
        for (GuildDefinition guild : catalog.allGuilds()) {
            List<String> lines = new ArrayList<>();
            guild.joinRequirements().forEach(requirement -> lines.add(
                    "join " + requirement.label() + " " + requirement.amount() + " " + requirement.materials()));
            guild.tasks().stream()
                    .filter(task -> task.id().startsWith("stock_"))
                    .forEach(task -> lines.add(task.id() + " " + task.description() + " level " + task.minLevel()
                            + " goal " + task.goal() + " xp " + task.xp() + " " + task.materials()));
            work.put(guild.id(), lines);
        }
        return work;
    }

    private static final ShopPricing SEED_VALUES = ShopPricing.from(TestEconomy.seed(), Material.DIAMOND).orElseThrow();

    /** What Core's seed catalog says one stack of each item the guild trades is worth, in list order. */
    private static Map<Material, Double> stackValues(GuildDefinition guild) {
        Map<Material, Double> values = new java.util.LinkedHashMap<>();
        guild.shopTrades().forEach(material -> values.put(material, SEED_VALUES.stackValue(material)));
        return values;
    }

    /** What Core's seed catalog says each potion effect the guild trades is worth. */
    private static Map<PotionType, Double> potionValues(GuildDefinition guild) {
        Map<PotionType, Double> values = new java.util.LinkedHashMap<>();
        guild.potionTrades().forEach(potion -> values.put(potion, SEED_VALUES.potionEffectStackValue(potion)));
        return values;
    }
}
