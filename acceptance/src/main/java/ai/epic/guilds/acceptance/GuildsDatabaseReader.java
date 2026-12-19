package ai.epic.guilds.acceptance;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

/**
 * Reads {@code plugins/EpicAI-Guilds/guilds.db} through a separate read-only SQLite connection, so
 * a snapshot's rows come from one read transaction without passing through the plugin it is
 * checking. EpicAI Guilds keeps the database in WAL mode, so this reader neither blocks its writer
 * nor is blocked by it, and a suspended mutation cannot stop a snapshot.
 *
 * <p>Scope: the fixture player's rows and receipts, the child rows that state a receipt's exact
 * debit, delivery and stock, and all Guild Shop stock, because a leak into another guild is a
 * failure too. Column lists are read from the database, so this class names only tables; a table
 * missing here fails the snapshot and {@code GuildsDatabaseReaderTest} checks them against the real
 * schema. A BLOB or a text value over {@value #MAX_TEXT_CHARS} characters is reported as its size
 * and SHA-256, because exact receipt payloads are large and their equality is what matters.
 *
 * <p>Uses the {@code org.sqlite.JDBC} driver bundled in EpicAI-Guilds' jar, reached through this
 * plugin's {@code depend}. Blocking: one short read on the server thread, which is the point: no
 * player state can move while it runs. Not thread-safe; each attempt opens and closes its own.
 */
final class GuildsDatabaseReader implements GuildsDatabaseView {
    private static final int MAX_TEXT_CHARS = 256;
    private static final int SQLITE_OPEN_READONLY = 1;
    private static final List<String> PLAYER_TABLES = List.of(
            "players", "assignments", "assignment_streaks", "kit_cooldowns", "boost_uses");
    private static final List<String> RECEIPT_TABLES = List.of(
            "paid_membership_receipts",
            "assignment_turn_in_receipts",
            "atomic_benefit_receipts",
            "kit_package_unpack_receipts"
    );
    /** Child table to the receipt table whose {@code operation_id} scopes it. */
    private static final Map<String, String> RECEIPT_CHILD_TABLES = childTables();
    private static final List<String> STOCK_TABLES = List.of("guild_stock", "guild_potion_stock");

    private final Connection connection;

    private GuildsDatabaseReader(Connection connection) {
        this.connection = connection;
    }

    /** Opens {@code database} read-only; the file must already exist. */
    static GuildsDatabaseReader open(Path database) throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("open_mode", String.valueOf(SQLITE_OPEN_READONLY));
        properties.setProperty("busy_timeout", "2000");
        Connection connection = new org.sqlite.JDBC()
                .connect("jdbc:sqlite:" + database.toAbsolutePath(), properties);
        if (connection == null) {
            throw new SQLException("SQLite driver refused " + database);
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA query_only = ON");
        } catch (SQLException ex) {
            connection.close();
            throw ex;
        }
        return new GuildsDatabaseReader(connection);
    }

    @Override
    public long dataVersion() throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("PRAGMA data_version")) {
            rows.next();
            return rows.getLong(1);
        }
    }

    @Override
    public Read read(UUID playerUuid) throws SQLException {
        String player = playerUuid.toString().toLowerCase(Locale.ROOT);
        long before = dataVersion();
        Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();
        connection.setAutoCommit(false);
        try {
            for (String table : PLAYER_TABLES) {
                tables.put(table, rows("SELECT * FROM " + table
                        + " WHERE lower(player_uuid) = ? ORDER BY rowid", player));
            }
            for (String table : RECEIPT_TABLES) {
                tables.put(table, rows("SELECT * FROM " + table
                        + " WHERE lower(player_uuid) = ? ORDER BY prepared_at, operation_id", player));
            }
            for (Map.Entry<String, String> child : RECEIPT_CHILD_TABLES.entrySet()) {
                tables.put(child.getKey(), rows("SELECT * FROM " + child.getKey()
                        + " WHERE operation_id IN (SELECT operation_id FROM " + child.getValue()
                        + " WHERE lower(player_uuid) = ?) ORDER BY rowid", player));
            }
            for (String table : STOCK_TABLES) {
                tables.put(table, rows("SELECT * FROM " + table + " ORDER BY rowid", null));
            }
            connection.commit();
        } finally {
            connection.setAutoCommit(true);
        }
        return new Read(before, dataVersion(), tables);
    }

    @Override
    public void close() {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // A read-only connection has nothing to lose on close.
        }
    }

    private List<Map<String, Object>> rows(String sql, String player) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (player != null) {
                statement.setString(1, player);
            }
            try (ResultSet rows = statement.executeQuery()) {
                ResultSetMetaData columns = rows.getMetaData();
                List<Map<String, Object>> result = new ArrayList<>();
                while (rows.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int column = 1; column <= columns.getColumnCount(); column++) {
                        row.put(columns.getColumnName(column), value(rows.getObject(column)));
                    }
                    result.add(row);
                }
                return result;
            }
        }
    }

    static Object value(Object raw) {
        if (raw instanceof byte[] bytes) {
            return digest(bytes);
        }
        if (raw instanceof String text && text.length() > MAX_TEXT_CHARS) {
            return digest(text.getBytes(StandardCharsets.UTF_8));
        }
        return raw;
    }

    private static Map<String, Object> digest(byte[] bytes) {
        Map<String, Object> digest = new LinkedHashMap<>();
        digest.put("bytes", bytes.length);
        try {
            digest.put("sha256", HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
        return digest;
    }

    private static Map<String, String> childTables() {
        Map<String, String> tables = new LinkedHashMap<>();
        tables.put("paid_membership_receipt_debits", "paid_membership_receipts");
        tables.put("paid_membership_receipt_stock", "paid_membership_receipts");
        tables.put("assignment_turn_in_receipt_deliveries", "assignment_turn_in_receipts");
        tables.put("assignment_turn_in_receipt_delivery_items", "assignment_turn_in_receipts");
        tables.put("assignment_turn_in_receipt_stock", "assignment_turn_in_receipts");
        return Collections.unmodifiableMap(tables);
    }
}
