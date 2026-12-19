package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Covers {@link HelGuildsDatabaseImport} through {@link GuildRepository}'s import entry points:
 * a source database built with the HELGuilds {@code 449dce2} DDL is copied into a freshly opened
 * {@code guilds.db}, and every refusal is checked to leave the target unwritten. Handled-world
 * bookkeeping from startup is preserved without being mistaken for gameplay; unknown populated
 * tables, actual target progress and a prior import still refuse the transaction. The preview
 * retains the complete legacy leader provenance and refuses ambiguous recorded identities.
 */
class HelGuildsDatabaseImportTest {
    private static final Instant IMPORTED_AT = Instant.parse("2026-10-22T12:00:00Z");
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID MANNEQUIN = UUID.fromString("00000000-0000-0000-0000-0000000000aa");

    @TempDir
    Path tempDir;

    private Path source;
    private Path targetFolder;
    private GuildRepository repository;

    @BeforeEach
    void setUp() throws Exception {
        source = tempDir.resolve("HELGuilds").resolve("helguilds.db");
        Files.createDirectories(source.getParent());
        targetFolder = tempDir.resolve("EpicAI-Guilds");
        repository = new GuildRepository();
        repository.open(targetFolder.toFile());
    }

    @AfterEach
    void tearDown() {
        repository.close();
    }

    @Test
    void importsEveryTableKeepingKeysAndDroppingMannequinIds() throws Exception {
        createSource(true);
        populateSource();

        assertThat(repository.helGuildsImportRecorded()).isFalse();

        HelGuildsImportReport report = repository.importHelGuilds(source, IMPORTED_AT);

        assertThat(report.applied()).isTrue();
        assertThat(repository.helGuildsImportRecorded()).isTrue();
        assertThat(report.blockers()).isEmpty();
        assertThat(report.sourceRows()).containsOnlyKeys(HelGuildsDatabaseImport.TABLES.keySet());
        assertThat(report.sourceRows().keySet()).containsExactlyElementsOf(HelGuildsDatabaseImport.TABLES.keySet());
        assertThat(report.sourceRows().values()).allMatch(rows -> rows == 1L);
        assertThat(report.legacyLeaders()).containsExactly(new HelGuildsImportReport.LegacyLeader(
                7L, "miner", "world", "minecraft:overworld", 1.5, 64, -3.5, Optional.of(MANNEQUIN)));
        try (Connection target = targetConnection()) {
            for (String table : HelGuildsDatabaseImport.TABLES.keySet()) {
                assertThat(count(target, table)).as(table).isEqualTo(1L);
            }
            try (Statement statement = target.createStatement();
                 ResultSet leader = statement.executeQuery(
                         "SELECT id, guild_id, entity_uuid, epic_ai_agent_id FROM leaders")) {
                assertThat(leader.next()).isTrue();
                assertThat(leader.getLong("id")).isEqualTo(7L);
                assertThat(leader.getString("guild_id")).isEqualTo("miner");
                assertThat(leader.getString("entity_uuid")).isNull();
                assertThat(leader.getString("epic_ai_agent_id")).isNull();
            }
            assertThat(text(target, "SELECT guild_id FROM players WHERE player_uuid = '" + PLAYER + "'"))
                    .isEqualTo("miner");
            assertThat(text(target, "SELECT CAST(seq AS TEXT) FROM sqlite_sequence WHERE name = 'assignments'"))
                    .isEqualTo("42");
            assertThat(text(target, "SELECT imported_at FROM helguilds_import")).isEqualTo(IMPORTED_AT.toString());
        }
        assertThat(repository.leadersByGuild("miner")).singleElement()
                .satisfies(leader -> assertThat(leader.id()).isEqualTo(7L));
    }

    @Test
    void previewAndImportIdentifyEveryOriginalLeaderAcrossWorldsIncludingAnUnrecordedBody() throws Exception {
        createSource(true);
        try (Connection connection = sourceConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                    WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i + 1 FROM seq WHERE i < 11)
                    INSERT INTO leaders SELECT i, 'guild' || i, 'world' || i, 'test:world' || i,
                    i + 0.5, 65, -i, 0, 0,
                    CASE WHEN i > 1 THEN printf('00000000-0000-0000-0000-%012x', i) END, '2026-11-17T12:00:00Z'
                    FROM seq
                    """);
        }

        var preview = repository.inspectHelGuildsImport(source);
        assertThat(preview.ready()).isTrue();
        assertThat(preview.legacyLeaders()).hasSize(11);
        assertThat(preview.legacyLeaders().getFirst().entityId()).isEmpty();
        assertThat(preview.legacyLeaders().getLast()).isEqualTo(new HelGuildsImportReport.LegacyLeader(
                11, "guild11", "world11", "test:world11", 11.5, 65, -11,
                Optional.of(UUID.fromString("00000000-0000-0000-0000-00000000000b"))));
        var imported = repository.importHelGuilds(source, IMPORTED_AT);
        assertThat(imported.applied()).isTrue();
        assertThat(imported.legacyLeaders()).isEqualTo(preview.legacyLeaders());
    }

    @Test
    void ambiguousLegacyEntityRefusesPreviewAndTheWholeImport() throws Exception {
        createSource(true);
        populateSource();
        try (Connection connection = sourceConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                    INSERT INTO leaders SELECT 8, 'builder', world_name, world_key, x, y, z, yaw, pitch,
                    upper(entity_uuid), created_at FROM leaders WHERE id = 7
                    """);
        }

        var preview = repository.inspectHelGuildsImport(source);
        assertThat(preview.blockers()).containsExactly("source leaders #7 and #8 share entity " + MANNEQUIN);
        assertThat(repository.importHelGuilds(source, IMPORTED_AT).blockers()).isEqualTo(preview.blockers());
        assertThat(repository.helGuildsImportRecorded()).isFalse();
        try (Connection target = targetConnection()) {
            assertThat(count(target, "players")).isZero();
            assertThat(count(target, "leaders")).isZero();
        }
    }

    @Test
    void shortenedUuidCannotNameALegacyBody() throws Exception {
        createSource(true);
        populateSource();
        try (Connection connection = sourceConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE leaders SET entity_uuid = '0-0-0-0-aa'");
        }
        assertThat(repository.importHelGuilds(source, IMPORTED_AT).blockers())
                .containsExactly("source leader #7 has a noncanonical entity id 0-0-0-0-aa");
        assertThat(repository.helGuildsImportRecorded()).isFalse();
    }

    @Test
    void inspectionWritesNothingAndAFreshTargetHasNoBlockers() throws Exception {
        createSource(true);
        populateSource();

        HelGuildsImportReport report = repository.inspectHelGuildsImport(source);

        assertThat(report.ready()).isTrue();
        assertThat(report.applied()).isFalse();
        assertThat(report.totalSourceRows()).isEqualTo(HelGuildsDatabaseImport.TABLES.size());
        try (Connection target = targetConnection()) {
            assertThat(count(target, "players")).isZero();
            assertThat(tableExists(target, HelGuildsDatabaseImport.MARKER_TABLE)).isFalse();
        }
    }

    @Test
    void startupWorldReplacementBookkeepingDoesNotBlockAnOtherwiseEmptyTarget() throws Exception {
        createSource(true);
        populateSource();
        UUID previousWorld = UUID.fromString("00000000-0000-0000-0000-0000000000bb");
        repository.clearWorldBoundData("minecraft:overworld", Set.of(previousWorld), IMPORTED_AT);

        HelGuildsImportReport preview = repository.inspectHelGuildsImport(source);
        assertThat(preview.blockers()).isEmpty();
        assertThat(preview.ready()).isTrue();
        HelGuildsImportReport applied = repository.importHelGuilds(source, IMPORTED_AT);

        assertThat(applied.applied()).isTrue();
        assertThat(repository.handledWorldReplacements()).containsEntry("minecraft:overworld", Set.of(previousWorld));
        assertThat(repository.inspectHelGuildsImport(source).blockers())
                .anyMatch(blocker -> blocker.contains("already imported"));
    }

    @Test
    void secondImportIsRefused() throws Exception {
        createSource(true);
        populateSource();
        assertThat(repository.importHelGuilds(source, IMPORTED_AT).applied()).isTrue();

        HelGuildsImportReport again = repository.importHelGuilds(source, IMPORTED_AT.plusSeconds(60));

        assertThat(again.applied()).isFalse();
        assertThat(again.blockers()).anyMatch(blocker -> blocker.contains("already imported at " + IMPORTED_AT));
        try (Connection target = targetConnection()) {
            assertThat(count(target, "players")).isEqualTo(1L);
        }
    }

    @Test
    void replacesUntouchedPlayerRowsAndKeepsOthers() throws Exception {
        createSource(true);
        populateSource();
        UUID bystander = UUID.fromString("00000000-0000-0000-0000-000000000002");
        repository.getOrCreatePlayer(PLAYER, "FirstJoin", IMPORTED_AT);
        repository.getOrCreatePlayer(bystander, "Bystander", IMPORTED_AT);

        HelGuildsImportReport report = repository.importHelGuilds(source, IMPORTED_AT);

        assertThat(report.applied()).isTrue();
        try (Connection target = targetConnection()) {
            assertThat(count(target, "players")).isEqualTo(2L);
            assertThat(text(target, "SELECT player_name FROM players WHERE player_uuid = '" + PLAYER + "'"))
                    .isEqualTo("Steve");
            assertThat(text(target, "SELECT player_name FROM players WHERE player_uuid = '" + bystander + "'"))
                    .isEqualTo("Bystander");
        }
    }

    @Test
    void refusesATargetWithGuildProgressOrOtherRows() throws Exception {
        createSource(true);
        populateSource();
        repository.clearWorldBoundData("minecraft:overworld", Set.of(UUID.randomUUID()), IMPORTED_AT);
        repository.getOrCreatePlayer(PLAYER, "Steve", IMPORTED_AT);
        try (Connection target = targetConnection(); Statement statement = target.createStatement()) {
            statement.executeUpdate("UPDATE players SET guild_id = 'farmer'");
            statement.executeUpdate("""
                    INSERT INTO guild_stock(guild_id, material, amount, updated_at)
                    VALUES ('farmer', 'WHEAT', 3, '2026-10-22T00:00:00Z')
                    """);
        }

        HelGuildsImportReport report = repository.importHelGuilds(source, IMPORTED_AT);

        assertThat(report.applied()).isFalse();
        assertThat(report.blockers())
                .anyMatch(blocker -> blocker.contains("1 player(s) with guild progress"))
                .anyMatch(blocker -> blocker.contains("guild_stock already holds 1 row(s)"));
        try (Connection target = targetConnection()) {
            assertThat(count(target, "leaders")).isZero();
            assertThat(text(target, "SELECT guild_id FROM players")).isEqualTo("farmer");
        }
    }

    @Test
    void onlyRecognizedStartupBookkeepingIsExemptFromTheTargetGuard() throws Exception {
        createSource(true);
        populateSource();
        repository.clearWorldBoundData("minecraft:overworld", Set.of(UUID.randomUUID()), IMPORTED_AT);
        try (Connection target = targetConnection(); Statement statement = target.createStatement()) {
            statement.executeUpdate("CREATE TABLE unknown_bookkeeping (value TEXT)");
            statement.executeUpdate("INSERT INTO unknown_bookkeeping VALUES ('keep')");
        }

        HelGuildsImportReport report = repository.importHelGuilds(source, IMPORTED_AT);

        assertThat(report.applied()).isFalse();
        assertThat(report.blockers()).anyMatch(blocker -> blocker.contains("unknown_bookkeeping"));
        assertThat(repository.helGuildsImportRecorded()).isFalse();
        try (Connection target = targetConnection()) {
            assertThat(count(target, "players")).isZero();
            assertThat(text(target, "SELECT value FROM unknown_bookkeeping")).isEqualTo("keep");
        }
    }

    @Test
    void refusesAMissingSource() {
        HelGuildsImportReport report = repository.importHelGuilds(source, IMPORTED_AT);

        assertThat(report.applied()).isFalse();
        assertThat(report.blockers()).singleElement().asString().contains("not found");
    }

    @Test
    void refusesASourceWithDataOutsideTheKnownSchemaOrMissingColumns() throws Exception {
        createSource(true);
        populateSource();
        try (Connection connection = sourceConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE atomic_benefit_receipts (operation_id TEXT PRIMARY KEY)");
            statement.executeUpdate("INSERT INTO atomic_benefit_receipts VALUES ('op-1')");
            statement.executeUpdate("CREATE TABLE empty_extra (id INTEGER)");
            statement.executeUpdate("ALTER TABLE kit_cooldowns RENAME COLUMN last_claimed_at TO claimed_at");
        }

        HelGuildsImportReport report = repository.inspectHelGuildsImport(source);

        assertThat(report.blockers())
                .anyMatch(blocker -> blocker.contains("atomic_benefit_receipts holds 1 row(s)"))
                .anyMatch(blocker -> blocker.contains("kit_cooldowns lacks columns last_claimed_at"))
                .noneMatch(blocker -> blocker.contains("empty_extra"));
    }

    @Test
    void failedInsertRollsBackTheWholeImport() throws Exception {
        createSource(false);
        populateSource();
        try (Connection connection = sourceConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                    INSERT INTO leaders(id, guild_id, world_name, world_key, x, y, z, yaw, pitch, entity_uuid, created_at)
                    VALUES (8, 'miner', 'world', 'minecraft:overworld', 2, 64, 2, 0, 0, NULL, '2026-07-01T00:00:00Z')
                    """);
        }

        assertThatThrownBy(() -> repository.importHelGuilds(source, IMPORTED_AT))
                .isInstanceOf(StorageException.class);

        try (Connection target = targetConnection()) {
            for (String table : HelGuildsDatabaseImport.TABLES.keySet()) {
                assertThat(count(target, table)).as(table).isZero();
            }
            assertThat(tableExists(target, HelGuildsDatabaseImport.MARKER_TABLE)).isFalse();
        }
        assertThat(repository.helGuildsImportRecorded()).isFalse();
        assertThat(repository.inspectHelGuildsImport(source).blockers())
                .noneMatch(blocker -> blocker.contains("guilds.db"));
    }

    private void createSource(boolean uniqueLeaderPerGuild) throws Exception {
        // The same versioned v1 DDL generates the operator's isolated live-rehearsal fixture.
        String schema = Files.readAllLines(Path.of("acceptance/fixtures/helguilds-v1-schema.sql")).stream()
                .filter(line -> !line.stripLeading().startsWith("--"))
                .collect(Collectors.joining("\n"));
        try (Connection connection = sourceConnection(); Statement statement = connection.createStatement()) {
            for (String sql : schema.split(";")) {
                if (!sql.isBlank()) {
                    statement.executeUpdate(sql);
                }
            }
            if (!uniqueLeaderPerGuild) {
                statement.executeUpdate("DROP INDEX idx_leaders_guild_id");
            }
        }
    }

    private void populateSource() throws SQLException {
        String at = "'2026-07-01T00:00:00Z'";
        String player = "'" + PLAYER + "'";
        try (Connection connection = sourceConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO players VALUES (" + player + ", 'Steve', 'miner', 120, 3, " + at
                    + ", " + at + ", NULL, 1, 0, 1)");
            statement.executeUpdate("INSERT INTO assignments VALUES (42, " + player + ", 'miner', 'mine_stone', "
                    + "'BREAK_BLOCK', 'Mine stone', 64, 10, 25, 'STONE', '', '', '', '', " + at + ", " + at + ", 0)");
            statement.executeUpdate("INSERT INTO assignment_streaks VALUES (" + player + ", 'miner', 2, '2026-06-30', "
                    + at + ")");
            statement.executeUpdate("INSERT INTO kit_cooldowns VALUES (" + player + ", 'miner', 'starter', " + at + ")");
            statement.executeUpdate("INSERT INTO boost_uses VALUES (" + player + ", 'miner', 'haste', '2026-07-01', 1, "
                    + at + ")");
            statement.executeUpdate("INSERT INTO passive_perk_preferences VALUES (" + player + ", 'miner', 'night_vision', "
                    + "0, " + at + ")");
            statement.executeUpdate("INSERT INTO leaders VALUES (7, 'miner', 'world', 'minecraft:overworld', 1.5, 64, "
                    + "-3.5, 90, 0, '" + MANNEQUIN + "', " + at + ")");
            statement.executeUpdate("INSERT INTO switch_audit VALUES (3, " + player + ", NULL, 'miner', " + at + ")");
            statement.executeUpdate("INSERT INTO guild_stock VALUES ('miner', 'IRON_INGOT', 12, " + at + ")");
            statement.executeUpdate("INSERT INTO guild_potion_stock VALUES ('alchemist', 'POTION', 'SWIFTNESS', 2, "
                    + at + ")");
            statement.executeUpdate("INSERT INTO guild_work_donations VALUES ('builder', 'hall', 'OAK_LOG', 30, "
                    + at + ")");
            statement.executeUpdate("INSERT INTO guild_work_placements VALUES ('builder', 'hall', 'world', "
                    + "'minecraft:overworld', 10, 64, 10, 90, " + player + ", " + at + ")");
        }
    }

    private Connection sourceConnection() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + source.toAbsolutePath());
    }

    private Connection targetConnection() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + new File(targetFolder.toFile(), "guilds.db").getAbsolutePath());
    }

    private static long count(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            return rows.next() ? rows.getLong(1) : 0L;
        }
    }

    private static String text(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            return rows.next() ? rows.getString(1) : null;
        }
    }

    private static boolean tableExists(Connection connection, String table) throws SQLException {
        return text(connection, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = '" + table + "'") != null;
    }
}
