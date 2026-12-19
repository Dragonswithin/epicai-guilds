package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.storage.GuildRepository;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runs the reader against the real schema, beside a second connection as the live plugin is. */
class GuildsDatabaseReaderTest {
    private static final UUID PLAYER = UUID.fromString("AAAAAAAA-0000-0000-0000-000000000001");
    private static final UUID OTHER = UUID.fromString("BBBBBBBB-0000-0000-0000-000000000002");

    @TempDir
    Path dataFolder;

    private GuildRepository repository;
    private Connection writer;
    private GuildsDatabaseReader reader;

    @BeforeEach
    void setUp() throws Exception {
        repository = new GuildRepository();
        repository.open(dataFolder.toFile());
        writer = DriverManager.getConnection("jdbc:sqlite:" + database());
        update("INSERT INTO players(player_uuid, player_name, guild_id, guild_xp, level, updated_at)"
                + " VALUES ('" + PLAYER + "', 'Fixture', 'miner', 40, 2, 'now')");
        update("INSERT INTO players(player_uuid, player_name, guild_xp, level, updated_at)"
                + " VALUES ('" + OTHER + "', 'Other', 9, 1, 'now')");
        update("INSERT INTO guild_stock(guild_id, material, amount, updated_at)"
                + " VALUES ('miner', 'STONE', 8, 'now')");
        update("INSERT INTO kit_package_unpack_receipts(operation_id, player_uuid, state,"
                + " request_fingerprint, original_snapshot, planned_snapshot, prepared_at)"
                + " VALUES ('op-1', '" + PLAYER + "', 'PREPARED', 'print', x'0102', x'0304', 'now')");
        update("INSERT INTO kit_package_unpack_receipts(operation_id, player_uuid, state,"
                + " request_fingerprint, original_snapshot, planned_snapshot, prepared_at)"
                + " VALUES ('op-2', '" + OTHER + "', 'PREPARED', 'print', x'01', x'02', 'now')");
        reader = GuildsDatabaseReader.open(database());
    }

    @AfterEach
    void tearDown() throws Exception {
        reader.close();
        writer.close();
        repository.close();
    }

    @Test
    void readsOnlyTheFixturePlayerAndEveryGuildsStock() throws Exception {
        GuildsDatabaseView.Read read = reader.read(PLAYER);

        assertThat(read.tables().get("players")).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("guild_id", "miner"));
        assertThat(read.tables().get("kit_package_unpack_receipts")).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("operation_id", "op-1"));
        assertThat(read.tables().get("guild_stock")).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("amount", 8));
    }

    @Test
    void everyNamedTableExistsInTheRealSchema() throws Exception {
        assertThat(reader.read(PLAYER).tables().keySet()).containsExactlyInAnyOrder(
                "players", "assignments", "assignment_streaks", "kit_cooldowns", "boost_uses",
                "paid_membership_receipts", "assignment_turn_in_receipts",
                "atomic_benefit_receipts", "kit_package_unpack_receipts",
                "paid_membership_receipt_debits", "paid_membership_receipt_stock",
                "assignment_turn_in_receipt_deliveries",
                "assignment_turn_in_receipt_delivery_items", "assignment_turn_in_receipt_stock",
                "guild_stock", "guild_potion_stock");
    }

    @Test
    void blobsAndLongTextReportSizeAndDigestInsteadOfContent() {
        assertThat(GuildsDatabaseReader.value(new byte[] {1, 2}))
                .isEqualTo(Map.of(
                        "bytes", 2,
                        "sha256", "a12871fee210fb8619291eaea194581cbd2531e4b23759d225f6806923f63222"));
        assertThat(GuildsDatabaseReader.value("x".repeat(256))).isEqualTo("x".repeat(256));
        assertThat(GuildsDatabaseReader.value("x".repeat(257))).isInstanceOf(Map.class);
        assertThat(GuildsDatabaseReader.value(5L)).isEqualTo(5L);
    }

    @Test
    void dataVersionMovesOnAnotherConnectionsCommitAndNotOnReads() throws Exception {
        long before = reader.dataVersion();
        GuildsDatabaseView.Read quiet = reader.read(PLAYER);
        assertThat(quiet.versionBefore()).isEqualTo(before);
        assertThat(quiet.versionAfter()).isEqualTo(before);

        update("UPDATE guild_stock SET amount = 9");

        assertThat(reader.dataVersion()).isNotEqualTo(before);
    }

    @Test
    void anUncommittedWriterNeitherBlocksTheReadNorShowsThroughIt() throws Exception {
        writer.setAutoCommit(false);
        update("UPDATE guild_stock SET amount = 1");

        assertThat(reader.read(PLAYER).tables().get("guild_stock")).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("amount", 8));

        writer.rollback();
        writer.setAutoCommit(true);
    }

    @Test
    void theConnectionCannotWrite() throws Exception {
        Connection readOnly = readerConnection();
        try (Statement statement = readOnly.createStatement()) {
            assertThatThrownBy(() -> statement.executeUpdate("UPDATE guild_stock SET amount = 1"))
                    .isInstanceOf(SQLException.class);
        }
    }

    private Connection readerConnection() throws Exception {
        java.lang.reflect.Field field = GuildsDatabaseReader.class.getDeclaredField("connection");
        field.setAccessible(true);
        return (Connection) field.get(reader);
    }

    private Path database() {
        return dataFolder.resolve("guilds.db");
    }

    private void update(String sql) throws SQLException {
        try (Statement statement = writer.createStatement()) {
            statement.executeUpdate(sql);
        }
    }
}
