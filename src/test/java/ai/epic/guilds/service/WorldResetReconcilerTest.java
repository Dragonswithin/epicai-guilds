package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.core.api.ApiOutcome;
import ai.epic.core.api.ApiResult;
import ai.epic.core.api.world.WorldIdentity;
import ai.epic.core.api.world.WorldIdentityService;
import ai.epic.core.api.world.WorldReplacement;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.storage.GuildRepository;
import ai.epic.guilds.storage.WorldBoundClear;
import java.io.File;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Covers {@link WorldResetReconciler} over a real {@code guilds.db}: an empty replacement list
 * clears nothing; a replacement Guilds has not handled, a missing marker included, clears exactly
 * that world's leader rows and Guild Works placements with one WARN block of counts, while other
 * worlds' rows, every player-bound record and the shop stock stay; a handled replacement is never
 * handled twice and another one clears again, recognised by its previous world id even when Core's
 * generations began again; 1dbe2cf's generation marker is carried over so that nothing it handled
 * is cleared again; and a failed read of Core's list stops the enable.
 */
class WorldResetReconcilerTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final Instant NOW = Instant.parse("2026-11-15T15:00:00Z");

    @TempDir
    File tempDir;

    private GuildRepository repository;
    private final List<String> warnings = new ArrayList<>();
    private final Logger logger = Logger.getAnonymousLogger();

    @BeforeEach
    void setUp() {
        repository = new GuildRepository();
        repository.open(tempDir);
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                warnings.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
    }

    @AfterEach
    void tearDown() {
        repository.close();
    }

    @Test
    void anEmptyReplacementListClearsNothing() {
        seedRows();

        assertThat(WorldResetReconciler.reconcile(worlds(), repository, logger, NOW)).isEmpty();

        assertThat(warnings).isEmpty();
        assertThat(repository.handledWorldReplacements()).isEmpty();
        assertThat(repository.leaders()).hasSize(2);
        assertThat(repository.guildWorkPlacements("miner")).hasSize(2);
    }

    @Test
    void anUnhandledReplacementClearsExactlyThatWorldsLeadersAndPlacements() {
        seedRows();
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(600));
        repository.setProgress(playerId, 250, 2, NOW.minusSeconds(300));
        repository.addGuildStock("miner", List.of(new ItemAmount(Material.COBBLESTONE, 320)), NOW.minusSeconds(200));

        // No marker yet: the first start of this feature after a reset still clears.
        List<WorldBoundClear> cleared = WorldResetReconciler.reconcile(
                worlds(replacement(OVERWORLD, 2)), repository, logger, NOW);

        assertThat(cleared).containsExactly(new WorldBoundClear(OVERWORLD, 1, 1));
        assertThat(repository.leaders()).singleElement()
                .satisfies(leader -> assertThat(leader.worldKey()).isEqualTo(NETHER));
        assertThat(repository.guildWorkPlacements("miner")).singleElement()
                .satisfies(placement -> assertThat(placement.worldKey()).isEqualTo(NETHER));
        assertThat(repository.handledWorldReplacements()).containsOnlyKeys(OVERWORLD)
                .containsEntry(OVERWORLD, java.util.Set.of(previousId(OVERWORLD, 2)));
        assertThat(repository.findPlayer(playerId).guildId()).isEqualTo("miner");
        assertThat(repository.findPlayer(playerId).xp()).isEqualTo(250);
        assertThat(repository.guildStock("miner")).containsEntry(Material.COBBLESTONE, 320);
        assertThat(warnings).singleElement().asString()
                .contains("minecraft:overworld: 1 guild leader(s), 1 Guild Works placement(s)")
                .doesNotContain("the_nether");
    }

    @Test
    void aHandledReplacementIsNeverHandledTwiceAndAnotherOneClearsAgain() {
        seedRows();
        WorldResetReconciler.reconcile(worlds(replacement(OVERWORLD, 2)), repository, logger, NOW);
        repository.insertLeader("miner", "world", OVERWORLD, 11.5, 64, 11.5, 0F, 0F, NOW.plusSeconds(30));

        assertThat(WorldResetReconciler.reconcile(
                worlds(replacement(OVERWORLD, 2)), repository, logger, NOW.plusSeconds(60))).isEmpty();
        assertThat(repository.leaders()).hasSize(2);

        List<WorldBoundClear> again = WorldResetReconciler.reconcile(
                worlds(replacement(OVERWORLD, 2), replacement(OVERWORLD, 3)), repository, logger, NOW.plusSeconds(120));
        assertThat(again).containsExactly(new WorldBoundClear(OVERWORLD, 1, 0));
        assertThat(repository.handledWorldReplacements())
                .containsEntry(OVERWORLD, java.util.Set.of(previousId(OVERWORLD, 2), previousId(OVERWORLD, 3)));
        assertThat(warnings).hasSize(2);
    }

    @Test
    void aReplacementIsRecognisedByItsWorldIdEvenIfCoresGenerationsBeganAgain() {
        seedRows();
        WorldResetReconciler.reconcile(worlds(replacement(OVERWORLD, 2)), repository, logger, NOW);
        repository.insertLeader("miner", "world", OVERWORLD, 11.5, 64, 11.5, 0F, 0F, NOW.plusSeconds(30));

        // Core's record was lost and a real later replacement comes back at generation 2 again,
        // with a previous id Guilds has never handled: it is still cleared.
        WorldReplacement later = new WorldReplacement(OVERWORLD, UUID.randomUUID(), Optional.of(UUID.randomUUID()), 2,
                NOW.plusSeconds(90));
        assertThat(WorldResetReconciler.reconcile(worlds(later), repository, logger, NOW.plusSeconds(120)))
                .containsExactly(new WorldBoundClear(OVERWORLD, 1, 0));
    }

    @Test
    void theOldGenerationMarkerIsCarriedOverAndClearsNothingItHadHandled() throws Exception {
        try (java.sql.Connection connection = java.sql.DriverManager.getConnection(
                "jdbc:sqlite:" + new File(tempDir, "guilds.db").getAbsolutePath());
             java.sql.Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE world_replacements_handled (world_key TEXT PRIMARY KEY,"
                    + " generation INTEGER NOT NULL, handled_at TEXT NOT NULL)");
            statement.executeUpdate("INSERT INTO world_replacements_handled VALUES ('" + OVERWORLD
                    + "', 2, '2026-11-15T15:06:55Z')");
        }
        repository.insertLeader("miner", "world", OVERWORLD, 10.5, 64, 10.5, 0F, 0F, NOW.minusSeconds(60));

        List<WorldBoundClear> cleared = WorldResetReconciler.reconcile(
                worlds(replacement(OVERWORLD, 2), replacement(NETHER, 2)), repository, logger, NOW);

        assertThat(cleared).as("the overworld's handled replacement is not handled again")
                .containsExactly(new WorldBoundClear(NETHER, 0, 0));
        assertThat(repository.leaders()).singleElement()
                .satisfies(leader -> assertThat(leader.worldKey()).isEqualTo(OVERWORLD));
        assertThat(repository.handledWorldReplacements())
                .containsEntry(OVERWORLD, java.util.Set.of(previousId(OVERWORLD, 2)))
                .containsEntry(NETHER, java.util.Set.of(previousId(NETHER, 2)));
        assertThat(repository.legacyHandledWorldGenerations()).as("the old table is gone").isEmpty();

        // A later replacement the old marker never covered still clears.
        assertThat(WorldResetReconciler.reconcile(
                worlds(replacement(OVERWORLD, 2), replacement(OVERWORLD, 3)), repository, logger, NOW.plusSeconds(60)))
                .containsExactly(new WorldBoundClear(OVERWORLD, 1, 0));
    }

    @Test
    void aFailedReplacementReadStopsTheEnable() {
        WorldIdentityService unavailable = new FixedWorlds(
                ApiResult.failure(ApiOutcome.UNAVAILABLE, "worlds_unavailable", "not ready"));

        assertThatThrownBy(() -> WorldResetReconciler.reconcile(unavailable, repository, logger, NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("worlds_unavailable");
    }

    @Test
    void aReplacementIsUnhandledUntilItsPreviousIdIsMarked() {
        UUID id = UUID.randomUUID();
        assertThat(WorldResetReconciler.unhandled(null, id)).isTrue();
        assertThat(WorldResetReconciler.unhandled(java.util.Set.of(UUID.randomUUID()), id)).isTrue();
        assertThat(WorldResetReconciler.unhandled(java.util.Set.of(id), id)).isFalse();
    }

    private void seedRows() {
        repository.insertLeader("miner", "world", OVERWORLD, 10.5, 64, 10.5, 0F, 0F, NOW.minusSeconds(900));
        repository.insertLeader("farmer", "world_nether", NETHER, 20.5, 70, 20.5, 0F, 0F, NOW.minusSeconds(900));
        repository.placeGuildWork("miner", "ore-yard", "world", OVERWORLD, 1, 64, 1, 0, null, NOW.minusSeconds(800));
        repository.placeGuildWork("miner", "smeltery", "world_nether", NETHER, 2, 70, 2, 0, null, NOW.minusSeconds(800));
    }

    private static UUID previousId(String worldKey, long generation) {
        return UUID.nameUUIDFromBytes((worldKey + (generation - 1)).getBytes());
    }

    private static WorldReplacement replacement(String worldKey, long generation) {
        return new WorldReplacement(worldKey, previousId(worldKey, generation),
                Optional.of(UUID.nameUUIDFromBytes((worldKey + generation).getBytes())), generation,
                NOW.minusSeconds(60));
    }

    private static WorldIdentityService worlds(WorldReplacement... replacements) {
        return new FixedWorlds(ApiResult.success(List.of(replacements)));
    }

    private record FixedWorlds(ApiResult<List<WorldReplacement>> replacements) implements WorldIdentityService {
        @Override
        public ApiResult<List<WorldIdentity>> identities() {
            return ApiResult.success(List.of());
        }

        @Override
        public ApiResult<WorldIdentity> identity(String worldKey) {
            return ApiResult.failure(ApiOutcome.NOT_FOUND, "not_used", "not used by Guilds");
        }
    }
}
