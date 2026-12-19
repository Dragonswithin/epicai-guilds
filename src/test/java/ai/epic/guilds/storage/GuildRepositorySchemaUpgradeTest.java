package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuildRepositorySchemaUpgradeTest {
    @TempDir
    File tempDir;

    @Test
    void openUpgradesExistingAtomicAmbiguityAndMembershipAuxiliarySchema() throws Exception {
        Class.forName("org.sqlite.JDBC");
        File database = new File(tempDir, "guilds.db");
        UUID playerId = UUID.randomUUID();
        UUID atomicOperationId = UUID.randomUUID();
        UUID membershipOperationId = UUID.randomUUID();

        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + database.getAbsolutePath());
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TABLE atomic_benefit_receipts (
                        operation_id TEXT PRIMARY KEY,
                        player_sequence INTEGER NOT NULL CHECK (player_sequence > 0),
                        kind TEXT NOT NULL,
                        state TEXT NOT NULL,
                        player_uuid TEXT NOT NULL,
                        guild_id TEXT NOT NULL,
                        subject TEXT NOT NULL,
                        variant TEXT,
                        request_fingerprint TEXT NOT NULL,
                        payload BLOB NOT NULL,
                        required_level INTEGER NOT NULL DEFAULT 0,
                        kit_cooldown_seconds INTEGER NOT NULL DEFAULT 0,
                        boost_date TEXT,
                        boost_max_uses INTEGER NOT NULL DEFAULT 0,
                        shop_quantity INTEGER NOT NULL DEFAULT 0,
                        shop_price INTEGER NOT NULL DEFAULT 0,
                        shop_currency TEXT,
                        result_count INTEGER,
                        prepared_at TEXT NOT NULL,
                        applying_at TEXT,
                        applied_at TEXT,
                        committed_at TEXT,
                        recovering_at TEXT,
                        settled_at TEXT,
                        cancelled_at TEXT,
                        UNIQUE (player_uuid, player_sequence)
                    )
                    """);
            statement.executeUpdate("""
                    INSERT INTO atomic_benefit_receipts(
                        operation_id, player_sequence, kind, state, player_uuid, guild_id,
                        subject, variant, request_fingerprint, payload, required_level,
                        kit_cooldown_seconds, boost_max_uses, shop_quantity, shop_price,
                        prepared_at
                    ) VALUES (
                        '%s', 1, 'KIT_CLAIM', 'PREPARED', '%s', 'miner',
                        'starter', 'default', 'legacy-fingerprint', X'01020304', 2,
                        3600, 0, 0, 0, '2026-07-13T20:00:00Z'
                    )
                    """.formatted(atomicOperationId, playerId));
            statement.executeUpdate("""
                    CREATE TABLE membership_operations (
                        operation_id TEXT PRIMARY KEY,
                        player_uuid TEXT NOT NULL,
                        request_fingerprint TEXT NOT NULL,
                        action TEXT NOT NULL,
                        outcome TEXT NOT NULL,
                        result_player_name TEXT,
                        result_guild_id TEXT,
                        result_guild_xp INTEGER,
                        result_level INTEGER,
                        result_joined_at TEXT,
                        result_updated_at TEXT,
                        result_last_switch_at TEXT,
                        created_at TEXT NOT NULL
                    )
                    """);
            statement.executeUpdate("""
                    INSERT INTO membership_operations(
                        operation_id, player_uuid, request_fingerprint, action, outcome,
                        created_at
                    ) VALUES ('%s', '%s', 'legacy-membership', 'JOIN', 'APPLIED',
                              '2026-07-13T20:00:00Z')
                    """.formatted(membershipOperationId, playerId));
        }

        try (GuildRepository repository = new GuildRepository()) {
            repository.open(tempDir);
        }

        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + database.getAbsolutePath());
             Statement statement = connection.createStatement()) {
            assertThat(columns(connection, "atomic_benefit_receipts"))
                    .contains("player_data_ambiguous");
            assertThat(columns(connection, "membership_operations"))
                    .contains(
                            "result_auxiliary_recorded",
                            "result_streak_present",
                            "result_streak_guild_id",
                            "result_streak_value",
                            "result_streak_last_completion_date",
                            "result_streak_updated_at"
                    );
            assertThat(columns(connection, "membership_operation_kit_cooldowns"))
                    .containsExactlyInAnyOrder("operation_id", "kit_id", "last_claimed_at");

            try (ResultSet resultSet = statement.executeQuery("""
                    SELECT player_data_ambiguous
                    FROM atomic_benefit_receipts
                    WHERE operation_id = '%s'
                    """.formatted(atomicOperationId))) {
                assertThat(resultSet.next()).isTrue();
                assertThat(resultSet.getInt("player_data_ambiguous")).isZero();
            }
            try (ResultSet resultSet = statement.executeQuery("""
                    SELECT result_auxiliary_recorded, result_streak_present
                    FROM membership_operations
                    WHERE operation_id = '%s'
                    """.formatted(membershipOperationId))) {
                assertThat(resultSet.next()).isTrue();
                assertThat(resultSet.getInt("result_auxiliary_recorded")).isZero();
                assertThat(resultSet.getInt("result_streak_present")).isZero();
            }
            try (ResultSet resultSet = statement.executeQuery("""
                    SELECT sql
                    FROM sqlite_master
                    WHERE type = 'index'
                      AND name = 'idx_atomic_benefit_receipts_active_player'
                    """)) {
                assertThat(resultSet.next()).isTrue();
                assertThat(resultSet.getString("sql"))
                        .contains("state = 'COMMITTED' AND player_data_ambiguous = 1");
            }
        }
    }

    private Set<String> columns(Connection connection, String table) throws SQLException {
        Set<String> columns = new LinkedHashSet<>();
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (resultSet.next()) {
                columns.add(resultSet.getString("name"));
            }
        }
        return columns;
    }
}
