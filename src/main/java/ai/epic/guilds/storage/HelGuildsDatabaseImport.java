package ai.epic.guilds.storage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.sqlite.SQLiteConfig;

/**
 * Copies a HELGuilds {@code helguilds.db} into EpicAI Guilds' {@code guilds.db} exactly once.
 *
 * <p>The source is the schema HELGuilds wrote at {@code 449dce2}: schema version 1 and the twelve
 * tables in {@link #TABLES}, whose columns the current schema still has unchanged. The source is
 * opened read-only. Each inspection or copy reads one SQLite snapshot. Every row keeps its key,
 * including leader and assignment ids, so a leader's Core owner key follows its imported id.
 * Leader rows drop their HELGuilds mannequin entity id and get no Core actor id. The next
 * leader restore ensures fresh Core actors. The report identifies every original leader row,
 * anchor and recorded entity id for the operator. A shared entity id blocks the import.
 *
 * <p>The import refuses, writing nothing, when the source is missing or not that schema (a source
 * table outside it that holds rows means data the import would lose), when an import was already
 * recorded, or when the target holds anything except handled-world-replacement bookkeeping and
 * untouched player rows (no guild, no XP, level 1, never switched) such as a first join creates.
 * Startup may record world replacements even with no gameplay data; those markers are kept and
 * are not imported or rewritten. Untouched player rows that collide with
 * an imported player are replaced. Inspection and import run the same checks; the import runs
 * them again inside its transaction, writes every table and records itself in
 * {@code helguilds_import}, and commits once, so a failure leaves the target unchanged.
 *
 * <p>The caller supplies the target connection from {@link GuildRepository} on the storage
 * thread and must make sure no in-memory player or leader state predates the import; the import
 * itself knows nothing of the server. Legacy guild ids and stored levels are corrected by the
 * startup steps that already handle them ({@link GuildRepository#renameGuildId} and the level
 * recalculation), which is why the server restarts after an import.
 */
final class HelGuildsDatabaseImport {
    static final String MARKER_TABLE = "helguilds_import";
    static final int SOURCE_SCHEMA_VERSION = 1;

    /** The {@code 449dce2} tables in import order, each with the columns copied as they are. */
    static final Map<String, List<String>> TABLES = tables();

    private static final String LEADERS = "leaders";
    private static final String LEADER_ENTITY_COLUMN = "entity_uuid";
    private static final Set<String> TARGET_BOOKKEEPING_TABLES = Set.of(
            "schema_version", "players", MARKER_TABLE, "handled_world_replacements");

    private HelGuildsDatabaseImport() {
    }

    static HelGuildsImportReport inspect(Path source, Connection target) throws SQLException {
        if (!Files.isRegularFile(source)) {
            return HelGuildsImportReport.blocked(source, "HELGuilds database not found at " + source);
        }
        try (Connection sourceConnection = openReadOnly(source)) {
            sourceConnection.setAutoCommit(false);
            return inspect(source, sourceConnection, target);
        }
    }

    static HelGuildsImportReport apply(Path source, Connection target, Instant importedAt) throws SQLException {
        if (!Files.isRegularFile(source)) {
            return HelGuildsImportReport.blocked(source, "HELGuilds database not found at " + source);
        }
        try (Connection sourceConnection = openReadOnly(source)) {
            sourceConnection.setAutoCommit(false);
            boolean autoCommit = target.getAutoCommit();
            target.setAutoCommit(false);
            try {
                HelGuildsImportReport report = inspect(source, sourceConnection, target);
                if (!report.ready()) {
                    target.rollback();
                    return report;
                }
                copyPlayers(sourceConnection, target);
                for (Map.Entry<String, List<String>> table : TABLES.entrySet()) {
                    if (!"players".equals(table.getKey())) {
                        copyTable(sourceConnection, target, table.getKey(), table.getValue());
                    }
                }
                recordImport(target, source, report, importedAt);
                target.commit();
                return new HelGuildsImportReport(source, report.sourceRows(), List.of(),
                        report.legacyLeaders(), importedAt);
            } catch (SQLException | RuntimeException ex) {
                target.rollback();
                throw ex;
            } finally {
                target.setAutoCommit(autoCommit);
            }
        }
    }

    /** True once an import has been recorded in {@code target}. */
    static boolean recorded(Connection target) throws SQLException {
        return tableNames(target).contains(MARKER_TABLE) && countRows(target, MARKER_TABLE) > 0;
    }

    private static HelGuildsImportReport inspect(Path source, Connection sourceConnection, Connection target)
            throws SQLException {
        List<String> blockers = new ArrayList<>();
        Map<String, Long> sourceRows = new LinkedHashMap<>();
        List<HelGuildsImportReport.LegacyLeader> legacyLeaders = List.of();

        inspectSource(sourceConnection, blockers, sourceRows);
        if (blockers.isEmpty()) {
            legacyLeaders = readLegacyLeaders(sourceConnection, blockers);
        }
        inspectTarget(target, blockers);
        return new HelGuildsImportReport(source, sourceRows, blockers, legacyLeaders, null);
    }

    private static void inspectSource(Connection source, List<String> blockers, Map<String, Long> sourceRows)
            throws SQLException {
        Set<String> sourceTables = tableNames(source);
        if (!sourceTables.contains("schema_version")) {
            blockers.add("source has no schema_version table; it is not a HELGuilds database");
            return;
        }
        long version = singleLong(source, "SELECT COALESCE(MAX(version), 0) FROM schema_version");
        if (version != SOURCE_SCHEMA_VERSION) {
            blockers.add("source schema version is " + version + ", expected " + SOURCE_SCHEMA_VERSION);
        }
        for (Map.Entry<String, List<String>> table : TABLES.entrySet()) {
            String name = table.getKey();
            if (!sourceTables.contains(name)) {
                blockers.add("source table " + name + " is missing");
                continue;
            }
            Set<String> columns = columnNames(source, name);
            List<String> missing = table.getValue().stream().filter(column -> !columns.contains(column)).toList();
            if (!missing.isEmpty()) {
                blockers.add("source table " + name + " lacks columns " + String.join(", ", missing));
                continue;
            }
            sourceRows.put(name, countRows(source, name));
        }
        for (String name : sourceTables) {
            if (TABLES.containsKey(name) || "schema_version".equals(name)) {
                continue;
            }
            long rows = countRows(source, name);
            if (rows > 0) {
                blockers.add("source table " + name + " holds " + rows
                        + " row(s) and is not part of the HELGuilds schema this import reads");
            }
        }
    }

    private static List<HelGuildsImportReport.LegacyLeader> readLegacyLeaders(Connection source, List<String> blockers)
            throws SQLException {
        List<HelGuildsImportReport.LegacyLeader> leaders = new ArrayList<>();
        Map<UUID, Long> firstRowByEntity = new LinkedHashMap<>();
        try (Statement statement = source.createStatement();
             ResultSet rows = statement.executeQuery("""
                     SELECT id, guild_id, world_name, world_key, x, y, z, entity_uuid FROM leaders ORDER BY id
                     """)) {
            while (rows.next()) {
                long id = rows.getLong("id");
                String value = rows.getString(LEADER_ENTITY_COLUMN);
                Optional<UUID> entity = Optional.empty();
                if (value != null && !value.isBlank()) {
                    UUID parsed;
                    try {
                        parsed = UUID.fromString(value);
                    } catch (IllegalArgumentException ex) {
                        blockers.add("source leader #" + id + " has an invalid entity id " + value);
                        continue;
                    }
                    if (!parsed.toString().equalsIgnoreCase(value)) {
                        blockers.add("source leader #" + id + " has a noncanonical entity id " + value);
                        continue;
                    }
                    Long previous = firstRowByEntity.putIfAbsent(parsed, id);
                    if (previous != null) {
                        blockers.add("source leaders #" + previous + " and #" + id + " share entity " + parsed);
                    }
                    entity = Optional.of(parsed);
                }
                leaders.add(new HelGuildsImportReport.LegacyLeader(id, rows.getString("guild_id"),
                        rows.getString("world_name"), rows.getString("world_key"), rows.getDouble("x"),
                        rows.getDouble("y"), rows.getDouble("z"), entity));
            }
        }
        return leaders;
    }

    private static void inspectTarget(Connection target, List<String> blockers) throws SQLException {
        Set<String> targetTables = tableNames(target);
        if (recorded(target)) {
            String importedAt = singleString(target, "SELECT imported_at FROM " + MARKER_TABLE + " LIMIT 1");
            blockers.add("HELGuilds data was already imported at " + importedAt);
        }
        long touchedPlayers = singleLong(target, "SELECT COUNT(*) FROM players WHERE " + touchedPlayerCondition());
        if (touchedPlayers > 0) {
            blockers.add("guilds.db already has " + touchedPlayers + " player(s) with guild progress");
        }
        for (String name : targetTables) {
            if (TARGET_BOOKKEEPING_TABLES.contains(name)) {
                continue;
            }
            long rows = countRows(target, name);
            if (rows > 0) {
                blockers.add("guilds.db table " + name + " already holds " + rows + " row(s)");
            }
        }
    }

    private static String touchedPlayerCondition() {
        return "guild_id IS NOT NULL OR guild_xp <> 0 OR level <> 1 OR last_switch_at IS NOT NULL";
    }

    private static void copyPlayers(Connection source, Connection target) throws SQLException {
        try (PreparedStatement delete = target.prepareStatement("DELETE FROM players WHERE player_uuid = ?");
             Statement statement = source.createStatement();
             ResultSet rows = statement.executeQuery("SELECT player_uuid FROM players")) {
            while (rows.next()) {
                delete.setString(1, rows.getString(1));
                delete.executeUpdate();
            }
        }
        copyTable(source, target, "players", TABLES.get("players"));
    }

    private static void copyTable(Connection source, Connection target, String table, List<String> columns)
            throws SQLException {
        List<String> copied = LEADERS.equals(table)
                ? columns.stream().filter(column -> !LEADER_ENTITY_COLUMN.equals(column)).toList()
                : columns;
        String columnList = String.join(", ", copied);
        String placeholders = copied.stream().map(column -> "?").collect(Collectors.joining(", "));
        try (Statement select = source.createStatement();
             ResultSet rows = select.executeQuery("SELECT " + columnList + " FROM " + table);
             PreparedStatement insert = target.prepareStatement(
                     "INSERT INTO " + table + " (" + columnList + ") VALUES (" + placeholders + ")")) {
            while (rows.next()) {
                for (int index = 1; index <= copied.size(); index++) {
                    insert.setObject(index, rows.getObject(index));
                }
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    private static void recordImport(Connection target, Path source, HelGuildsImportReport report, Instant importedAt)
            throws SQLException {
        try (Statement statement = target.createStatement()) {
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS helguilds_import (
                        id INTEGER PRIMARY KEY CHECK (id = 1),
                        imported_at TEXT NOT NULL,
                        source_path TEXT NOT NULL,
                        source_rows TEXT NOT NULL
                    )
                    """);
        }
        String rows = report.sourceRows().entrySet().stream()
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining(","));
        try (PreparedStatement insert = target.prepareStatement(
                "INSERT INTO helguilds_import (id, imported_at, source_path, source_rows) VALUES (1, ?, ?, ?)")) {
            insert.setString(1, importedAt.toString());
            insert.setString(2, source.toAbsolutePath().toString());
            insert.setString(3, rows);
            insert.executeUpdate();
        }
    }

    private static Connection openReadOnly(Path source) throws SQLException {
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        return config.createConnection("jdbc:sqlite:" + source.toAbsolutePath());
    }

    private static Set<String> tableNames(Connection connection) throws SQLException {
        Set<String> names = new TreeSet<>();
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(
                     "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'")) {
            while (rows.next()) {
                names.add(rows.getString(1).toLowerCase(Locale.ROOT));
            }
        }
        return names;
    }

    private static Set<String> columnNames(Connection connection, String table) throws SQLException {
        Set<String> names = new HashSet<>();
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rows.next()) {
                names.add(rows.getString("name").toLowerCase(Locale.ROOT));
            }
        }
        return names;
    }

    private static long countRows(Connection connection, String table) throws SQLException {
        return singleLong(connection, "SELECT COUNT(*) FROM \"" + table.replace("\"", "\"\"") + "\"");
    }

    private static long singleLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            return rows.next() ? rows.getLong(1) : 0L;
        }
    }

    private static String singleString(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            return rows.next() ? rows.getString(1) : null;
        }
    }

    private static Map<String, List<String>> tables() {
        Map<String, List<String>> tables = new LinkedHashMap<>();
        tables.put("players", List.of("player_uuid", "player_name", "guild_id", "guild_xp", "level", "joined_at",
                "updated_at", "last_switch_at", "task_scoreboard_enabled", "guild_prefix_enabled",
                "passive_perks_enabled"));
        tables.put("assignments", List.of("id", "player_uuid", "guild_id", "task_id", "task_type", "description",
                "goal", "progress", "xp", "materials", "entities", "biomes", "enchantments", "potions", "issued_at",
                "expires_at", "turned_in"));
        tables.put("assignment_streaks", List.of("player_uuid", "guild_id", "streak_days", "last_completion_date",
                "updated_at"));
        tables.put("kit_cooldowns", List.of("player_uuid", "guild_id", "kit_id", "last_claimed_at"));
        tables.put("boost_uses", List.of("player_uuid", "guild_id", "boost_key", "use_date", "uses", "updated_at"));
        tables.put("passive_perk_preferences", List.of("player_uuid", "guild_id", "perk_key", "enabled",
                "updated_at"));
        tables.put(LEADERS, List.of("id", "guild_id", "world_name", "world_key", "x", "y", "z", "yaw", "pitch",
                LEADER_ENTITY_COLUMN, "created_at"));
        tables.put("switch_audit", List.of("id", "player_uuid", "from_guild", "to_guild", "switched_at"));
        tables.put("guild_stock", List.of("guild_id", "material", "amount", "updated_at"));
        tables.put("guild_potion_stock", List.of("guild_id", "material", "potion_type", "amount", "updated_at"));
        tables.put("guild_work_donations", List.of("guild_id", "work_id", "material", "amount", "updated_at"));
        tables.put("guild_work_placements", List.of("guild_id", "work_id", "world_name", "world_key", "x", "y", "z",
                "rotation", "placed_by", "placed_at"));
        return Collections.unmodifiableMap(tables);
    }
}
