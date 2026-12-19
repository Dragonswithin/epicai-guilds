package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.GuildWorkPlacement;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.PotionStockEntry;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import ai.epic.guilds.storage.GuildRepository;
import ai.epic.guilds.storage.StorageException;
import java.io.File;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuildRepositoryTest {
    @TempDir
    File tempDir;

    @Test
    void openingRepositoryDeduplicatesLeadersByGuildAndEnforcesUniqueActiveLeader() throws Exception {
        File database = new File(tempDir, "guilds.db");
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database.getAbsolutePath());
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TABLE leaders (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        guild_id TEXT NOT NULL,
                        world_name TEXT NOT NULL,
                        world_key TEXT NOT NULL,
                        x REAL NOT NULL,
                        y REAL NOT NULL,
                        z REAL NOT NULL,
                        yaw REAL NOT NULL,
                        pitch REAL NOT NULL,
                        entity_uuid TEXT,
                        created_at TEXT NOT NULL
                    )
                    """);
            statement.executeUpdate("""
                    INSERT INTO leaders(id, guild_id, world_name, world_key, x, y, z, yaw, pitch, entity_uuid, created_at)
                    VALUES (1, 'miner', 'world', 'minecraft:overworld', 1, 64, 1, 0, 0, NULL, '2026-05-04T12:00:00Z')
                    """);
            statement.executeUpdate("""
                    INSERT INTO leaders(id, guild_id, world_name, world_key, x, y, z, yaw, pitch, entity_uuid, created_at)
                    VALUES (2, 'miner', 'world', 'minecraft:overworld', 2, 64, 2, 0, 0, NULL, '2026-05-04T12:01:00Z')
                    """);
        }

        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            var leaders = repository.leadersByGuild("miner");
            assertThat(leaders).hasSize(1);
            assertThat(leaders.getFirst().id()).isEqualTo(2L);
            assertThat(leaders.getFirst().epicAiAgentId()).isNull();
            assertThatThrownBy(() -> repository.insertLeader(
                    "miner",
                    "world",
                    "minecraft:overworld",
                    3,
                    64,
                    3,
                    0F,
                    0F,
                    Instant.parse("2026-05-04T12:02:00Z")
            )).isInstanceOf(StorageException.class);
        } finally {
            repository.close();
        }
    }

    @Test
    void epicAiAgentAndEntityBindingsPersistTogether() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            long leaderId = repository.insertLeader(
                    "miner", "world", "minecraft:overworld",
                    1D, 64D, 1D, 0F, 0F, Instant.EPOCH);
            UUID agentId = UUID.randomUUID();
            UUID entityId = UUID.randomUUID();

            repository.updateLeaderRuntimeBinding(leaderId, agentId, entityId);

            var persisted = repository.leader(leaderId);
            assertThat(persisted.epicAiAgentId()).isEqualTo(agentId);
            assertThat(persisted.entityUuid()).isEqualTo(entityId);
        } finally {
            repository.close();
        }
    }

    @Test
    void failedRuntimeReplacementCanRestorePreviousLeaderBinding() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            long originalId = repository.insertLeader(
                    "miner", "world", "minecraft:overworld",
                    1D, 64D, 1D, 0F, 0F, Instant.EPOCH);
            UUID agentId = UUID.randomUUID();
            UUID entityId = UUID.randomUUID();
            repository.updateLeaderRuntimeBinding(originalId, agentId, entityId);

            var replacement = repository.replaceLeader(
                    "miner", "world", "minecraft:overworld",
                    9D, 70D, 9D, 90F, 0F, Instant.EPOCH.plusSeconds(60));
            repository.rollbackLeaderReplacement(replacement.leader().id(), replacement.previousLeaders());

            assertThat(repository.leadersByGuild("miner")).singleElement().satisfies(restored -> {
                assertThat(restored.id()).isEqualTo(originalId);
                assertThat(restored.epicAiAgentId()).isEqualTo(agentId);
                assertThat(restored.entityUuid()).isEqualTo(entityId);
                assertThat(restored.x()).isEqualTo(1D);
            });
        } finally {
            repository.close();
        }
    }

    @Test
    void replacingLeaderReturnsPreviousRowsAndLeavesOneActiveLeader() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            long first = repository.insertLeader(
                    "miner",
                    "world",
                    "minecraft:overworld",
                    1,
                    64,
                    1,
                    0F,
                    0F,
                    now
            );
            UUID entityUuid = UUID.randomUUID();
            repository.updateLeaderEntity(first, entityUuid);

            var replacement = repository.replaceLeader(
                    "miner",
                    "world",
                    "minecraft:overworld",
                    9,
                    70,
                    9,
                    90F,
                    0F,
                    now.plusSeconds(60)
            );

            assertThat(replacement.previousLeaders()).hasSize(1);
            assertThat(replacement.previousLeaders().getFirst().id()).isEqualTo(first);
            assertThat(replacement.previousLeaders().getFirst().entityUuid()).isEqualTo(entityUuid);
            var leaders = repository.leadersByGuild("miner");
            assertThat(leaders).containsExactly(replacement.leader());
            assertThat(leaders.getFirst().x()).isEqualTo(9D);
            assertThat(repository.leaders()).hasSize(1);
        } finally {
            repository.close();
        }
    }

    @Test
    void switchingGuildResetsProgressAndAssignmentsButKeepsKitHistory() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            UUID playerId = UUID.randomUUID();
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.joinGuild(playerId, "Sam", "miner", now);
            repository.setProgress(playerId, 500, 3, now);
            repository.recordKitClaim(playerId, "miner", "starter", now);
            repository.replaceAssignments(playerId, "miner", List.of(new TaskDefinition(
                    "stone",
                    TaskType.BREAK_BLOCK,
                    "Mine stone",
                    1,
                    10,
                    20,
                    Set.of(Material.STONE),
                    Set.of(),
                    Set.of(),
                    Set.of(),
                    Set.of()
            )), now, now.plusSeconds(60));

            repository.switchGuildReset(playerId, "Sam", "miner", "farmer", now.plusSeconds(10));

            PlayerGuildState state = repository.findPlayer(playerId);
            assertThat(state.guildId()).isEqualTo("farmer");
            assertThat(state.xp()).isZero();
            assertThat(state.level()).isEqualTo(1);
            assertThat(state.lastSwitchAt()).isEqualTo(now.plusSeconds(10));
            assertThat(repository.assignments(playerId)).isEmpty();
            assertThat(repository.kitLastClaimed(playerId, "miner", "starter")).isEqualTo(now);
        } finally {
            repository.close();
        }
    }

    @Test
    void leavingGuildClearsMembershipProgressAndAssignmentsButKeepsKitHistory() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            UUID playerId = UUID.randomUUID();
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.joinGuild(playerId, "Sam", "miner", now);
            repository.setProgress(playerId, 500, 3, now);
            repository.recordKitClaim(playerId, "miner", "starter", now);
            repository.replaceAssignments(playerId, "miner", List.of(new TaskDefinition(
                    "stone",
                    TaskType.BREAK_BLOCK,
                    "Mine stone",
                    1,
                    10,
                    20,
                    Set.of(Material.STONE),
                    Set.of(),
                    Set.of(),
                    Set.of(),
                    Set.of()
            )), now, now.plusSeconds(60));

            repository.leaveGuild(playerId, "Sam", now.plusSeconds(10));

            PlayerGuildState state = repository.findPlayer(playerId);
            assertThat(state.guildId()).isNull();
            assertThat(state.xp()).isZero();
            assertThat(state.level()).isEqualTo(1);
            assertThat(state.joinedAt()).isNull();
            assertThat(repository.assignments(playerId)).isEmpty();
            assertThat(repository.kitLastClaimed(playerId, "miner", "starter")).isEqualTo(now);
        } finally {
            repository.close();
        }
    }

    @Test
    void clearKitCooldownsRemovesOnlyCurrentGuildCooldowns() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            UUID playerId = UUID.randomUUID();
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.recordKitClaim(playerId, "miner", "starter", now);
            repository.recordKitClaim(playerId, "miner", "journeyman", now.plusSeconds(1));
            repository.recordKitClaim(playerId, "farmer", "starter", now.plusSeconds(2));

            repository.clearKitCooldowns(playerId, "miner");

            assertThat(repository.kitLastClaimed(playerId, "miner", "starter")).isNull();
            assertThat(repository.kitLastClaimed(playerId, "miner", "journeyman")).isNull();
            assertThat(repository.kitLastClaimed(playerId, "farmer", "starter")).isEqualTo(now.plusSeconds(2));
        } finally {
            repository.close();
        }
    }

    @Test
    void boostUsesAreTrackedPerGuildAndDayWithConfiguredLimit() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            UUID playerId = UUID.randomUUID();
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            LocalDate today = LocalDate.parse("2026-05-04");

            assertThat(repository.recordBoostUse(playerId, "miner", "haste", today, 2, now)).isEqualTo(1);
            assertThat(repository.recordBoostUse(playerId, "miner", "haste", today, 2, now.plusSeconds(1))).isEqualTo(2);
            assertThat(repository.recordBoostUse(playerId, "miner", "haste", today, 2, now.plusSeconds(2))).isEqualTo(-1);

            assertThat(repository.boostUses(playerId, "miner", today)).containsEntry("haste", 2);
            assertThat(repository.recordBoostUse(playerId, "miner", "haste", today.plusDays(1), 2, now.plusSeconds(3))).isEqualTo(1);
            assertThat(repository.recordBoostUse(playerId, "forester", "haste", today, 2, now.plusSeconds(4))).isEqualTo(1);
        } finally {
            repository.close();
        }
    }

    @Test
    void guildShopStockCanBeSetAndClearedPerGuild() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            Instant now = Instant.parse("2026-06-13T12:00:00Z");
            repository.addGuildStock("miner", List.of(new ItemAmount(Material.STONE, 64)), now);
            repository.addGuildPotionStock("miner", List.of(new PotionStockEntry(Material.POTION, PotionType.SWIFTNESS, 3)), now);
            repository.addGuildStock("farmer", List.of(new ItemAmount(Material.WHEAT, 32)), now);

            repository.setGuildShopStock(
                    "miner",
                    List.of(new ItemAmount(Material.COBBLESTONE, 12)),
                    List.of(new PotionStockEntry(Material.SPLASH_POTION, PotionType.HEALING, 2)),
                    now.plusSeconds(1)
            );

            assertThat(repository.guildStock("miner")).containsExactly(Map.entry(Material.COBBLESTONE, 12));
            assertThat(repository.guildPotionStock("miner"))
                    .containsExactly(new PotionStockEntry(Material.SPLASH_POTION, PotionType.HEALING, 2));
            assertThat(repository.guildStock("farmer")).containsExactly(Map.entry(Material.WHEAT, 32));

            repository.clearGuildShopStock("miner");

            assertThat(repository.guildStock("miner")).isEmpty();
            assertThat(repository.guildPotionStock("miner")).isEmpty();
            assertThat(repository.guildStock("farmer")).containsExactly(Map.entry(Material.WHEAT, 32));
        } finally {
            repository.close();
        }
    }

    @Test
    void guildWorkDonationsAreSharedPerGuildAndWork() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            Instant now = Instant.parse("2026-06-14T12:00:00Z");

            repository.addGuildWorkDonations("miner", "smeltery", List.of(
                    new ItemAmount(Material.STONE_BRICKS, 64),
                    new ItemAmount(Material.IRON_INGOT, 16)
            ), now);
            repository.addGuildWorkDonations("miner", "smeltery", List.of(new ItemAmount(Material.STONE_BRICKS, 32)), now.plusSeconds(1));
            repository.addGuildWorkDonations("miner", "ore_yard", List.of(new ItemAmount(Material.RAIL, 12)), now.plusSeconds(2));
            repository.addGuildWorkDonations("farmer", "greenhouse", List.of(new ItemAmount(Material.GLASS, 8)), now.plusSeconds(3));

            assertThat(repository.guildWorkDonations("miner", "smeltery"))
                    .containsExactlyInAnyOrderEntriesOf(Map.of(
                            Material.STONE_BRICKS, 96,
                            Material.IRON_INGOT, 16
                    ));
            assertThat(repository.guildWorkDonations("miner"))
                    .containsKeys("smeltery", "ore_yard")
                    .doesNotContainKey("greenhouse");
        } finally {
            repository.close();
        }
    }

    @Test
    void guildWorkPlacementCanOnlyBeSavedOncePerGuildAndWork() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            Instant now = Instant.parse("2026-06-14T12:00:00Z");
            UUID playerId = UUID.randomUUID();

            assertThat(repository.placeGuildWork(
                    "miner",
                    "smeltery",
                    "world",
                    "minecraft:overworld",
                    10,
                    64,
                    -5,
                    90,
                    playerId,
                    now
            )).isTrue();
            assertThat(repository.placeGuildWork(
                    "miner",
                    "smeltery",
                    "world",
                    "minecraft:overworld",
                    11,
                    64,
                    -5,
                    180,
                    playerId,
                    now.plusSeconds(1)
            )).isFalse();

            GuildWorkPlacement placement = repository.guildWorkPlacement("miner", "smeltery");
            assertThat(placement.x()).isEqualTo(10);
            assertThat(placement.rotation()).isEqualTo(90);
            assertThat(placement.placedBy()).isEqualTo(playerId);
            assertThat(repository.guildWorkPlacements("miner")).containsExactly(placement);

            repository.deleteGuildWorkPlacement("miner", "smeltery");
            assertThat(repository.guildWorkPlacement("miner", "smeltery")).isNull();
        } finally {
            repository.close();
        }
    }

    @Test
    void assignmentStreakPersistsPerGuildAndResetsWhenSwitchingGuilds() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            UUID playerId = UUID.randomUUID();
            Instant now = Instant.parse("2026-06-01T12:00:00Z");
            repository.joinGuild(playerId, "Sam", "miner", now);

            AssignmentStreak streak = repository.assignmentStreak(playerId, "miner", now)
                    .advance(LocalDate.parse("2026-06-01"), 5, now)
                    .advance(LocalDate.parse("2026-06-02"), 5, now.plusSeconds(1));
            repository.saveAssignmentStreak(streak);

            assertThat(repository.assignmentStreak(playerId, "miner", now.plusSeconds(2)).streakDays()).isEqualTo(2);

            repository.switchGuildReset(playerId, "Sam", "miner", "farmer", now.plusSeconds(3));

            assertThat(repository.assignmentStreak(playerId, "miner", now.plusSeconds(4)).streakDays()).isZero();
            assertThat(repository.assignmentStreak(playerId, "farmer", now.plusSeconds(5)).streakDays()).isZero();
        } finally {
            repository.close();
        }
    }

    @Test
    void assignmentPersistenceIncludesBiomesEnchantmentsAndPotions() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            UUID playerId = UUID.randomUUID();
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.joinGuild(playerId, "Sam", "adventurer", now);

            repository.replaceAssignments(playerId, "adventurer", List.of(new TaskDefinition(
                    "rare_biome",
                    TaskType.VISIT_BIOME,
                    "Visit a rare biome",
                    1,
                    1,
                    65,
                    Set.of(),
                    Set.of(),
                    Set.of("SPARSE_JUNGLE"),
                    Set.of("EFFICIENCY"),
                    Set.of(PotionType.SWIFTNESS)
            )), now, now.plusSeconds(60));

            var assignment = repository.assignments(playerId).getFirst();
            assertThat(assignment.id()).isPositive();
            assertThat(assignment.biomes()).containsExactly("SPARSE_JUNGLE");
            assertThat(assignment.enchantments()).containsExactly("EFFICIENCY");
            assertThat(assignment.potions()).containsExactly(PotionType.SWIFTNESS);
        } finally {
            repository.close();
        }
    }

    @Test
    void taskScoreboardPreferencePersistsAsOptionalPlayerSetting() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            UUID playerId = UUID.randomUUID();
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.getOrCreatePlayer(playerId, "Sam", now);

            assertThat(repository.taskScoreboardPreference(playerId)).isNull();

            repository.setTaskScoreboardPreference(playerId, false, now.plusSeconds(1));
            assertThat(repository.taskScoreboardPreference(playerId)).isFalse();

            repository.setTaskScoreboardPreference(playerId, true, now.plusSeconds(2));
            assertThat(repository.taskScoreboardPreference(playerId)).isTrue();
        } finally {
            repository.close();
        }
    }

    @Test
    void guildPrefixPreferencePersistsAsOptionalPlayerSetting() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            UUID playerId = UUID.randomUUID();
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.getOrCreatePlayer(playerId, "Sam", now);

            assertThat(repository.guildPrefixPreference(playerId)).isNull();

            repository.setGuildPrefixPreference(playerId, true, now.plusSeconds(1));
            assertThat(repository.guildPrefixPreference(playerId)).isTrue();

            repository.setGuildPrefixPreference(playerId, false, now.plusSeconds(2));
            assertThat(repository.guildPrefixPreference(playerId)).isFalse();
        } finally {
            repository.close();
        }
    }

    @Test
    void passivePerksPreferencePersistsAsOptionalPlayerSetting() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            UUID playerId = UUID.randomUUID();
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.getOrCreatePlayer(playerId, "Sam", now);

            assertThat(repository.passivePerksPreference(playerId)).isNull();

            repository.setPassivePerksPreference(playerId, false, now.plusSeconds(1));
            assertThat(repository.passivePerksPreference(playerId)).isFalse();

            repository.setPassivePerksPreference(playerId, true, now.plusSeconds(2));
            assertThat(repository.passivePerksPreference(playerId)).isTrue();
        } finally {
            repository.close();
        }
    }

    @Test
    void passivePerkPreferencesPersistPerGuildAndPerPerk() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            UUID playerId = UUID.randomUUID();
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.getOrCreatePlayer(playerId, "Sam", now);

            assertThat(repository.passivePerkPreference(playerId, "miner", "mining_stamina")).isNull();

            repository.setPassivePerkPreference(playerId, "miner", "mining_stamina", false, now.plusSeconds(1));
            repository.setPassivePerkPreference(playerId, "miner", "relic_mining", true, now.plusSeconds(2));
            repository.setPassivePerkPreference(playerId, "forester", "timber_harvest", false, now.plusSeconds(3));

            assertThat(repository.passivePerkPreference(playerId, "miner", "mining_stamina")).isFalse();
            assertThat(repository.passivePerkPreference(playerId, "miner", "relic_mining")).isTrue();
            assertThat(repository.passivePerkPreference(playerId, "forester", "timber_harvest")).isFalse();
            assertThat(repository.passivePerkPreferences(playerId))
                    .containsAllEntriesOf(Map.of(
                            "miner:mining_stamina", false,
                            "miner:relic_mining", true,
                            "forester:timber_harvest", false
                    ));
        } finally {
            repository.close();
        }
    }

    @Test
    void guildIdRenameMigratesPlayerAssignmentsAndKitCooldowns() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            UUID playerId = UUID.randomUUID();
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.joinGuild(playerId, "Sam", "fisher", now);
            repository.recordKitClaim(playerId, "fisher", "starter", now);
            repository.setPassivePerkPreference(playerId, "fisher", "swimming_stamina", false, now);
            repository.addGuildStock("fisher", List.of(new ItemAmount(Material.COD, 64)), now);
            repository.addGuildPotionStock("fisher", List.of(new PotionStockEntry(Material.POTION, PotionType.WATER_BREATHING, 3)), now);
            repository.replaceAssignments(playerId, "fisher", List.of(new TaskDefinition(
                    "fish",
                    TaskType.CATCH_FISH,
                    "Catch fish",
                    1,
                    10,
                    20,
                    Set.of(Material.COD),
                    Set.of(),
                    Set.of(),
                    Set.of(),
                    Set.of()
            )), now, now.plusSeconds(60));

            repository.renameGuildId("fisher", "angler");

            assertThat(repository.findPlayer(playerId).guildId()).isEqualTo("angler");
            assertThat(repository.assignments(playerId)).hasSize(1);
            assertThat(repository.kitLastClaimed(playerId, "angler", "starter")).isEqualTo(now);
            assertThat(repository.kitLastClaimed(playerId, "fisher", "starter")).isNull();
            assertThat(repository.passivePerkPreference(playerId, "angler", "swimming_stamina")).isFalse();
            assertThat(repository.passivePerkPreference(playerId, "fisher", "swimming_stamina")).isNull();
            assertThat(repository.guildStock("angler")).containsEntry(Material.COD, 64);
            assertThat(repository.guildPotionStock("angler"))
                    .containsExactly(new PotionStockEntry(Material.POTION, PotionType.WATER_BREATHING, 3));
        } finally {
            repository.close();
        }
    }

    @Test
    void guildPotionStockKeepsMaterialAndPotionTypeSeparate() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.addGuildPotionStock("alchemist", List.of(
                    new PotionStockEntry(Material.POTION, PotionType.SWIFTNESS, 2),
                    new PotionStockEntry(Material.SPLASH_POTION, PotionType.WEAKNESS, 3),
                    new PotionStockEntry(Material.POTION, PotionType.SWIFTNESS, 4)
            ), now);

            assertThat(repository.guildPotionStock("alchemist"))
                    .containsExactly(
                            new PotionStockEntry(Material.POTION, PotionType.SWIFTNESS, 6),
                            new PotionStockEntry(Material.SPLASH_POTION, PotionType.WEAKNESS, 3)
                    );

            assertThat(repository.removeGuildPotionStock("alchemist", Material.POTION, PotionType.SWIFTNESS, 4, now.plusSeconds(1))).isEqualTo(4);
            assertThat(repository.guildPotionStock("alchemist"))
                    .containsExactly(
                            new PotionStockEntry(Material.POTION, PotionType.SWIFTNESS, 2),
                            new PotionStockEntry(Material.SPLASH_POTION, PotionType.WEAKNESS, 3)
                    );
        } finally {
            repository.close();
        }
    }

    @Test
    void clearAllGuildShopStockDeletesMaterialAndPotionStock() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.addGuildStock("miner", List.of(
                    new ItemAmount(Material.COBBLESTONE, 64),
                    new ItemAmount(Material.IRON_ORE, 16)
            ), now);
            repository.addGuildStock("farmer", List.of(new ItemAmount(Material.WHEAT, 32)), now);
            repository.addGuildPotionStock("alchemist", List.of(
                    new PotionStockEntry(Material.POTION, PotionType.SWIFTNESS, 2),
                    new PotionStockEntry(Material.SPLASH_POTION, PotionType.WEAKNESS, 3)
            ), now);

            assertThat(repository.clearAllGuildShopStock().totalRows()).isEqualTo(5);

            assertThat(repository.guildStock("miner")).isEmpty();
            assertThat(repository.guildStock("farmer")).isEmpty();
            assertThat(repository.guildPotionStock("alchemist")).isEmpty();
        } finally {
            repository.close();
        }
    }

    @Test
    void guildStockAccumulatesAndCanBePurchased() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.addGuildStock("miner", List.of(
                    new ItemAmount(Material.COBBLESTONE, 64),
                    new ItemAmount(Material.COBBLESTONE, 32),
                    new ItemAmount(Material.IRON_ORE, 16)
            ), now);

            assertThat(repository.guildStock("miner"))
                    .containsEntry(Material.COBBLESTONE, 96)
                    .containsEntry(Material.IRON_ORE, 16);
            assertThat(repository.removeGuildStock("miner", Material.COBBLESTONE, 64, now.plusSeconds(1))).isEqualTo(64);
            assertThat(repository.removeGuildStock("miner", Material.COBBLESTONE, 64, now.plusSeconds(2))).isEqualTo(32);
            assertThat(repository.guildStock("miner")).doesNotContainKey(Material.COBBLESTONE);
        } finally {
            repository.close();
        }
    }

    @Test
    void guildStockCapsAtIntegerMaximum() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.addGuildStock("miner", List.of(new ItemAmount(Material.COBBLESTONE, Integer.MAX_VALUE - 5)), now);
            repository.addGuildStock("miner", List.of(new ItemAmount(Material.COBBLESTONE, 64)), now.plusSeconds(1));

            assertThat(repository.guildStock("miner"))
                    .containsEntry(Material.COBBLESTONE, Integer.MAX_VALUE);
        } finally {
            repository.close();
        }
    }

    @Test
    void guildPotionStockCapsAtIntegerMaximum() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.addGuildPotionStock("alchemist", List.of(
                    new PotionStockEntry(Material.POTION, PotionType.SWIFTNESS, Integer.MAX_VALUE - 5)
            ), now);
            repository.addGuildPotionStock("alchemist", List.of(
                    new PotionStockEntry(Material.POTION, PotionType.SWIFTNESS, 64)
            ), now.plusSeconds(1));

            assertThat(repository.guildPotionStock("alchemist"))
                    .containsExactly(new PotionStockEntry(Material.POTION, PotionType.SWIFTNESS, Integer.MAX_VALUE));
        } finally {
            repository.close();
        }
    }

    @Test
    void openingOldDatabaseAddsBiomeEnchantmentAndPotionAssignmentColumns() throws Exception {
        Class.forName("org.sqlite.JDBC");
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + new File(tempDir, "guilds.db").getAbsolutePath());
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TABLE assignments (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        player_uuid TEXT NOT NULL,
                        guild_id TEXT NOT NULL,
                        task_id TEXT NOT NULL,
                        task_type TEXT NOT NULL,
                        description TEXT NOT NULL,
                        goal INTEGER NOT NULL,
                        progress INTEGER NOT NULL DEFAULT 0,
                        xp INTEGER NOT NULL,
                        materials TEXT NOT NULL,
                        entities TEXT NOT NULL,
                        issued_at TEXT NOT NULL,
                        expires_at TEXT NOT NULL,
                        turned_in INTEGER NOT NULL DEFAULT 0
                    )
                    """);
        }

        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            UUID playerId = UUID.randomUUID();
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.joinGuild(playerId, "Sam", "adventurer", now);
            repository.replaceAssignments(playerId, "adventurer", List.of(new TaskDefinition(
                    "rare_biome",
                    TaskType.VISIT_BIOME,
                    "Visit a sparse jungle",
                    1,
                    1,
                    65,
                    Set.of(),
                    Set.of(),
                    Set.of("SPARSE_JUNGLE"),
                    Set.of("EFFICIENCY"),
                    Set.of(PotionType.WATER_BREATHING)
            )), now, now.plusSeconds(60));

            var assignment = repository.assignments(playerId).getFirst();
            assertThat(assignment.biomes()).containsExactly("SPARSE_JUNGLE");
            assertThat(assignment.enchantments()).containsExactly("EFFICIENCY");
            assertThat(assignment.potions()).containsExactly(PotionType.WATER_BREATHING);
        } finally {
            repository.close();
        }
    }
}
